package com.jev.probe.pet.integration.chat

import com.jev.probe.pet.core.*
import com.jev.probe.pet.integration.model.JsonPost
import com.jev.probe.pet.integration.model.ModelEndpoint
import com.jev.probe.pet.integration.model.ModelEndpointProvider
import com.jev.probe.pet.integration.model.OpenAiBehaviorModelGateway
import com.jev.probe.pet.integration.model.PetBrainClient
import com.jev.probe.pet.personality.PersonalityPolicy
import com.jev.probe.pet.runtime.*
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatBrainCoordinatorTest {
    @Test fun `accepted current completion invokes brain once and submits only model proposals`() = runTest {
        val fixture = Fixture(this)
        val event = fixture.event()
        fixture.coordinator.onAnalysisCompleted(event, fixture.gate.snapshot())
        fixture.coordinator.onAnalysisCompleted(event, fixture.gate.snapshot())
        runCurrent()

        assertEquals(1, fixture.brainCalls)
        assertEquals(1, fixture.submissions.size)
        val actions = fixture.submissions.single().map { it.request.action }
        assertTrue(actions.any { it is PetAction.ShowPetBubble })
        assertTrue(actions.none { it is PetAction.ShowReplyCandidates })
        assertTrue(fixture.submissions.single().all { it.expected == fixture.key })
    }

    @Test fun `navigation new request and changed revision drop uncancellable old brain result`() = runTest {
        for (change in listOf("navigation", "request", "revision")) {
            val gate = MutableGate()
            val fixture = Fixture(this, gate = gate, suspendedBrain = true)
            val original = fixture.gate.snapshot()
            fixture.coordinator.onAnalysisCompleted(fixture.event(), original)
            runCurrent()
            when (change) {
                "navigation" -> gate.current = GateSnapshot(original.revision + 1, null)
                "request" -> gate.current = GateSnapshot(original.revision + 1,
                    fixture.key.copy(requestId = "r2"))
                else -> gate.current = GateSnapshot(original.revision + 1, fixture.key)
            }
            fixture.coordinator.onContextChanged(gate.snapshot())
            fixture.brainResult.complete(decision())
            runCurrent()
            assertTrue("stale result submitted for $change", fixture.submissions.isEmpty())
        }
    }

    @Test fun `latest sensitive state sanitizes every tone before proposal submission`() = runTest {
        PetTone.entries.forEach { tone ->
            val fixture = Fixture(this, suspendedBrain = true)
            fixture.coordinator.onAnalysisCompleted(fixture.event(), fixture.gate.snapshot())
            runCurrent()
            fixture.state.value = fixture.state.value.copy(
                context = fixture.state.value.context.copy(
                    source = fixture.key,
                    isSensitiveScene = true,
                    sceneRisk = SceneRisk.HIGH
                )
            )
            fixture.brainResult.complete(decision(tone))
            runCurrent()
            assertTrue(fixture.submissions.flatten().none { it.request.action is PetAction.ShowPetBubble })
        }
    }

    @Test fun `runtime degradation while brain waits produces no proposal and close fences callbacks`() = runTest {
        val fixture = Fixture(this, suspendedBrain = true)
        fixture.coordinator.onAnalysisCompleted(fixture.event(), fixture.gate.snapshot())
        runCurrent()
        fixture.health.value = RuntimeHealth.STORAGE_DEGRADED
        fixture.coordinator.onContextChanged(fixture.gate.snapshot())
        fixture.coordinator.close()
        fixture.brainResult.complete(decision())
        runCurrent()
        assertTrue(fixture.submissions.isEmpty())
    }

    @Test fun `same revision overflow fences uncancellable brain while a new revision recovers`() = runTest {
        val fixture = Fixture(this, suspendedBrain = true)
        val overflowed = fixture.gate.snapshot()
        fixture.coordinator.onAnalysisCompleted(fixture.event(), overflowed)
        runCurrent()

        fixture.coordinator.onIntegrationOverflow(overflowed)
        fixture.brainResult.complete(decision())
        runCurrent()

        assertTrue(fixture.submissions.isEmpty())
        val nextKey = fixture.key.copy(requestId = "r2")
        fixture.gate.current = GateSnapshot(overflowed.revision + 1, nextKey)
        fixture.state.value = fixture.state.value.copy(
            context = fixture.state.value.context.copy(source = nextKey))
        fixture.coordinator.onContextChanged(fixture.gate.snapshot())
        fixture.coordinator.onAnalysisCompleted(fixture.event(nextKey), fixture.gate.snapshot())
        runCurrent()

        assertEquals(2, fixture.brainCalls)
        assertEquals(1, fixture.submissions.size)
        assertTrue(fixture.submissions.single().all { it.expected == nextKey })
    }

    @Test fun `cancelled json post through behavior chain creates no proposal or id side effect`() = runTest {
        val expected = CancellationException("behavior-cancelled")
        var postCalls = 0
        val loggedResults = mutableListOf<String>()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val brain = PetBrainClient(
            OpenAiBehaviorModelGateway(
                ModelEndpointProvider {
                    ModelEndpoint("https://example.invalid", "behavior", "key", emptyMap())
                },
                JsonPost { _, _ ->
                    postCalls++
                    currentCoroutineContext()[Job]!!.cancel(expected)
                    JSONObject().put("choices", JSONArray().put(
                        JSONObject().put("message", JSONObject().put("content",
                            """{"mood":"MISCHIEVOUS","intent":"SPEAK","animation":"PROUD","message":"哟，还挺快。","tone":"TEASING","urgency":0.25,"confidence":0.88}"""
                        ))
                    ))
                },
                dispatcher,
                logResult = { _, _, _, result -> loggedResults += result }
            ),
            requestId = { "behavior-r1" }
        )
        val fixture = Fixture(this, brainOverride = brain)

        fixture.coordinator.onAnalysisCompleted(fixture.event(), fixture.gate.snapshot())
        runCurrent()

        assertEquals(1, postCalls)
        assertTrue(loggedResults.isEmpty())
        assertTrue(fixture.submissions.isEmpty())
        assertEquals(0, fixture.id)
    }

    private class MutableGate : ActiveConversationGate {
        var current = GateSnapshot(7, key())
        override fun advanceSnapshot(key: RuntimeContextKey) = current
        override fun advanceAnalysis(key: RuntimeContextKey) = current
        override fun revokeAnalysis(key: RuntimeContextKey): GateSnapshot {
            if (current.current != key) return current
            return current.copy(
                revision = current.revision + 1,
                current = key.copy(requestId = null)
            ).also { current = it }
        }
        override fun invalidate(windowEpoch: Long): GateSnapshot = current.copy(
            revision = current.revision + 1,
            current = null
        ).also { current = it }
        override fun snapshot() = current
    }

    private class Fixture(
        scope: TestScope,
        val gate: MutableGate = MutableGate(),
        suspendedBrain: Boolean = false,
        brainOverride: PetBrain? = null
    ) {
        val key = gate.snapshot().current!!
        val state = MutableStateFlow(PetState(
            intimacy = 80,
            teasingAcceptance = 0.9f,
            proactiveBudget = 2,
            context = PetContext(source = key)
        ))
        val health = MutableStateFlow(RuntimeHealth.READY)
        val submissions = mutableListOf<List<ActionProposal>>()
        val brainResult = CompletableDeferred<BrainResult>()
        var brainCalls = 0
        var id = 0
        val coordinator = ChatBrainCoordinator(
            scope = scope.backgroundScope,
            ioDispatcher = StandardTestDispatcher(scope.testScheduler),
            gate = gate,
            state = state,
            health = health,
            brain = brainOverride ?: PetBrain {
                brainCalls++
                if (suspendedBrain) withContext(NonCancellable) { brainResult.await() }
                else decision()
            },
            memory = MemoryContextProvider { _, _ -> emptyList() },
            privacy = object : BehaviorPrivacyAuthorization {
                override fun mayUseCurrentScene() = true
                override fun mayUseMemory() = false
            },
            invocationPolicy = BrainInvocationPolicy(),
            personality = PersonalityPolicy(),
            ids = PetIdGenerator { "action-${++id}" },
            now = { Instant.EPOCH },
            submit = PetProposalSink { proposals ->
                submissions += proposals
                SubmitResult.Accepted
            }
        )

        fun event(source: RuntimeContextKey = key) = PetEvent.AnalysisCompleted(
            EventId("event-${source.requestId}"), Instant.EPOCH, source,
            SceneSummary(SceneSentiment.POSITIVE, SceneSensitivity.NORMAL, SceneRisk.LOW, true,
                "intent=CASUAL_CHAT"),
            listOf("candidate")
        )
    }

    companion object {
        private fun key() = RuntimeContextKey("pkg", 1, 1, "c", 1, "r1")
        private fun decision(tone: PetTone = PetTone.NEUTRAL) = BrainResult.Decided(
            BehaviorDecision(BehaviorIntent.SPEAK, PetMood.MISCHIEVOUS, PetAnimation.PROUD,
                "哟，这次反应还挺快。", tone, 0.9f)
        )
    }
}

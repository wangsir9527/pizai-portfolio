package com.jev.probe.pet.integration.chat

import com.jev.probe.pet.core.*
import com.jev.probe.pet.personality.PersonalityPolicy
import com.jev.probe.pet.runtime.ActiveConversationGate
import com.jev.probe.pet.runtime.GateSnapshot
import com.jev.probe.pet.runtime.RuntimeHealth
import com.jev.probe.pet.runtime.SubmitResult
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

fun interface PetProposalSink {
    suspend fun submit(proposals: List<ActionProposal>): SubmitResult
}

/** Runs model I/O outside the runtime actor and fences every late result with the full gate revision. */
class ChatBrainCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val gate: ActiveConversationGate,
    private val state: StateFlow<PetState>,
    private val health: StateFlow<RuntimeHealth>,
    private val brain: PetBrain,
    private val memory: MemoryContextProvider,
    private val privacy: BehaviorPrivacyAuthorization,
    private val invocationPolicy: BrainInvocationPolicy,
    private val personality: PersonalityPolicy,
    private val ids: PetIdGenerator,
    private val now: () -> Instant,
    private val submit: PetProposalSink
) : AutoCloseable {
    private data class Active(val admitted: GateSnapshot, val job: Job)

    private val lock = Any()
    private val seen = LinkedHashSet<RuntimeContextKey>()
    private val overflowed = LinkedHashSet<GateSnapshot>()
    @Volatile private var closed = false
    private var active: Active? = null

    fun onAnalysisCompleted(event: PetEvent.AnalysisCompleted, admitted: GateSnapshot) {
        val source = event.source
        if (!isAuthorized(admitted, source)) return
        synchronized(lock) {
            if (closed || admitted in overflowed || !seen.add(source)) return
            while (seen.size > MAX_SEEN_REQUESTS) seen.remove(seen.first())
            active?.job?.cancel()
            val job = scope.launch(ioDispatcher) { run(event, admitted) }
            active = Active(admitted, job)
        }
    }

    /** Fails closed only for the exact integration admission that overflowed. */
    fun onIntegrationOverflow(admitted: GateSnapshot) {
        synchronized(lock) {
            if (closed) return
            overflowed.add(admitted)
            while (overflowed.size > MAX_OVERFLOWED_ADMISSIONS)
                overflowed.remove(overflowed.first())
            active?.takeIf { it.admitted == admitted }?.let { running ->
                running.job.cancel()
                active = null
            }
        }
    }

    fun onContextChanged(current: GateSnapshot) {
        synchronized(lock) {
            val running = active ?: return
            if (closed || current != running.admitted || health.value != RuntimeHealth.READY) {
                running.job.cancel()
                active = null
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            active?.job?.cancel()
            active = null
        }
    }

    private suspend fun run(event: PetEvent.AnalysisCompleted, admitted: GateSnapshot) {
        try {
            if (!isAuthorized(admitted, event.source)) return
            val memoryContext = memory.relevantFor(event.scene, MEMORY_LIMIT)
            currentCoroutineContext().ensureActive()
            if (!isAuthorized(admitted, event.source)) return
            val result = brain.decide(BrainRequest(event.scene, memoryContext, state.value))
            currentCoroutineContext().ensureActive()
            if (result !is BrainResult.Decided || !isAuthorized(admitted, event.source)) return
            val safe = personality.sanitize(result.decision, event.scene, state.value)
            val proposals = proposals(safe, event.source)
            if (proposals.isEmpty() || !isAuthorized(admitted, event.source)) return
            submit.submit(proposals)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Integration failures are a safe silent degradation; the runtime remains available.
        } finally {
            synchronized(lock) {
                if (active?.admitted == admitted) active = null
            }
        }
    }

    private fun isAuthorized(admitted: GateSnapshot, source: RuntimeContextKey): Boolean {
        val mayUseCurrentScene = privacy.mayUseCurrentScene()
        if (!mayUseCurrentScene) {
            if (isCurrent(admitted, source)) gate.revokeAnalysis(source)
            return false
        }
        return !isOverflowed(admitted) && isCurrent(admitted, source) &&
            state.value.context.source == source &&
            invocationPolicy.evaluate(state.value, health.value, now(), mayUseCurrentScene) ==
                BrainInvocationDecision.ALLOWED
    }

    private fun isOverflowed(admitted: GateSnapshot): Boolean = synchronized(lock) {
        closed || admitted in overflowed
    }

    private fun isCurrent(admitted: GateSnapshot, source: RuntimeContextKey): Boolean =
        admitted.current == source && gate.snapshot() == admitted

    private fun proposals(decision: BehaviorDecision, source: RuntimeContextKey): List<ActionProposal> {
        val actions = when (decision.intent) {
            BehaviorIntent.SILENT -> emptyList()
            BehaviorIntent.ANIMATE -> listOf(PetAction.PlayAnimation(
                decision.animation ?: animationFor(decision.mood)))
            BehaviorIntent.SPEAK -> buildList<PetAction> {
                decision.animation?.let { add(PetAction.PlayAnimation(it)) }
                decision.message?.takeIf { it.isNotBlank() }?.let {
                    add(PetAction.ShowPetBubble(it, styleFor(decision.tone)))
                }
            }
        }
        return actions.map { action ->
            ActionProposal(ActionRequest(ActionRequestId(ids.next()), action), source)
        }
    }

    private fun animationFor(mood: PetMood): PetAnimation = when (mood) {
        PetMood.IDLE -> PetAnimation.IDLE
        PetMood.CURIOUS -> PetAnimation.CURIOUS
        PetMood.THINKING -> PetAnimation.THINKING
        PetMood.MISCHIEVOUS -> PetAnimation.MISCHIEVOUS
        PetMood.PROUD -> PetAnimation.PROUD
        PetMood.CONCERNED -> PetAnimation.CONCERNED
        PetMood.SLEEPING -> PetAnimation.SLEEPING
    }

    private fun styleFor(tone: PetTone): BubbleStyle = when (tone) {
        PetTone.NEUTRAL -> BubbleStyle.NORMAL
        PetTone.PLAYFUL -> BubbleStyle.POSITIVE
        PetTone.TEASING -> BubbleStyle.IDEA
        PetTone.GENTLE -> BubbleStyle.GENTLE
    }

    companion object {
        private const val MEMORY_LIMIT = 5
        private const val MAX_SEEN_REQUESTS = 256
        private const val MAX_OVERFLOWED_ADMISSIONS = 256
    }
}

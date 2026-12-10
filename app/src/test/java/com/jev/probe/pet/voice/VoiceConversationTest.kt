package com.jev.probe.pet.voice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VoiceConversationTest {
    private class Recognizer : VoiceRecognizer {
        var prepareCount = 0
        var stopCount = 0
        var closed = 0
        var closeFails = false
        val answers = ArrayDeque<String?>()
        val partials = mutableListOf<(String, Float) -> Unit>()
        override suspend fun prepare() { prepareCount++ }
        override suspend fun listen(onPartial: (String, Float) -> Unit): String? {
            partials += onPartial
            return if (answers.isEmpty()) awaitCancellation() else answers.removeFirst()
        }
        override fun stop() { stopCount++ }
        override fun close() { closed++; if (closeFails) error("hardware release failed") }
    }
    private class Speaker : VoiceSpeaker {
        val spoken = mutableListOf<String>()
        var stopCount = 0
        var closed = 0
        var wait: CompletableDeferred<Unit>? = null
        var fail = false
        override suspend fun prepare() = Unit
        override suspend fun speak(text: String) {
            spoken += text
            if (fail) throw VoiceException(VoiceProblem.SPEAKER)
            wait?.await()
        }
        override fun stop() { stopCount++ }
        override fun close() { closed++ }
    }

    @Test fun `continuous conversation carries completed exchange and pauses microphone during reply`() = runTest {
        val mic = Recognizer().apply { answers += "你好"; answers += "你记得我说什么吗" }
        val speaker = Speaker()
        val requests = mutableListOf<List<VoiceMessage>>()
        val chat = VoiceConversation(backgroundScope, mic, speaker, VoiceDialogueGateway {
            requests += it.toList(); "我记得呀"
        })
        chat.start(); runCurrent()
        assertEquals(VoicePhase.SPEAKING, chat.state.value.phase)
        assertEquals(listOf("我记得呀"), speaker.spoken)
        assertTrue(mic.stopCount > 0)
        advanceTimeBy(400); runCurrent()
        assertEquals(listOf("user", "assistant", "user"), requests[1].map { it.role })
        assertEquals("你好", requests[1][0].text)
        assertEquals(2, chat.state.value.turns.size)
        chat.close()
    }

    @Test fun `stop and stale callbacks cannot resurrect listening`() = runTest {
        val mic = Recognizer(); val speaker = Speaker()
        val chat = VoiceConversation(backgroundScope, mic, speaker, VoiceDialogueGateway { error("no model") })
        chat.start(); runCurrent(); val old = mic.partials.single()
        chat.stop(); old("旧轮次", 1f); runCurrent()
        assertEquals(VoicePhase.IDLE, chat.state.value.phase)
        assertEquals("", chat.state.value.partial)
        chat.start(); runCurrent(); old("又来了", 1f)
        assertEquals("", chat.state.value.partial)
        chat.close(); chat.close()
        assertEquals(1, mic.closed); assertEquals(1, speaker.closed)
    }

    @Test fun `silence permission failure and duplicate start make no model request`() = runTest {
        val mic = Recognizer().apply { answers += null }
        var calls = 0
        val chat = VoiceConversation(backgroundScope, mic, Speaker(), VoiceDialogueGateway { calls++; "回答" })
        chat.start(); chat.start(); runCurrent()
        assertEquals(1, mic.prepareCount)
        assertEquals(VoicePhase.IDLE, chat.state.value.phase)
        assertEquals(0, calls)
        chat.close()
        val denied = VoiceConversation(backgroundScope, Recognizer(), Speaker(), VoiceDialogueGateway { calls++; "回答" }, allowed = { false })
        denied.start(); runCurrent()
        assertEquals(VoiceProblem.PERMISSION, denied.state.value.problem)
        assertEquals(0, calls); denied.close()
    }

    @Test fun `model failure does not enter history and stop cancels pending network`() = runTest {
        val mic = Recognizer().apply { answers += "失败句"; answers += "重试句" }
        var n = 0; var cancelled = false
        val requests = mutableListOf<List<VoiceMessage>>()
        val chat = VoiceConversation(backgroundScope, mic, Speaker(), VoiceDialogueGateway {
            requests += it.toList()
            if (n++ == 0) throw VoiceException(VoiceProblem.MODEL)
            try { awaitCancellation() } finally { cancelled = true }
        })
        chat.start(); runCurrent()
        assertEquals(VoicePhase.ERROR, chat.state.value.phase)
        assertTrue(chat.state.value.turns.isEmpty())
        chat.start(); runCurrent()
        assertEquals(listOf(VoiceMessage("user", "重试句")), requests[1])
        chat.stop(); runCurrent(); assertTrue(cancelled); chat.close()
    }

    @Test fun `interrupt stops playback and begins new listen without overlapping speaker`() = runTest {
        val mic = Recognizer().apply { answers += "说点什么" }
        val speaker = Speaker().apply { wait = CompletableDeferred() }
        val chat = VoiceConversation(backgroundScope, mic, speaker, VoiceDialogueGateway { "皮崽在" })
        chat.start(); runCurrent(); assertEquals(VoicePhase.SPEAKING, chat.state.value.phase)
        chat.interrupt(); runCurrent()
        assertEquals(VoicePhase.LISTENING, chat.state.value.phase)
        assertEquals(2, mic.partials.size)
        assertTrue(speaker.stopCount > 0)
        chat.close()
    }

    @Test fun `history remains bounded and input preserves unicode characters`() = runTest {
        val mic = Recognizer().apply { repeat(9) { answers += "第${it}句" }; answers += null }
        var max = 0
        val chat = VoiceConversation(backgroundScope, mic, Speaker(), VoiceDialogueGateway { max = maxOf(max, it.size); "答复" })
        chat.start(); repeat(10) { runCurrent(); advanceTimeBy(400) }; runCurrent()
        assertEquals(6, chat.state.value.turns.size)
        assertEquals(13, max)
        assertEquals("🐱", boundedVoiceText("🐱呀", 1))
        chat.close()
    }

    @Test fun `listening timeout stops resources and retry is explicit`() = runTest {
        val mic = Recognizer(); val speaker = Speaker()
        val chat = VoiceConversation(backgroundScope, mic, speaker, VoiceDialogueGateway { error("silence must not post") })
        chat.start(); runCurrent(); advanceTimeBy(30_001); runCurrent()
        assertEquals(VoiceProblem.TIMEOUT, chat.state.value.problem)
        assertTrue(mic.stopCount > 0); assertTrue(speaker.stopCount > 0)
        advanceTimeBy(60_000); runCurrent()
        assertEquals(1, mic.partials.size)
        chat.close()
    }

    @Test fun `speaker failure keeps actual answer visible but never opens microphone again`() = runTest {
        val mic = Recognizer().apply { answers += "你好" }
        val speaker = Speaker().apply { fail = true }
        val chat = VoiceConversation(backgroundScope, mic, speaker, VoiceDialogueGateway { "皮崽在这儿" })
        chat.start(); runCurrent()
        assertEquals(VoiceProblem.SPEAKER, chat.state.value.problem)
        assertEquals("皮崽在这儿", chat.state.value.turns.single().assistant)
        advanceTimeBy(1000); runCurrent(); assertEquals(1, mic.partials.size)
        chat.close()
    }

    @Test fun `closing continues remaining cleanup if a hardware port throws`() = runTest {
        val mic = Recognizer().apply { closeFails = true }
        val speaker = Speaker()
        val chat = VoiceConversation(backgroundScope, mic, speaker, VoiceDialogueGateway { error("no model") })
        chat.start(); runCurrent()
        assertNull(runCatching { chat.close() }.exceptionOrNull())
        assertEquals(1, mic.closed); assertEquals(1, speaker.closed)
        chat.close(); assertEquals(1, speaker.closed)
    }

    @Test fun `preparation model and playback timeouts release resources without automatic retry`() = runTest {
        for (phase in listOf(VoicePhase.PREPARING, VoicePhase.THINKING, VoicePhase.SPEAKING)) {
            val mic = Recognizer().apply { answers += "测试句" }
            val recognizer = object : VoiceRecognizer by mic {
                override suspend fun prepare() {
                    if (phase == VoicePhase.PREPARING) awaitCancellation() else mic.prepare()
                }
            }
            val speaker = Speaker().apply { if (phase == VoicePhase.SPEAKING) wait = CompletableDeferred() }
            val chat = VoiceConversation(backgroundScope, recognizer, speaker, VoiceDialogueGateway {
                if (phase == VoicePhase.THINKING) awaitCancellation() else "回答"
            })
            chat.start(); runCurrent()
            assertEquals(phase, chat.state.value.phase)
            val timeout = when (phase) {
                VoicePhase.PREPARING -> 30_000L
                VoicePhase.THINKING -> 45_000L
                else -> 60_000L
            }
            advanceTimeBy(timeout + 1); runCurrent()
            assertEquals(VoiceProblem.TIMEOUT, chat.state.value.problem)
            assertTrue(mic.stopCount > 0); assertTrue(speaker.stopCount > 0)
            val listens = mic.partials.size
            advanceTimeBy(90_000); runCurrent()
            assertEquals(listens, mic.partials.size)
            chat.close()
        }
    }

    @Test fun `stage logs contain metadata only and logger failure cannot break conversation`() = runTest {
        val mic = Recognizer().apply { answers += "私人测试原文" }
        val events = mutableListOf<String>()
        val chat = VoiceConversation(backgroundScope, mic, Speaker(), VoiceDialogueGateway { "私人测试答复" },
            log = { events += it; error("logger unavailable") })
        chat.start(); runCurrent()
        assertEquals(VoicePhase.SPEAKING, chat.state.value.phase)
        assertTrue(events.any { it.contains("stage=THINKING") && it.contains("durationMs=") })
        assertFalse(events.any { it.contains("私人测试") })
        chat.close()
        assertTrue(chat.state.value.turns.isEmpty())
    }

    @Test fun `wake greeting finishes before microphone starts without adding fake history`() = runTest {
        val mic = Recognizer()
        val speaker = Speaker().apply { wait = CompletableDeferred() }
        var modelRequests = 0
        val chat = VoiceConversation(backgroundScope, mic, speaker, VoiceDialogueGateway { modelRequests++; "回复" })
        chat.start("我在，耳朵竖好啦，你说。"); runCurrent()
        assertEquals(VoicePhase.SPEAKING, chat.state.value.phase)
        assertEquals(listOf("我在，耳朵竖好啦，你说。"), speaker.spoken)
        assertTrue(mic.partials.isEmpty())
        assertTrue(chat.state.value.turns.isEmpty())
        assertEquals(0, modelRequests)
        speaker.wait!!.complete(Unit); runCurrent()
        advanceTimeBy(399); runCurrent()
        assertTrue(mic.partials.isEmpty())
        advanceTimeBy(1); runCurrent()
        assertEquals(1, mic.partials.size)
        chat.close()
    }

    @Test fun `stop during wake greeting never opens microphone or repeats greeting`() = runTest {
        val mic = Recognizer()
        val speaker = Speaker().apply { wait = CompletableDeferred() }
        val chat = VoiceConversation(backgroundScope, mic, speaker, VoiceDialogueGateway { error("no request") })
        chat.start("我在"); runCurrent()
        chat.stop(); runCurrent(); advanceTimeBy(1_000); runCurrent()
        assertTrue(mic.partials.isEmpty())
        assertEquals(VoicePhase.IDLE, chat.state.value.phase)
        speaker.wait = null
        chat.start(); runCurrent()
        assertEquals(listOf("我在"), speaker.spoken)
        assertEquals(1, mic.partials.size)
        chat.close()
    }
}

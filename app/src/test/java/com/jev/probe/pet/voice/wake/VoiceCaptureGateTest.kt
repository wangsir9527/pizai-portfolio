package com.jev.probe.pet.voice.wake

import com.jev.probe.pet.voice.VoiceCaptureGate
import com.jev.probe.pet.voice.VoiceException
import com.jev.probe.pet.voice.VoiceProblem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VoiceCaptureGateTest {
    @Test fun `other engine waits until the previous captures finally has really completed`() = runTest {
        val gate = VoiceCaptureGate()
        val cleanup = CompletableDeferred<Unit>()
        val order = mutableListOf<String>()
        val asr = backgroundScope.launch { gate.runCapture {
            order += "asr"
            try { awaitCancellation() } finally {
                withContext(NonCancellable) { cleanup.await() }
                order += "asr-release"
            }
        } }
        runCurrent()
        asr.cancel()
        backgroundScope.launch { gate.runCapture { order += "kws" } }
        runCurrent()
        assertEquals(listOf("asr"), order)
        cleanup.complete(Unit); runCurrent()
        assertEquals(listOf("asr", "asr-release", "kws"), order)
    }
    @Test fun `canceled waiter cannot start later after another engine releases`() = runTest {
        val gate = VoiceCaptureGate()
        val hold = CompletableDeferred<Unit>()
        var records = 0
        backgroundScope.launch { gate.runCapture { hold.await() } }
        runCurrent()
        val waiter = backgroundScope.launch { gate.runCapture { records++ } }
        runCurrent(); waiter.cancel(); hold.complete(Unit); runCurrent()
        assertEquals(0, records)
    }
    @Test fun `release failure refuses all future captures including queued ones`() = runTest {
        val gate = VoiceCaptureGate()
        val hold = CompletableDeferred<Unit>()
        backgroundScope.launch { gate.runCapture { hold.await(); gate.releaseFailed() } }
        runCurrent()
        var failure: Throwable? = null
        var records = 0
        backgroundScope.launch { failure = runCatching { gate.runCapture { records++ } }.exceptionOrNull() }
        runCurrent(); hold.complete(Unit); runCurrent()
        assertFalse(gate.isSafe)
        assertTrue(failure is VoiceException)
        assertEquals(VoiceProblem.AUDIO_BUSY, (failure as VoiceException).problem)
        assertEquals(0, records)
    }
}

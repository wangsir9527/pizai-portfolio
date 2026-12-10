package com.jev.probe.pet.voice.wake

import android.Manifest
import com.jev.probe.pet.voice.SherpaVoiceRecognizer
import com.jev.probe.pet.voice.VoiceCaptureGate
import com.jev.probe.pet.voice.VoiceException
import com.jev.probe.pet.voice.VoiceProblem
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AsrCaptureGateTest {
    @Test fun `real ASR entry waits for process capture owner even before native stream creation`() = runBlocking {
        withTimeout(5_000) {
            val app = RuntimeEnvironment.getApplication()
            shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val owner = async(Dispatchers.Default) { VoiceCaptureGate.shared.runCapture {
                entered.complete(Unit); release.await()
            } }
            entered.await()
            val recognizer = SherpaVoiceRecognizer(app)
            val starting = async(Dispatchers.Default) { runCatching { recognizer.listen { _, _ -> } }.exceptionOrNull() }
            try {
                delay(100)
                assertFalse("ASR must not create its stream while another engine still owns capture", starting.isCompleted)
                release.complete(Unit); owner.await()
                val failure = starting.await()
                // No prepare/JNI/microphone is invoked: a missing model is only evaluated after ownership.
                assertTrue(failure is VoiceException)
                assertEquals(VoiceProblem.RECOGNIZER, (failure as VoiceException).problem)
            } finally {
                release.complete(Unit)
                starting.cancel(); owner.cancel()
                recognizer.close()
            }
        }
    }
}

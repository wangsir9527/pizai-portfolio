package com.jev.probe.pet.voice

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SherpaVoiceRecognizerTest {
    @Test fun `initial silence allows eight seconds and spoken silence ends promptly`() {
        val config = sherpaVoiceConfig()
        assertEquals(8f, config.endpointConfig.rule1.minTrailingSilence, 0.01f)
        assertEquals(1.2f, config.endpointConfig.rule2.minTrailingSilence, 0.01f)
        assertEquals(16000, config.featConfig.sampleRate)
        assertFalse(config.modelConfig.debug)
    }

    @Test fun `listen rejects absent microphone permission before touching native or audio`() = runBlocking {
        val recognizer = SherpaVoiceRecognizer(RuntimeEnvironment.getApplication())
        try {
            val error = runCatching { recognizer.listen { _, _ -> fail("No partial without permission") } }.exceptionOrNull()
            assertEquals(VoiceProblem.PERMISSION, (error as VoiceException).problem)
        } finally { recognizer.close() }
    }
}

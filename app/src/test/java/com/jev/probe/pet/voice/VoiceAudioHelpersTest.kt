package com.jev.probe.pet.voice

import android.speech.tts.Voice
import android.speech.tts.TextToSpeech
import java.util.Locale
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceAudioHelpersTest {
    @Test fun `cleanup failures cannot skip remaining resource releases`() {
        val released = mutableListOf<Int>()
        voiceCleanup(
            { released.add(1); throw IllegalStateException("Audio stop failed") },
            { released.add(2); throw UnsatisfiedLinkError("Native release failed") },
            { released.add(3) }
        )
        assertEquals(listOf(1, 2, 3), released)
    }

    @Test fun `pcm conversion respects sample count and signed endpoints`() {
        val frame = voicePcmFrame(shortArrayOf(Short.MIN_VALUE, 0, Short.MAX_VALUE, 12), 3)
        assertArrayEquals(floatArrayOf(-1f, 0f, 0.9999695f), frame.samples, 0.000001f)
        assertTrue(frame.level in 0f..1f)
        assertEquals(0f, voicePcmFrame(shortArrayOf(0, 0), 2).level)
    }

    @Test fun `voice selection rejects network Chinese and offline English`() {
        val networkChinese = voice("zh-cloud", Locale.CHINA, true)
        val english = voice("en-local", Locale.US, false)
        assertNull(offlineChineseVoice(setOf(networkChinese, english)))
    }

    @Test fun `voice selection prefers mainland offline Mandarin`() {
        val taiwan = voice("zh-TW", Locale.TAIWAN, false)
        val china = voice("zh-CN", Locale.CHINA, false)
        assertEquals(china, offlineChineseVoice(setOf(taiwan, china)))
    }

    @Test fun `voice selection accepts the observed Oplus Chinese locale but keeps offline restrictions`() {
        val chinese = voice("local-cn", Locale("chn"), false)
        val english = voice("local-us", Locale("usa"), false)
        val network = voice("cloud-cn", Locale("chn"), true)
        val missing = Voice("missing-cn", Locale("chn"), 300, 300, false,
            setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))
        assertEquals(chinese, offlineChineseVoice(setOf(english, network, missing, chinese)))
        assertNull(offlineChineseVoice(setOf(english, network, missing)))
    }

    @Test fun `voice data requiring installation is not an available offline voice`() {
        val missingData = Voice("zh-missing", Locale.CHINA, 300, 300, false,
            setOf(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))
        assertNull(offlineChineseVoice(setOf(missingData)))
    }

    @Test fun `queued utterance completes only with matching finished id`() = runTest {
        val gate = VoiceUtteranceGate()
        val waiting = async { gate.await("round-1") {} }
        testScheduler.runCurrent()
        gate.done("other")
        assertFalse(waiting.isCompleted)
        gate.done("round-1")
        testScheduler.runCurrent()
        assertTrue(waiting.isCompleted)
        waiting.await()
    }

    @Test fun `stopped utterance rejects old completion after next utterance starts`() = runTest {
        val gate = VoiceUtteranceGate()
        val old = async { gate.await("old") {} }
        testScheduler.runCurrent()
        gate.stop()
        testScheduler.runCurrent()
        assertTrue(old.isCancelled)
        val current = async { gate.await("new") {} }
        testScheduler.runCurrent()
        gate.done("old")
        assertFalse(current.isCompleted)
        gate.done("new")
        current.await()
    }

    @Test fun `queue failure resumes with speaker problem`() = runTest {
        val gate = VoiceUtteranceGate()
        val waiting = async {
            runCatching { gate.await("bad") { throw VoiceException(VoiceProblem.SPEAKER) } }
        }
        testScheduler.runCurrent()
        assertEquals(VoiceProblem.SPEAKER, (waiting.await().exceptionOrNull() as VoiceException).problem)
    }

    private fun voice(name: String, locale: Locale, network: Boolean) =
        Voice(name, locale, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, network, emptySet())
}

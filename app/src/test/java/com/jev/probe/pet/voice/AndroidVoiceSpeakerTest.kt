package com.jev.probe.pet.voice

import android.media.AudioManager
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowTextToSpeech

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AndroidVoiceSpeakerTest {
    @Before fun mainDispatcher() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun restoreMain() { Dispatchers.resetMain() }

    @Test fun `initialization without offline Chinese voice is unavailable`() = runTest {
        ShadowTextToSpeech.addVoice(Voice("en", Locale.US, 300, 300, false, emptySet()))
        val speaker = AndroidVoiceSpeaker(RuntimeEnvironment.getApplication()) {}
        val prepared = async { runCatching { speaker.prepare() } }
        runCurrent()
        val tts = ShadowTextToSpeech.getLastTextToSpeechInstance()
        shadowOf(tts).onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(VoiceProblem.SPEAKER, (prepared.await().exceptionOrNull() as VoiceException).problem)
        assertTrue(shadowOf(tts).isShutdown)
        speaker.close()
    }

    @Test fun `speaker waits for finished playback and releases audio focus`() = runTest {
        ShadowTextToSpeech.addVoice(Voice("zh", Locale.CHINA, 300, 300, false, emptySet()))
        val context = RuntimeEnvironment.getApplication()
        val speaker = AndroidVoiceSpeaker(context) {}
        val prepared = async { speaker.prepare() }
        runCurrent()
        val tts = ShadowTextToSpeech.getLastTextToSpeechInstance()
        shadowOf(tts).onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        prepared.await()
        val spoken = async { speaker.speak("我在呢") }
        runCurrent()
        assertFalse(spoken.isCompleted)
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        spoken.await()
        assertEquals("我在呢", shadowOf(tts).lastSpokenText)
        assertNotNull(shadowOf(context.getSystemService(AudioManager::class.java)).lastAbandonedAudioFocusRequest)
        speaker.close()
    }

    @Test fun `close while preparing cancels initialization and shuts down engine`() = runTest {
        ShadowTextToSpeech.addVoice(Voice("zh", Locale.CHINA, 300, 300, false, emptySet()))
        val speaker = AndroidVoiceSpeaker(RuntimeEnvironment.getApplication()) {}
        val prepared = async { speaker.prepare() }
        runCurrent()
        val tts = ShadowTextToSpeech.getLastTextToSpeechInstance()
        speaker.close()
        shadowOf(tts).onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertTrue(prepared.isCancelled)
        assertTrue(shadowOf(tts).isShutdown)
    }

    @Test fun `focus loss stops playback and interrupts the session once`() = runTest {
        ShadowTextToSpeech.addVoice(Voice("zh", Locale.CHINA, 300, 300, false, emptySet()))
        val context = RuntimeEnvironment.getApplication()
        var interrupted = 0
        val speaker = AndroidVoiceSpeaker(context) { interrupted++ }
        val prepared = async { speaker.prepare() }
        runCurrent()
        val tts = ShadowTextToSpeech.getLastTextToSpeechInstance()
        shadowOf(tts).onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        prepared.await()
        val spoken = async { speaker.speak("我在呢") }
        runCurrent()
        val request = shadowOf(context.getSystemService(AudioManager::class.java)).lastAudioFocusRequest
        request.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        runCurrent()
        assertTrue(spoken.isCancelled)
        assertEquals(1, interrupted)
        assertTrue(shadowOf(tts).isStopped)
        speaker.close()
    }

    @Test fun `duplicate successful initialization cannot shut down prepared engine`() = runTest {
        ShadowTextToSpeech.addVoice(Voice("zh", Locale.CHINA, 300, 300, false, emptySet()))
        val speaker = AndroidVoiceSpeaker(RuntimeEnvironment.getApplication()) {}
        val prepared = async { speaker.prepare() }
        runCurrent()
        val tts = ShadowTextToSpeech.getLastTextToSpeechInstance()
        shadowOf(tts).onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        prepared.await()
        shadowOf(tts).onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(shadowOf(tts).isShutdown)
        speaker.close()
    }
}

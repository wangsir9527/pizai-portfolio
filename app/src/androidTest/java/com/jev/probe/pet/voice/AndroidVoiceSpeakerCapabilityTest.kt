package com.jev.probe.pet.voice

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Test
import org.junit.runner.RunWith

/** Checks the installed offline Chinese voice, without playing sound or opening a microphone. */
@RunWith(AndroidJUnit4::class)
class AndroidVoiceSpeakerCapabilityTest {
    @Test fun installedOfflineChineseVoiceCanPrepareWithoutPlayback() = runBlocking {
        val speaker = AndroidVoiceSpeaker(InstrumentationRegistry.getInstrumentation().targetContext)
        try {
            withTimeout(25000) { withContext(Dispatchers.Main.immediate) { speaker.prepare() } }
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) { speaker.close() }
        }
    }
}

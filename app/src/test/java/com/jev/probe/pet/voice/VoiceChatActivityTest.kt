package com.jev.probe.pet.voice

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.media.AudioManager
import android.widget.Button
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import com.jev.probe.VoiceChatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class VoiceChatActivityTest {
    class Activity : VoiceChatActivity() {
        var listens = 0
        var stops = 0
        var closes = 0
        var completeFirstListen = false
        var blockSpeech = false
        var speaks = 0
        var speakerStops = 0
        override fun createConversation(scope: CoroutineScope, allowed: () -> Boolean): VoiceConversation =
            VoiceConversation(scope, object : VoiceRecognizer {
                override suspend fun prepare() = Unit
                override suspend fun listen(onPartial: (String, Float) -> Unit): String? {
                    listens++
                    onPartial("皮崽在吗", 0.3f)
                    if (completeFirstListen && listens == 1) return "皮崽在吗"
                    awaitCancellation()
                }
                override fun stop() { stops++ }
                override fun close() { closes++ }
            }, object : VoiceSpeaker {
                override suspend fun prepare() = Unit
                override suspend fun speak(text: String) {
                    speaks++
                    if (blockSpeech) awaitCancellation()
                }
                override fun stop() { speakerStops++ }
                override fun close() = Unit
            }, VoiceDialogueGateway { "我在" }, allowed)
    }

    @Test fun `entry does not record and explicit start exposes listening then leaving stops it`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        assertEquals(0, activity.listens)
        activity.window.decorView.findViewWithTag<Button>("voice_start").performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)
        assertEquals("正在听你说", activity.window.decorView.findViewWithTag<TextView>("voice_status").text.toString())
        assertEquals("皮崽在吗", activity.window.decorView.findViewWithTag<TextView>("voice_partial").text.toString())
        controller.pause().stop(); shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(activity.stops > 0)
        controller.restart().start().resume(); shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)
        assertEquals("准备好陪你聊", activity.window.decorView.findViewWithTag<TextView>("voice_status").text.toString())
        controller.pause().stop().destroy()
        assertEquals(1, activity.closes)
    }

    @Test fun `missing permission never starts mic and grant requires explicit retry`() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        activity.window.decorView.findViewWithTag<Button>("voice_start").performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(0, activity.listens)
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        activity.onRequestPermissionsResult(710, arrayOf(Manifest.permission.RECORD_AUDIO), intArrayOf(android.content.pm.PackageManager.PERMISSION_GRANTED))
        assertEquals(0, activity.listens)
        activity.window.decorView.findViewWithTag<Button>("voice_start").performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)
        controller.pause().stop().destroy()
    }

    @Test fun `screen off immediately stops the microphone without restarting it`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        activity.window.decorView.findViewWithTag<Button>("voice_start").performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)

        activity.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(activity.stops > 0)
        assertEquals(1, activity.listens)
        assertEquals("准备好陪你聊", activity.window.decorView.findViewWithTag<TextView>("voice_status").text.toString())
        controller.pause().stop().destroy()
    }

    @Test fun `muted microphone and communication mode block recording even with permission`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val audio = activity.getSystemService(AudioManager::class.java)
        val start = activity.window.decorView.findViewWithTag<Button>("voice_start")

        audio.isMicrophoneMute = true
        start.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(0, activity.listens)

        audio.isMicrophoneMute = false
        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        start.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(0, activity.listens)

        audio.mode = AudioManager.MODE_NORMAL
        start.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)
        controller.pause().stop().destroy()
    }

    @Test fun `keyguard blocks recording until unlocked and explicitly started`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val keyguard = shadowOf(activity.getSystemService(KeyguardManager::class.java))
        val start = activity.window.decorView.findViewWithTag<Button>("voice_start")

        keyguard.setKeyguardLocked(true)
        start.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(0, activity.listens)

        keyguard.setKeyguardLocked(false)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(0, activity.listens)
        start.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)
        controller.pause().stop().destroy()
    }

    @Test fun `stop button cancels recording and requires another explicit start`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val start = activity.window.decorView.findViewWithTag<Button>("voice_start")
        start.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)

        activity.window.decorView.findViewWithTag<Button>("voice_stop").performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(activity.stops > 0)
        assertEquals(1, activity.listens)
        assertEquals("准备好陪你聊", activity.window.decorView.findViewWithTag<TextView>("voice_status").text.toString())

        start.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(2, activity.listens)
        controller.pause().stop().destroy()
        assertEquals(1, activity.closes)
    }

    @Test fun `changing to communication mode stops an active conversation`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val audio = activity.getSystemService(AudioManager::class.java)
        activity.window.decorView.findViewWithTag<Button>("voice_start").performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)

        audio.mode = AudioManager.MODE_IN_COMMUNICATION
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(activity.stops > 0)
        assertEquals("准备好陪你聊", activity.window.decorView.findViewWithTag<TextView>("voice_status").text.toString())

        audio.mode = AudioManager.MODE_NORMAL
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)
        controller.pause().stop().destroy()
    }

    @Test fun `system microphone mute stops live recording without resuming on unmute`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val audio = activity.getSystemService(AudioManager::class.java)
        activity.window.decorView.findViewWithTag<Button>("voice_start").performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)

        audio.isMicrophoneMute = true
        activity.sendBroadcast(Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(activity.stops > 0)
        assertEquals("准备好陪你聊", activity.window.decorView.findViewWithTag<TextView>("voice_status").text.toString())

        audio.isMicrophoneMute = false
        activity.sendBroadcast(Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)
        controller.pause().stop().destroy()
    }

    @Test fun `button during speech stops playback and opens a new listening turn`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get().apply { completeFirstListen = true; blockSpeech = true }
        val start = activity.window.decorView.findViewWithTag<Button>("voice_start")
        start.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.speaks)
        assertEquals("皮崽正在说", activity.window.decorView.findViewWithTag<TextView>("voice_status").text.toString())
        val stopsBefore = activity.speakerStops

        start.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()

        assertTrue(activity.speakerStops > stopsBefore)
        assertEquals(2, activity.listens)
        assertEquals("正在听你说", activity.window.decorView.findViewWithTag<TextView>("voice_status").text.toString())
        controller.pause().stop().destroy()
    }

    @Test fun `losing top resumed stops recording while resumed and regaining it needs explicit start`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val start = activity.window.decorView.findViewWithTag<Button>("voice_start")
        start.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)
        val stopsBefore = activity.stops

        controller.topActivityResumed(false)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(Lifecycle.State.RESUMED, activity.lifecycle.currentState)
        assertTrue(activity.stops > stopsBefore)
        assertEquals("准备好陪你聊", activity.window.decorView.findViewWithTag<TextView>("voice_status").text.toString())
        start.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)

        controller.topActivityResumed(true)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)
        start.performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(2, activity.listens)
        controller.pause().stop().destroy()
    }
}

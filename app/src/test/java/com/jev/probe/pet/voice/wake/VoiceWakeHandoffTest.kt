package com.jev.probe.pet.voice.wake

import android.Manifest
import android.app.KeyguardManager
import android.media.AudioManager
import android.content.Intent
import android.os.Looper
import android.os.Bundle
import android.os.PowerManager
import android.widget.Button
import com.jev.probe.VoiceChatActivity
import com.jev.probe.WakeWordService
import com.jev.probe.pet.voice.VoiceChatActivityTest.Activity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import java.time.Duration
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class VoiceWakeHandoffTest {
    class DelayedWakeService : WakeWordService() {
        val released = CompletableDeferred<Unit>()
        var cleaning = false
        private var captureFreed = true
        override fun createDetector(): WakeDetector = object : WakeDetector {
            override suspend fun prepare() = Unit
            override suspend fun awaitWake(onListening: () -> Unit) {
                captureFreed = false
                onListening()
                try { awaitCancellation() }
                finally {
                    cleaning = true
                    withContext(NonCancellable) { released.await() }
                    captureFreed = true
                }
            }
            override fun stop() = Unit
            override fun captureReleased() = captureFreed
            override fun close() = Unit
        }
    }
    private val app get() = RuntimeEnvironment.getApplication()
    private val session get() = WakeRuntime.session
    private fun ticket(): String = session.issueStart()!!.let {
        assertTrue(session.claimStart(it)); assertTrue(session.listening(it)); session.hit(it)!!
    }
    private fun intent(value: String) = Intent(app, Activity::class.java).putExtra(VoiceChatActivity.EXTRA_WAKE_TOKEN, value)
    @Before fun before() {
        session.stop()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        app.getSystemService(AudioManager::class.java).apply { mode = AudioManager.MODE_NORMAL; isMicrophoneMute = false }
    }
    @After fun after() { session.stop() }

    @Test fun `valid wake acknowledges once at foreground and greets before listening`() {
        val controller = Robolectric.buildActivity(Activity::class.java, intent(ticket())).setup()
        val activity = controller.get()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, activity.speaks)
        assertEquals(0, activity.listens)
        assertEquals(WakePhase.OFF, session.state.value.phase)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertEquals(1, activity.listens)
        controller.topActivityResumed(false).topActivityResumed(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, activity.speaks)
        assertEquals(1, activity.listens)
        controller.pause().stop().destroy()
    }
    @Test fun `arbitrary or replayed wake extras never auto record`() {
        val rejected = Robolectric.buildActivity(Activity::class.java, intent("not-issued")).setup()
        assertEquals(0, rejected.get().listens)
        assertEquals(0, rejected.get().speaks)
        rejected.pause().stop().destroy()
        val consumed = ticket()
        assertTrue(session.consumeWake(consumed))
        val replay = Robolectric.buildActivity(Activity::class.java, intent(consumed)).setup()
        assertEquals(0, replay.get().listens)
        assertEquals(0, replay.get().speaks)
        replay.pause().stop().destroy()
    }
    @Test fun `wake cannot record in background and interruption revokes its delayed intent`() {
        val controller = Robolectric.buildActivity(Activity::class.java, intent(ticket())).create().start().resume()
        val activity = controller.get()
        assertEquals(0, activity.speaks)
        activity.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        controller.topActivityResumed(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, activity.speaks)
        assertEquals(0, activity.listens)
        controller.pause().stop().destroy()
    }
    @Test fun `dark screen or denied permission discards wake without resuming on grant`() {
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        val controller = Robolectric.buildActivity(Activity::class.java, intent(ticket())).setup()
        val activity = controller.get()
        assertEquals(0, activity.speaks)
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        controller.topActivityResumed(true)
        assertEquals(0, activity.speaks)
        controller.pause().stop().destroy()
    }

    @Test fun `restored activity discards a wake intent without speaking or recording`() {
        val controller = Robolectric.buildActivity(Activity::class.java, intent(ticket())).setup(Bundle())
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertEquals(0, controller.get().speaks)
        assertEquals(0, controller.get().listens)
        assertFalse(controller.get().intent.hasExtra(VoiceChatActivity.EXTRA_WAKE_TOKEN))
        controller.pause().stop().destroy()
    }

    @Test fun `expired wake token never automatically greets or listens`() {
        val value = ticket()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(61))
        val controller = Robolectric.buildActivity(Activity::class.java, intent(value)).setup()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, controller.get().speaks)
        assertEquals(0, controller.get().listens)
        controller.pause().stop().destroy()
    }

    @Test fun `denied microphone discards automatic wake and permission grant does not retry`() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildActivity(Activity::class.java, intent(ticket())).setup()
        val activity = controller.get()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, activity.speaks)
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        activity.onRequestPermissionsResult(710, arrayOf(Manifest.permission.RECORD_AUDIO), intArrayOf(android.content.pm.PackageManager.PERMISSION_GRANTED))
        controller.topActivityResumed(true)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertEquals(0, activity.speaks)
        assertEquals(0, activity.listens)
        controller.pause().stop().destroy()
    }

    @Test fun `manual start on a dark screen cannot capture and lighting it does not start automatically`() {
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val start = activity.window.decorView.findViewWithTag<Button>("voice_start")
        start.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, activity.listens)
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, activity.listens)
        start.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, activity.listens)
        controller.pause().stop().destroy()
    }

    @Test fun `interrupted pending wake is revoked globally so an old notification cannot replay it`() {
        val value = ticket()
        val controller = Robolectric.buildActivity(Activity::class.java, intent(value)).create().start().resume()
        controller.get().sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(session.consumeWake(value))
        controller.pause().stop().destroy()
    }

    @Test fun `new intent handles a valid ticket once and replay leaves current listening intact`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val value = ticket()
        controller.newIntent(intent(value))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertEquals(1, activity.speaks)
        assertEquals(1, activity.listens)
        assertFalse(activity.intent.hasExtra(VoiceChatActivity.EXTRA_WAKE_TOKEN))
        controller.newIntent(intent(value))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(400))
        assertEquals(1, activity.speaks)
        assertEquals(1, activity.listens)
        controller.pause().stop().destroy()
    }

    @Test fun `manual chat waits for real wake cleanup and stop invalidates the delayed request`() {
        checkDelayedCleanup { activity, _ -> activity.window.decorView.findViewWithTag<Button>("voice_stop").performClick() }
    }

    @Test fun `screen off invalidates a manual chat request waiting for wake cleanup`() {
        checkDelayedCleanup { activity, _ ->
            // Android's display state is already dark before this asynchronous broadcast arrives.
            shadowOf(activity.getSystemService(PowerManager::class.java)).setIsInteractive(false)
            activity.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            // Deliver the interruption while physical cleanup is still blocked, then relight.
            // The retired generation must stay cancelled even though hardware is allowed again.
            shadowOf(Looper.getMainLooper()).idle()
            shadowOf(activity.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        }
    }

    @Test fun `release completion rechecks dark display even before a screen off broadcast is delivered`() {
        checkDelayedCleanup { activity, _ ->
            shadowOf(activity.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        }
    }

    @Test fun `losing top pane invalidates delayed manual chat even after pane becomes active again`() {
        checkDelayedCleanup { _, controller -> controller.topActivityResumed(false).topActivityResumed(true) }
    }

    @Test fun `rotating during wake cleanup never carries the manual start into the restored page`() {
        val serviceController = Robolectric.buildService(DelayedWakeService::class.java).create()
        val service = serviceController.get()
        var oldPage: org.robolectric.android.controller.ActivityController<Activity>? = null
        var restoredPage: org.robolectric.android.controller.ActivityController<Activity>? = null
        try {
            val owner = session.issueStart()!!
            service.onStartCommand(Intent(app, DelayedWakeService::class.java).setAction(WakeWordService.ACTION_ARM)
                .putExtra(WakeWordService.EXTRA_OWNER, owner), 0, 1)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(WakePhase.LISTENING, session.state.value.phase)
            val old = Robolectric.buildActivity(Activity::class.java).setup().also { oldPage = it }
            old.get().window.decorView.findViewWithTag<Button>("voice_start").performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(service.cleaning)
            assertEquals(0, old.get().listens)
            val saved = Bundle()
            old.saveInstanceState(saved).pause().stop().destroy()
            oldPage = null
            val restored = Robolectric.buildActivity(Activity::class.java).setup(saved).also { restoredPage = it }
            service.released.complete(Unit)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, old.get().listens)
            assertEquals(0, restored.get().listens)
            assertEquals(0, restored.get().speaks)
            restored.get().window.decorView.findViewWithTag<Button>("voice_start").performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, restored.get().listens)
        } finally {
            service.released.complete(Unit)
            oldPage?.pause()?.stop()?.destroy()
            restoredPage?.pause()?.stop()?.destroy()
            serviceController.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun `repeated manual start while wake cleanup is pending opens only one listening turn`() {
        val serviceController = Robolectric.buildService(DelayedWakeService::class.java).create()
        val service = serviceController.get()
        var page: org.robolectric.android.controller.ActivityController<Activity>? = null
        try {
            val owner = session.issueStart()!!
            service.onStartCommand(Intent(app, DelayedWakeService::class.java).setAction(WakeWordService.ACTION_ARM)
                .putExtra(WakeWordService.EXTRA_OWNER, owner), 0, 1)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(WakePhase.LISTENING, session.state.value.phase)
            val controller = Robolectric.buildActivity(Activity::class.java).setup().also { page = it }
            val activity = controller.get()
            val start = activity.window.decorView.findViewWithTag<Button>("voice_start")
            start.performClick()
            start.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(service.cleaning)
            assertEquals(0, activity.listens)
            service.released.complete(Unit)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, activity.listens)
            assertEquals(0, activity.speaks)
        } finally {
            service.released.complete(Unit)
            page?.pause()?.stop()?.destroy()
            serviceController.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test fun `opening standby controls first stops the current voice conversation`() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        try {
            activity.window.decorView.findViewWithTag<Button>("voice_start").performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, activity.listens)
            val stopsBefore = activity.stops
            val standby = activity.window.decorView.findViewWithTag<Button>("voice_wake")
            assertNotNull("当前聊天页应提供明确的待命入口", standby)
            standby.performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(activity.stops > stopsBefore)
            assertEquals(com.jev.probe.WakeWordActivity::class.java.name,
                shadowOf(activity).nextStartedActivity.component!!.className)
            assertEquals(1, activity.listens)
            assertEquals(0, activity.speaks)
        } finally { controller.pause().stop().destroy() }
    }

    private fun checkDelayedCleanup(interrupt: (Activity, org.robolectric.android.controller.ActivityController<Activity>) -> Unit) {
        val serviceController = Robolectric.buildService(DelayedWakeService::class.java).create()
        val service = serviceController.get()
        var controller: org.robolectric.android.controller.ActivityController<Activity>? = null
        try {
            val owner = session.issueStart()!!
            service.onStartCommand(Intent(app, DelayedWakeService::class.java).setAction(WakeWordService.ACTION_ARM)
                .putExtra(WakeWordService.EXTRA_OWNER, owner), 0, 1)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(WakePhase.LISTENING, session.state.value.phase)
            val page = Robolectric.buildActivity(Activity::class.java).setup()
            controller = page
            val activity = page.get()
            activity.window.decorView.findViewWithTag<Button>("voice_start").performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(service.cleaning)
            assertEquals(0, activity.listens)
            interrupt(activity, page)
            service.released.complete(Unit)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, activity.listens)
            assertEquals(0, activity.speaks)
            shadowOf(activity.getSystemService(PowerManager::class.java)).setIsInteractive(true)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(0, activity.listens)
            activity.window.decorView.findViewWithTag<Button>("voice_start").performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, activity.listens)
        } finally {
            service.released.complete(Unit)
            controller?.pause()?.stop()?.destroy()
            serviceController.destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }
}

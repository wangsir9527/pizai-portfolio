package com.jev.probe.pet.voice.wake

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.NotificationChannel
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Looper
import android.os.PowerManager
import android.widget.Button
import android.widget.TextView
import com.jev.probe.WakeWordActivity
import com.jev.probe.WakeWordService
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
class WakeWordActivityTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val session get() = WakeRuntime.session
    @Before fun before() {
        session.stop()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        app.getSystemService(AudioManager::class.java).apply { mode = AudioManager.MODE_NORMAL; isMicrophoneMute = false }
    }
    @After fun after() { session.stop() }
    private fun button(activity: WakeWordActivity, tag: String) = activity.window.decorView.findViewWithTag<Button>(tag)
    private fun status(activity: WakeWordActivity) = activity.window.decorView.findViewWithTag<TextView>("wake_status").text.toString()

    @Test fun `entry stays off and explicitly enabling emits one foreground arm intent`() {
        val controller = Robolectric.buildActivity(WakeWordActivity::class.java).setup()
        val activity = controller.get()
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertNull(shadowOf(app).nextStartedService)
        button(activity, "wake_start").performClick()
        val intent = shadowOf(app).nextStartedService
        assertNotNull(intent)
        assertEquals(WakeWordService::class.java.name, intent!!.component!!.className)
        assertEquals(WakeWordService.ACTION_ARM, intent.action)
        assertEquals(session.state.value.owner, intent.getStringExtra(WakeWordService.EXTRA_OWNER))
        assertEquals(WakePhase.ARMED, session.state.value.phase)
        button(activity, "wake_start").performClick()
        assertNull(shadowOf(app).nextStartedService)
        controller.pause().stop().destroy()
    }
    @Test fun `microphone grant callback cannot start standby without another button press`() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val controller = Robolectric.buildActivity(WakeWordActivity::class.java).setup()
        val activity = controller.get()
        button(activity, "wake_start").performClick()
        assertNull(shadowOf(app).nextStartedService)
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        activity.onRequestPermissionsResult(711, arrayOf(Manifest.permission.RECORD_AUDIO), intArrayOf(PackageManager.PERMISSION_GRANTED))
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertNull(shadowOf(app).nextStartedService)
        button(activity, "wake_start").performClick()
        assertNotNull(shadowOf(app).nextStartedService)
        controller.pause().stop().destroy()
    }
    @Test fun `notification permission and app notification denial refuse standby`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val controller = Robolectric.buildActivity(WakeWordActivity::class.java).setup()
        val activity = controller.get()
        button(activity, "wake_start").performClick()
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertNull(shadowOf(app).nextStartedService)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(NotificationManager::class.java)).setNotificationsEnabled(false)
        button(activity, "wake_start").performClick()
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertTrue(activity.window.decorView.findViewWithTag<TextView>("wake_hint").text.contains("通知"))
        controller.pause().stop().destroy()
    }
    @Test fun `nonactive pane dark display lock and call cannot issue consent`() {
        val controller = Robolectric.buildActivity(WakeWordActivity::class.java).setup()
        val activity = controller.get()
        controller.topActivityResumed(false)
        button(activity, "wake_start").performClick()
        assertEquals(WakePhase.OFF, session.state.value.phase)
        controller.topActivityResumed(true)
        val power = shadowOf(app.getSystemService(PowerManager::class.java))
        power.setIsInteractive(false)
        button(activity, "wake_start").performClick()
        assertEquals(WakePhase.OFF, session.state.value.phase)
        power.setIsInteractive(true)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        button(activity, "wake_start").performClick()
        assertEquals(WakePhase.OFF, session.state.value.phase)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        app.getSystemService(AudioManager::class.java).mode = AudioManager.MODE_IN_COMMUNICATION
        button(activity, "wake_start").performClick()
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertNull(shadowOf(app).nextStartedService)
        controller.pause().stop().destroy()
    }
    @Test fun `actual listening updates page and explicit stop revokes session`() {
        val controller = Robolectric.buildActivity(WakeWordActivity::class.java).setup()
        val activity = controller.get()
        val owner = session.issueStart()!!
        session.claimStart(owner); session.listening(owner)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("亮屏待命中", status(activity))
        button(activity, "wake_stop").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertEquals("待命已关闭", status(activity))
        controller.pause().stop().destroy()
    }
    @Test fun `leaving control page does not undo an explicitly enabled session`() {
        val controller = Robolectric.buildActivity(WakeWordActivity::class.java).setup()
        button(controller.get(), "wake_start").performClick()
        controller.pause().stop().destroy()
        assertEquals(WakePhase.ARMED, session.state.value.phase)
    }

    @Test fun `notification grant callback does not implicitly enable standby`() {
        shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val controller = Robolectric.buildActivity(WakeWordActivity::class.java).setup()
        val activity = controller.get()
        button(activity, "wake_start").performClick()
        assertNull(shadowOf(app).nextStartedService)
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        activity.onRequestPermissionsResult(711, arrayOf(Manifest.permission.POST_NOTIFICATIONS), intArrayOf(PackageManager.PERMISSION_GRANTED))
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertNull(shadowOf(app).nextStartedService)
        button(activity, "wake_start").performClick()
        assertNotNull(shadowOf(app).nextStartedService)
        controller.pause().stop().destroy()
    }

    @Test fun `blocked standby channel refuses microphone even when app notifications are enabled`() {
        val notifications = app.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel("pizai_voice_wake", "呼叫待命", NotificationManager.IMPORTANCE_NONE))
        val controller = Robolectric.buildActivity(WakeWordActivity::class.java).setup()
        val activity = controller.get()
        button(activity, "wake_start").performClick()
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertNull(shadowOf(app).nextStartedService)
        assertTrue(activity.window.decorView.findViewWithTag<TextView>("wake_hint").text.contains("通知"))
        controller.pause().stop().destroy()
    }
}

package com.jev.probe.pet.voice.wake

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Looper
import android.os.PowerManager
import com.jev.probe.VoiceChatActivity
import com.jev.probe.WakeWordService
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowSystemClock

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class WakeWordServiceTest {
    private val scheduler = TestCoroutineScheduler()
    private val controllers = mutableListOf<ServiceController<TestService>>()
    private val app get() = RuntimeEnvironment.getApplication()
    private val session get() = WakeRuntime.session

    /** Only native preparation and physical audio are substituted. Service/session/notifications stay real. */
    class FakeDetector : WakeDetector {
        var ready = CompletableDeferred<Unit>().apply { complete(Unit) }
        val hit = CompletableDeferred<Unit>()
        var cleanupGate: CompletableDeferred<Unit>? = null
        var released = false
        var releaseSucceeded = true
        var prepares = 0
        var listens = 0
        var stops = 0
        var closes = 0
        override suspend fun prepare() { prepares++; ready.await() }
        override suspend fun awaitWake(onListening: () -> Unit) {
            listens++
            onListening()
            try { hit.await() }
            finally {
                withContext(NonCancellable) { cleanupGate?.await() }
                released = true
            }
        }
        override fun stop() { stops++ }
        override fun captureReleased(): Boolean = listens == 0 || (released && releaseSucceeded)
        override fun close() { closes++ }
    }

    class TestService : WakeWordService() {
        val detectors = mutableListOf<FakeDetector>()
        var nextDetector = FakeDetector()
        override fun createDetector(): WakeDetector = nextDetector.also { detectors.add(it) }
    }

    @Before fun setup() {
        Dispatchers.setMain(StandardTestDispatcher(scheduler))
        session.stop()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        app.getSystemService(AudioManager::class.java).apply {
            isMicrophoneMute = false
            mode = AudioManager.MODE_NORMAL
        }
        ShadowSettings.setCanDrawOverlays(true)
    }

    @After fun cleanup() {
        controllers.forEach { it.get().detectors.forEach { detector -> detector.cleanupGate?.complete(Unit) } }
        controllers.forEach { it.destroy() }
        scheduler.runCurrent()
        session.stop()
        Dispatchers.resetMain()
    }

    private fun service(): TestService = Robolectric.buildService(TestService::class.java).create()
        .also { controllers.add(it) }.get()

    private fun arm(service: TestService, owner: String = requireNotNull(session.issueStart()), startId: Int = 1): String {
        service.onStartCommand(Intent(app, WakeWordService::class.java).setAction(WakeWordService.ACTION_ARM)
            .putExtra(WakeWordService.EXTRA_OWNER, owner), 0, startId)
        scheduler.runCurrent()
        return owner
    }

    private fun stop(service: TestService, owner: String, startId: Int = 2) {
        service.onStartCommand(Intent(app, WakeWordService::class.java).setAction(WakeWordService.ACTION_STOP)
            .putExtra(WakeWordService.EXTRA_OWNER, owner), 0, startId)
        scheduler.runCurrent()
    }

    private fun elapse(millis: Long) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(millis))
        scheduler.advanceTimeBy(millis)
        scheduler.runCurrent()
        shadowOf(Looper.getMainLooper()).idle()
        scheduler.runCurrent()
    }

    @Test fun `manifest grants microphone foreground type on private service`() {
        val info = runCatching { app.packageManager.getServiceInfo(
            ComponentName(app, WakeWordService::class.java), 0) }.getOrNull()
        assertNotNull("The wake service must be declared", info)
        assertFalse(info!!.exported)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, info.foregroundServiceType)
        val permissions = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions
        assertNotNull(permissions)
        assertTrue(permissions!!.contains(Manifest.permission.FOREGROUND_SERVICE_MICROPHONE))
    }

    @Test fun `null and unissued start do not construct detector and are not sticky`() {
        val service = service()
        assertEquals(android.app.Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1))
        arm(service, "unissued", 2)
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertTrue(service.detectors.isEmpty())
        assertNull(shadowOf(service).lastForegroundNotification)
    }

    @Test fun `foreground notification precedes preparing and only real readiness becomes listening`() {
        val service = service()
        service.nextDetector.ready = CompletableDeferred()
        val owner = arm(service)
        assertEquals(WakePhase.PREPARING, session.state.value.phase)
        assertNotNull(shadowOf(service).lastForegroundNotification)
        assertEquals(0, service.nextDetector.listens)
        service.nextDetector.ready.complete(Unit)
        scheduler.runCurrent()
        assertEquals(WakePhase.LISTENING, session.state.value.phase)
        assertEquals(owner, session.state.value.owner)
    }

    @Test fun `replayed start while listening cannot create another recorder`() {
        val service = service()
        val owner = arm(service)
        arm(service, owner, 2)
        assertEquals(WakePhase.LISTENING, session.state.value.phase)
        assertEquals(1, service.detectors.size)
    }

    @Test fun `stop closes microphone and late hit cannot open conversation`() {
        val service = service()
        val owner = arm(service)
        stop(service, owner)
        service.nextDetector.hit.complete(Unit)
        scheduler.runCurrent()
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertTrue(service.nextDetector.released)
        assertTrue(service.nextDetector.closes > 0)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun `hit releases audio then publishes one ticket but launch attempt is not acknowledgement`() {
        val service = service()
        arm(service)
        service.nextDetector.hit.complete(Unit)
        scheduler.runCurrent()
        assertTrue(service.nextDetector.released)
        assertEquals(WakePhase.READY, session.state.value.phase)
        val intent = shadowOf(app).nextStartedActivity
        assertNotNull(intent)
        assertEquals(VoiceChatActivity::class.java.name, intent!!.component!!.className)
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
        assertFalse(shadowOf(service).isStoppedBySelf)
        val ticket = intent.getStringExtra(VoiceChatActivity.EXTRA_WAKE_TOKEN)
        assertNotNull(ticket)
        assertTrue(session.consumeWake(ticket!!))
        elapse(600)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(WakePhase.OFF, session.state.value.phase)
    }

    @Test fun `no overlay permission leaves a notification entry with no background launch`() {
        ShadowSettings.setCanDrawOverlays(false)
        val service = service()
        arm(service)
        service.nextDetector.hit.complete(Unit)
        scheduler.runCurrent()
        assertNull(shadowOf(app).nextStartedActivity)
        assertEquals(WakePhase.READY, session.state.value.phase)
        val notification = shadowOf(service).lastForegroundNotification
        assertNotNull(notification!!.contentIntent)
        notification.contentIntent.send()
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(VoiceChatActivity::class.java.name, intent!!.component!!.className)
        assertNotNull(intent.getStringExtra(VoiceChatActivity.EXTRA_WAKE_TOKEN))
        elapse(60_001)
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test fun `notification stop acts on its owner and cancels waiting detector`() {
        val service = service()
        val owner = arm(service)
        val notification = shadowOf(service).lastForegroundNotification
        assertNotNull(notification)
        assertTrue(notification!!.actions.isNotEmpty())
        // Inspect the explicit stop request emitted by the real notification.
        notification.actions.first().actionIntent.send()
        val stopIntent = shadowOf(app).nextStartedService
        assertNotNull(stopIntent)
        assertEquals(WakeWordService.ACTION_STOP, stopIntent!!.action)
        assertEquals(owner, stopIntent.getStringExtra(WakeWordService.EXTRA_OWNER))
        service.onStartCommand(stopIntent, 0, 2)
        scheduler.runCurrent()
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertTrue(service.nextDetector.released)
    }

    @Test fun `permission or notification denial cannot begin preparing`() {
        for (permission in listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)) {
            shadowOf(app).denyPermissions(permission)
            val service = service()
            val owner = arm(service)
            assertEquals(WakePhase.ERROR, session.state.value.phase)
            assertTrue(service.detectors.isEmpty())
            assertTrue(shadowOf(service).isStoppedBySelf)
            session.end(owner)
            shadowOf(app).grantPermissions(permission)
        }
    }

    @Test fun `expired start permit cannot initialize microphone`() {
        val owner = requireNotNull(session.issueStart())
        elapse(30_001)
        val service = service()
        arm(service, owner)
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertTrue(service.detectors.isEmpty())
        assertNull(shadowOf(service).lastForegroundNotification)
    }

    @Test fun `locked device and active communication refuse initial capture`() {
        val keyguard = shadowOf(app.getSystemService(KeyguardManager::class.java))
        keyguard.setKeyguardLocked(true)
        val lockedService = service()
        val owner = arm(lockedService)
        assertEquals(WakePhase.ERROR, session.state.value.phase)
        assertTrue(lockedService.detectors.isEmpty())
        session.end(owner)
        keyguard.setKeyguardLocked(false)
        app.getSystemService(AudioManager::class.java).mode = AudioManager.MODE_IN_COMMUNICATION
        val callService = service()
        arm(callService)
        assertEquals(WakePhase.ERROR, session.state.value.phase)
        assertTrue(callService.detectors.isEmpty())
    }

    @Test fun `blocked wake notification channel refuses microphone activation`() {
        app.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(WakeWordService.CHANNEL_ID, "语音待命", NotificationManager.IMPORTANCE_NONE))
        val service = service()
        arm(service)
        assertEquals(WakePhase.ERROR, session.state.value.phase)
        assertTrue(service.detectors.isEmpty())
        assertTrue(shadowOf(service).isStoppedBySelf)
    }

    @Test fun `old notification and stop cannot acquire a later wake ticket`() {
        val oldService = service()
        arm(oldService)
        oldService.nextDetector.hit.complete(Unit)
        scheduler.runCurrent()
        assertEquals(WakePhase.READY, session.state.value.phase)
        val oldNotification = shadowOf(oldService).lastForegroundNotification!!
        val oldTicket = shadowOf(app).nextStartedActivity!!.getStringExtra(VoiceChatActivity.EXTRA_WAKE_TOKEN)!!
        assertTrue(session.consumeWake(oldTicket))
        elapse(600)

        val newService = service()
        val owner = arm(newService)
        newService.nextDetector.hit.complete(Unit)
        scheduler.runCurrent()
        assertEquals(WakePhase.READY, session.state.value.phase)
        val newTicket = shadowOf(app).nextStartedActivity!!.getStringExtra(VoiceChatActivity.EXTRA_WAKE_TOKEN)!!
        oldNotification.contentIntent.send()
        val replayed = shadowOf(app).nextStartedActivity!!.getStringExtra(VoiceChatActivity.EXTRA_WAKE_TOKEN)!!
        assertEquals(oldTicket, replayed)
        assertNotEquals(newTicket, replayed)
        assertFalse(session.consumeWake(replayed))

        oldNotification.actions.first().actionIntent.send()
        newService.onStartCommand(shadowOf(app).nextStartedService, 0, 3)
        scheduler.runCurrent()
        assertEquals(WakePhase.READY, session.state.value.phase)
        assertEquals(owner, session.state.value.owner)
        assertFalse(shadowOf(newService).isStoppedBySelf)
        assertTrue(session.consumeWake(newTicket))
    }

    @Test fun `failed physical release refuses the manual chat handoff`() {
        val service = service()
        service.nextDetector.releaseSucceeded = false
        arm(service)
        var outcome: Result<Unit>? = null
        CoroutineScope(Dispatchers.Main).launch { outcome = runCatching { WakeWordService.stopAndAwait(app) } }
        scheduler.runCurrent()
        assertNotNull(outcome)
        assertTrue(outcome!!.isFailure)
        assertEquals(WakeProblem.AUDIO_BUSY, (outcome!!.exceptionOrNull() as WakeException).problem)
    }

    @Test fun `screen off ends live listening and screen on cannot resume it`() {
        val service = service()
        arm(service)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(Looper.getMainLooper()).idle()
        scheduler.runCurrent()
        assertEquals(WakePhase.ERROR, session.state.value.phase)
        assertTrue(service.nextDetector.released)
        app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
        shadowOf(Looper.getMainLooper()).idle()
        scheduler.runCurrent()
        assertEquals(1, service.detectors.size)
        assertEquals(WakePhase.ERROR, session.state.value.phase)
    }

    @Test fun `lock mute call and permission loss are caught by bounded health checks`() {
        val interruptions: List<() -> Unit> = listOf(
            { shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true) },
            { app.getSystemService(AudioManager::class.java).isMicrophoneMute = true },
            { app.getSystemService(AudioManager::class.java).mode = AudioManager.MODE_IN_COMMUNICATION },
            { shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO) },
            { shadowOf(app).denyPermissions(Manifest.permission.POST_NOTIFICATIONS) }
        )
        for (interrupt in interruptions) {
            val service = service()
            val owner = arm(service)
            interrupt()
            elapse(1_001)
            assertEquals(WakePhase.ERROR, session.state.value.phase)
            assertTrue(service.nextDetector.released)
            assertTrue(shadowOf(service).isStoppedBySelf)
            session.end(owner)
            shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
            app.getSystemService(AudioManager::class.java).apply { isMicrophoneMute = false; mode = AudioManager.MODE_NORMAL }
            shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    @Test fun `preparation timeout closes resources and keeps an error after destruction`() {
        val service = service()
        service.nextDetector.ready = CompletableDeferred()
        arm(service)
        elapse(30_001)
        assertEquals(WakePhase.ERROR, session.state.value.phase)
        assertEquals(0, service.nextDetector.listens)
        assertTrue(service.nextDetector.closes > 0)
        val message = session.state.value.message
        controllers.last().destroy()
        controllers.removeAt(controllers.lastIndex)
        scheduler.runCurrent()
        assertEquals(WakePhase.ERROR, session.state.value.phase)
        assertEquals(message, session.state.value.message)
    }

    @Test fun `thirty minute limit stops capture without automatic restart`() {
        val service = service()
        arm(service)
        elapse(30 * 60 * 1_000L + 1)
        assertNotEquals(WakePhase.LISTENING, session.state.value.phase)
        assertTrue(service.nextDetector.released)
        assertTrue(shadowOf(service).isStoppedBySelf)
        elapse(1_000)
        assertEquals(1, service.detectors.size)
    }

    @Test fun `old cleanup waits before new microphone and cannot close the newer session`() {
        val service = service()
        val old = service.nextDetector
        old.cleanupGate = CompletableDeferred()
        val oldOwner = arm(service)
        stop(service, oldOwner, 2)
        service.nextDetector = FakeDetector()
        val newOwner = arm(service, startId = 3)
        assertEquals(1, service.detectors.size)
        old.cleanupGate!!.complete(Unit)
        scheduler.runCurrent()
        assertEquals(2, service.detectors.size)
        assertTrue(old.released)
        assertEquals(newOwner, session.state.value.owner)
        assertEquals(WakePhase.LISTENING, session.state.value.phase)
        stop(service, oldOwner, 4)
        assertEquals(WakePhase.LISTENING, session.state.value.phase)
        assertEquals(newOwner, session.state.value.owner)
    }

    @Test fun `manual chat waits for real capture release before its handoff returns`() {
        val service = service()
        val detector = service.nextDetector
        detector.cleanupGate = CompletableDeferred()
        arm(service)
        var readyToChat = false
        CoroutineScope(Dispatchers.Main).launch {
            WakeWordService.stopAndAwait(app)
            readyToChat = true
        }
        scheduler.runCurrent()
        assertEquals(WakePhase.OFF, session.state.value.phase)
        assertFalse(readyToChat)
        assertFalse(detector.released)
        detector.cleanupGate!!.complete(Unit)
        scheduler.runCurrent()
        assertTrue(detector.released)
        assertTrue(readyToChat)
    }

    @Test fun `destroying old service cannot erase active instance used by manual chat shutdown`() {
        val oldService = service()
        val oldOwner = arm(oldService)
        stop(oldService, oldOwner)
        val newService = service()
        val newOwner = arm(newService)
        controllers.first().destroy()
        controllers.removeAt(0)
        scheduler.runCurrent()
        assertEquals(newOwner, session.state.value.owner)
        assertEquals(WakePhase.LISTENING, session.state.value.phase)
        var readyToChat = false
        CoroutineScope(Dispatchers.Main).launch { WakeWordService.stopAndAwait(app); readyToChat = true }
        scheduler.runCurrent()
        assertTrue(readyToChat)
        assertTrue(newService.nextDetector.released)
        assertEquals(WakePhase.OFF, session.state.value.phase)
    }
}

package com.jev.probe.pet.sound

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.app.KeyguardManager
import android.os.Looper
import android.os.PowerManager
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import com.jev.probe.capture.ChatCaptureAmbientSceneTest
import com.jev.probe.capture.ChatCaptureComposition
import com.jev.probe.pet.core.PresenceMode
import com.jev.probe.pet.core.PetAnimation
import com.jev.probe.pet.integration.chat.MemorySummaryLoader
import com.jev.probe.pet.integration.model.ModelEndpoint
import com.jev.probe.pet.integration.model.ModelEndpointProvider
import com.jev.probe.pet.memory.KnowledgeRepository
import com.jev.probe.pet.memory.support.InMemoryPetMemoryRepository
import com.jev.probe.pet.overlay.PetOverlayHost
import com.jev.probe.pet.overlay.PetWindowSurface
import com.jev.probe.pet.overlay.PetSpriteView
import com.jev.probe.settings.AppSettings
import com.jev.probe.settings.AppSettingsDraft
import java.lang.reflect.Proxy
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ChatCaptureAmbientSceneTest.FocusMetadataShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
class ChatCaptureSoundTest {
    @After fun restoreMain() { Dispatchers.resetMain() }
    private fun advance(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private suspend fun TestScope.fixture(test: suspend (AppSettings, ChatCaptureComposition, PetSpriteView, PetOverlayHost, SoundTestHardware) -> Unit) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val controller = Robolectric.buildService(ChatCaptureAmbientSceneTest.SceneService::class.java).create()
        val service = controller.get()
        Shadow.extract<ChatCaptureAmbientSceneTest.FocusMetadataShadow>(service.sceneRoot).inputFocus =
            AccessibilityNodeInfo.obtain().apply { isEditable = false; isFocused = true }
        shadowOf(service.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), ResolveInfo().apply {
                activityInfo = ActivityInfo().apply { packageName = "com.miui.home"; name = "Home" }
            })
        shadowOf(service.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        shadowOf(service.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        ShadowSettings.setCanDrawOverlays(true)
        val settings = AppSettings(service)
        settings.replace(AppSettingsDraft.Default.copy(petPresenceMode = PresenceMode.ACTIVE, petFixedPosition = true))
        val hardware = SoundTestHardware(service)
        val knowledge = Proxy.newProxyInstance(KnowledgeRepository::class.java.classLoader,
            arrayOf(KnowledgeRepository::class.java)) { _, method, _ -> error("No chat access: ${method.name}") } as KnowledgeRepository
        val root = ChatCaptureComposition(service, settings, ModelEndpointProvider { ModelEndpoint("", "", "", emptyMap()) },
            knowledge, InMemoryPetMemoryRepository(), MemorySummaryLoader { _, _ -> emptyList() })
        try {
            root.start(); root.recheckCurrent(); runCurrent()
            val pet = WindowInspector.getGlobalWindowViews().filterIsInstance<PetSpriteView>().single()
            val host = ChatCaptureComposition::class.java.getDeclaredField("petOverlayHost").apply { isAccessible = true }.get(root) as PetOverlayHost
            assertSame(hardware.session, PetSoundSession.get(service))
            test(settings, root, pet, host, hardware)
        } finally { root.stopAndJoin(); controller.destroy() }
    }
    private fun touch(pet: PetSpriteView, action: Int, x: Float = 20f) {
        val event = MotionEvent.obtain(0, android.os.SystemClock.uptimeMillis(), action, x, 20f, 0)
        try { pet.dispatchTouchEvent(event) } finally { event.recycle() }
    }
    private fun tap(pet: PetSpriteView) { touch(pet, MotionEvent.ACTION_DOWN); touch(pet, MotionEvent.ACTION_UP) }

    @Test fun legalTouchUsesSavedSwitchAndCooldownButCancelMultitouchAndMenuNeverCall() = runTest {
        fixture { settings, root, pet, _, audio ->
            tap(pet); assertTrue(audio.plays.isEmpty())
            settings.replace(settings.currentDraft().copy(petSound = PetSoundSettings(interaction = true)))
            root.recheckCurrent(); runCurrent()
            tap(pet); tap(pet)
            assertEquals(listOf(PetSoundId.GREETING), audio.plays.map { it.first })
            advance(5_000)
            touch(pet, MotionEvent.ACTION_DOWN); touch(pet, MotionEvent.ACTION_MOVE, -200f); touch(pet, MotionEvent.ACTION_UP, -200f)
            assertEquals(listOf(PetSoundId.GREETING, PetSoundId.PROTEST), audio.plays.map { it.first })
            advance(5_000)
            touch(pet, MotionEvent.ACTION_DOWN); touch(pet, MotionEvent.ACTION_CANCEL); touch(pet, MotionEvent.ACTION_UP)
            touch(pet, MotionEvent.ACTION_DOWN); touch(pet, MotionEvent.ACTION_POINTER_DOWN); touch(pet, MotionEvent.ACTION_UP)
            touch(pet, MotionEvent.ACTION_DOWN); advance(ViewConfiguration.getLongPressTimeout().toLong() + 1); touch(pet, MotionEvent.ACTION_UP)
            assertEquals(2, audio.plays.size)
        }
    }

    @Test fun leaseStopsEvenAfterTouchAlreadyDisabledAmbientAndOldServiceCannotStopPreview() = runTest {
        fixture { settings, root, pet, host, audio ->
            settings.replace(settings.currentDraft().copy(petSound = PetSoundSettings(interaction = true)))
            root.recheckCurrent(); tap(pet)
            assertTrue("legal tap must play while finger owns ambient exclusion", audio.audible)
            host.onInteractionStart(); assertFalse(host.canRunAmbient)
            val lease = host.acquire()
            assertFalse("lease must stop without another window event", audio.audible)
            lease.close(); assertFalse(audio.audible)
            val preview = audio.session.acquire(PetSoundEnvironment(true,true,true,true,false,true,true,true,true,false,false))
            advance(5_000)
            assertEquals(PetSoundResult.STARTED, audio.session.preview(preview, "preview", PetSoundId.AFFECTION, 40))
            host.detach(); root.recheckCurrent(); runCurrent()
            assertTrue("service scene updates must not reclaim preview", audio.audible)
            root.stopAndJoin()
            assertTrue("old service shutdown must not stop preview", audio.audible)
            audio.session.release(preview)
            assertFalse(audio.audible)
        }
    }

    @Test fun proactiveWaitIsThirtyMinutesStableAcrossEventsCancelsOnLowAndHasThreePerDayBudget() = runTest {
        fixture { settings, root, _, host, audio ->
            settings.replace(settings.currentDraft().copy(petSound = PetSoundSettings(proactive = true)))
            root.recheckCurrent(); runCurrent()
            repeat(89) { advance(20_000); root.recheckCurrent(); runCurrent() }
            assertTrue(audio.plays.isEmpty())
            advance(20_000)
            assertEquals(1, audio.plays.size)
            settings.replace(settings.currentDraft().copy(petPresenceMode = PresenceMode.LOW_DISTURBANCE))
            root.recheckCurrent(); advance(600_000)
            assertEquals(1, audio.plays.size)
            settings.replace(settings.currentDraft().copy(petPresenceMode = PresenceMode.ACTIVE))
            root.recheckCurrent(); advance(1_799_999)
            assertEquals("returning HOME must not reuse the cancelled old deadline", 1, audio.plays.size)
            advance(1)
            assertEquals(2, audio.plays.size)
            repeat(2) { advance(1_800_000) }
            assertEquals(3, audio.plays.size)
            host.detach(); root.stopAndJoin(); advance(1_800_000)
            assertFalse(audio.audible)
            assertEquals(3, AppSettings(settingsContext(root)).soundBudgetStore.load().proactiveCount)
        }
        fixture { settings, root, _, _, audio ->
            settings.replace(settings.currentDraft().copy(petSound = PetSoundSettings(proactive = true)))
            root.recheckCurrent(); advance(1_800_000)
            assertEquals(3, settings.soundBudgetStore.load().proactiveCount)
            assertTrue("service/session reconstruction cannot reset today's budget", audio.plays.isEmpty())
        }
    }

    @Test fun lockingAndHidingStopImmediatelyAndShutdownRejectsOldHostCallback() = runTest {
        fixture { settings, root, pet, host, audio ->
            settings.replace(settings.currentDraft().copy(petSound = PetSoundSettings(interaction = true)))
            root.recheckCurrent(); tap(pet)
            assertTrue(audio.audible)
            val service = settingsContext(root)
            val keyguard = service.getSystemService(KeyguardManager::class.java)
            shadowOf(keyguard).setKeyguardLocked(true)
            service.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle(); runCurrent()
            assertFalse(audio.audible)
            shadowOf(keyguard).setKeyguardLocked(false)
            root.recheckCurrent(); runCurrent()
            assertFalse("unlock never replays the old request", audio.audible)
            val currentPet = WindowInspector.getGlobalWindowViews().filterIsInstance<PetSpriteView>().single()
            advance(5_000); tap(currentPet)
            assertTrue(audio.audible)
            host.detach()
            assertFalse(audio.audible)
            val late = requireNotNull(host.onSoundAvailabilityChanged)
            root.stopAndJoin()
            assertNull(host.onSoundAvailabilityChanged)
            late(); root.recheckCurrent(); tap(currentPet); advance(1_800_000)
            assertFalse(audio.audible)
            assertEquals(2, audio.plays.size)
        }
    }

    @Test fun throwingActivityListenerStillStopsSoundAtTerminalShutdown() = runTest {
        fixture { settings, root, pet, host, audio ->
            settings.replace(settings.currentDraft().copy(petSound = PetSoundSettings(interaction = true)))
            root.recheckCurrent(); tap(pet)
            assertTrue(audio.audible)
            // Taps exclude ambient movement; end that exclusion so shutdown changes both permissions.
            host.onInteractionEnd()
            assertTrue(host.canRunAmbient)
            val previous = host.onActivityAvailabilityChanged
            val failure = IllegalStateException("activity listener failed")
            host.onActivityAvailabilityChanged = { throw failure }
            try {
                assertSame(failure, runCatching { host.prepareShutdown() }.exceptionOrNull())
                assertFalse(host.canPlaySound)
                assertFalse("activity failure must not skip the immediate sound safety notification", audio.audible)
                assertEquals(1, audio.plays.size)
            } finally { host.onActivityAvailabilityChanged = previous }
        }
    }

    @Test fun throwingPetRemovalStillStopsSoundBeforeReturningDetachFailure() = runTest {
        fixture { settings, root, pet, host, audio ->
            settings.replace(settings.currentDraft().copy(petSound = PetSoundSettings(interaction = true)))
            root.recheckCurrent(); tap(pet)
            assertTrue(audio.audible)
            val field = PetOverlayHost::class.java.getDeclaredField("pet").apply { isAccessible = true }
            val surface = field.get(host) as PetWindowSurface
            val failure = IllegalStateException("pet removal failed")
            field.set(host, object : PetWindowSurface by surface {
                override fun remove() { throw failure }
            })
            try {
                assertSame(failure, runCatching { host.detach() }.exceptionOrNull())
                assertFalse(host.canPlaySound)
                assertFalse("failed remove must stop sound without another window event", audio.audible)
                assertTrue("the throwing surface remains attached until cleanup can retry", host.isAttached)
                assertEquals(1, audio.plays.size)
            } finally {
                field.set(host, surface)
                host.detach()
            }
        }
    }

    private suspend fun TestScope.waitingInterruption(start: (PetOverlayHost) -> Unit, end: (PetOverlayHost) -> Unit) {
        fixture { settings, root, _, host, audio ->
            settings.replace(settings.currentDraft().copy(petSound = PetSoundSettings(proactive = true)))
            root.recheckCurrent(); runCurrent()
            advance(1_799_000)
            start(host)
            assertTrue("only proactive sound is excluded", host.canPlaySound)
            advance(2_000)
            assertTrue("interruption must cancel the pending proactive deadline", audio.plays.isEmpty())
            end(host)
            advance(240) // Finish a drag's existing settling animation before starting the new wait.
            advance(1_799_000)
            assertTrue("recovery must start a fresh thirty-minute wait", audio.plays.isEmpty())
            advance(1_000)
            assertEquals(1, audio.plays.size)
        }
    }
    @Test fun dragCancelsQueuedProactiveSoundAndRecoveryWaitsAgain() = runTest {
        waitingInterruption({ it.onDrag(100, 200) }, { it.onDragEnd(100, 200) })
    }
    @Test fun panelCancelsQueuedProactiveSoundAndRecoveryWaitsAgain() = runTest {
        waitingInterruption({ it.panel.open() }, { it.panel.close() })
    }
    @Test fun priorityActionCancelsQueuedProactiveSoundAndRecoveryWaitsAgain() = runTest {
        waitingInterruption({ it.play(PetAnimation.THINKING) }, { it.play(PetAnimation.IDLE) })
    }

    private suspend fun TestScope.playingInterruption(interrupt: (PetOverlayHost) -> Unit) {
        fixture { settings, root, _, host, audio ->
            settings.replace(settings.currentDraft().copy(petSound = PetSoundSettings(proactive = true)))
            root.recheckCurrent(); runCurrent(); advance(1_800_000)
            assertTrue(audio.audible)
            interrupt(host)
            assertTrue(host.canPlaySound)
            assertFalse("host interruption must synchronously stop the proactive stream", audio.audible)
        }
    }
    @Test fun dragStopsPlayingProactiveSound() = runTest { playingInterruption { it.onDrag(100, 200) } }
    @Test fun panelStopsPlayingProactiveSound() = runTest { playingInterruption { it.panel.open() } }
    @Test fun priorityActionStopsPlayingProactiveSound() = runTest { playingInterruption { it.play(PetAnimation.THINKING) } }

    private fun setInput(root: ChatCaptureComposition, editable: Boolean?) {
        val service = settingsContext(root) as ChatCaptureAmbientSceneTest.SceneService
        shadowOf(service.applicationWindow).setFocused(editable != null)
        Shadow.extract<ChatCaptureAmbientSceneTest.FocusMetadataShadow>(service.sceneRoot).inputFocus =
            editable?.let { AccessibilityNodeInfo.obtain().apply { isEditable = it; isFocused = true } }
        root.recheckCurrent()
    }
    private suspend fun TestScope.inputStopsProactive(editable: Boolean?) {
        fixture { settings, root, _, _, audio ->
            settings.replace(settings.currentDraft().copy(petSound = PetSoundSettings(proactive = true)))
            root.recheckCurrent(); runCurrent(); advance(1_800_000)
            assertTrue(audio.audible)
            setInput(root, editable)
            assertFalse("BLOCKED/UNKNOWN input must stop the playing proactive sound synchronously", audio.audible)
            advance(1_800_000)
            assertEquals(1, audio.plays.size)
            setInput(root, false)
            assertFalse("restoring input must never resume the old stream", audio.audible)
            advance(1_799_999); assertEquals(1, audio.plays.size)
            advance(1); assertEquals(2, audio.plays.size)
        }
    }
    @Test fun blockedInputStopsPlayingProactiveSoundAndRecoveryWaitsAgain() = runTest { inputStopsProactive(true) }
    @Test fun unknownInputStopsPlayingProactiveSoundAndRecoveryWaitsAgain() = runTest { inputStopsProactive(null) }

    @Test fun touchAndPreviewStayAllowedDuringProactiveExclusionsButLeaseStillStops() = runTest {
        fixture { settings, root, pet, host, audio ->
            settings.replace(settings.currentDraft().copy(petSound = PetSoundSettings(interaction = true, proactive = true)))
            root.recheckCurrent(); runCurrent()
            // Fixed position is already enabled by the real composition fixture.
            tap(pet); assertTrue(audio.audible)
            setInput(root, true); assertTrue("input must not stop a user-triggered clip", audio.audible)
            setInput(root, null); assertTrue(audio.audible)
            host.panel.open(); host.play(PetAnimation.THINKING); host.onDrag(100, 200)
            assertTrue("movement exclusions must not stop a user-triggered clip", audio.audible)
            advance(5_000)
            tap(pet)
            assertEquals(2, audio.plays.size)
            val preview = audio.session.acquire(PetSoundEnvironment(true,true,true,true,false,true,true,true,true,false,false))
            advance(5_000)
            assertEquals(PetSoundResult.STARTED, audio.session.preview(preview, "excluded-preview", PetSoundId.AFFECTION, 20))
            setInput(root, true); host.onInteractionStart()
            assertTrue("service exclusions must not steal the preview owner", audio.audible)
            assertTrue(audio.session.updateEnvironment(preview,
                PetSoundEnvironment(true,true,true,true,false,true,true,false,true,false,false)))
            assertFalse("global visibility remains mandatory for preview", audio.audible)
            audio.session.release(preview)
        }
    }
    private fun settingsContext(root: ChatCaptureComposition) = ChatCaptureComposition::class.java
        .getDeclaredField("service").apply { isAccessible = true }.get(root) as android.content.Context
}

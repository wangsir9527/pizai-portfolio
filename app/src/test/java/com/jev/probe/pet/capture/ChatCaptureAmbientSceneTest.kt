package com.jev.probe.capture

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.AppOpsManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.os.Looper
import android.os.PowerManager
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inspector.WindowInspector
import com.jev.probe.pet.core.PresenceMode
import com.jev.probe.pet.integration.chat.MemorySummaryLoader
import com.jev.probe.pet.integration.model.ModelEndpoint
import com.jev.probe.pet.integration.model.ModelEndpointProvider
import com.jev.probe.pet.memory.KnowledgeRepository
import com.jev.probe.pet.memory.support.InMemoryPetMemoryRepository
import com.jev.probe.pet.overlay.PetSpriteView
import com.jev.probe.pet.overlay.PetOverlayHost
import com.jev.probe.pet.overlay.AndroidPetWindowSurface
import com.jev.probe.pet.core.PetAnimation
import android.view.MotionEvent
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
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowAccessibilityNodeInfo
import org.robolectric.shadows.ShadowSettings

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ChatCaptureAmbientSceneTest.FocusMetadataShadow::class])
@LooperMode(LooperMode.Mode.PAUSED)
@Suppress("DEPRECATION")
class ChatCaptureAmbientSceneTest {
    @After fun restoreMain() { Dispatchers.resetMain() }
    @Implements(AccessibilityNodeInfo::class)
    class FocusMetadataShadow : ShadowAccessibilityNodeInfo() {
        var inputFocus: AccessibilityNodeInfo? = null
        @Implementation fun findFocus(type: Int): AccessibilityNodeInfo? {
            check(type == AccessibilityNodeInfo.FOCUS_INPUT)
            return inputFocus
        }
    }
    class SceneService : AccessibilityService() {
        val sceneRoot = AccessibilityNodeInfo.obtain().apply {
            packageName = "com.miui.home"
            AccessibilityNodeInfo::class.java.getDeclaredMethod("setSealed", Boolean::class.javaPrimitiveType)
                .invoke(this, true)
        }
        val applicationWindow = AccessibilityWindowInfo.obtain().also {
            shadowOf(it).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
            shadowOf(it).setActive(true)
            shadowOf(it).setFocused(true)
        }
        override fun getRootInActiveWindow() = sceneRoot
        override fun getWindows() = listOf(applicationWindow)
        override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
        override fun onInterrupt() = Unit
    }
    private suspend fun TestScope.withComposition(
        confirmedInputFocus: Boolean = true,
        test: suspend (SceneService, AppSettings, ChatCaptureComposition, PetSpriteView) -> Unit
    ) {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val controller = Robolectric.buildService(SceneService::class.java).create()
        val service = controller.get()
        // Non-home walking fixtures still model an explicit non-editable focus. On a confirmed
        // HOME window, Android normally reports no input-focused node at all.
        org.robolectric.shadow.api.Shadow.extract<FocusMetadataShadow>(service.sceneRoot).inputFocus =
            if (confirmedInputFocus) AccessibilityNodeInfo.obtain().apply {
                isEditable = false; isFocused = true
            } else null
        shadowOf(service.packageManager).addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), ResolveInfo().apply {
                activityInfo = ActivityInfo().apply { packageName = "com.miui.home"; name = "Home" }
            })
        shadowOf(service.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        shadowOf(service.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        ShadowSettings.setCanDrawOverlays(true)
        val settings = AppSettings(service)
        settings.replace(AppSettingsDraft.Default.copy(petPresenceMode = PresenceMode.ACTIVE))
        settings.savePetAnchor(280, 400)
        val knowledge = Proxy.newProxyInstance(KnowledgeRepository::class.java.classLoader,
            arrayOf(KnowledgeRepository::class.java)) { _, method, _ ->
            error("HOME must not access chat knowledge: ${method.name}")
        } as KnowledgeRepository
        val composition = ChatCaptureComposition(service, settings,
            ModelEndpointProvider { ModelEndpoint("", "", "", emptyMap()) }, knowledge,
            InMemoryPetMemoryRepository(), MemorySummaryLoader { _, _ -> emptyList() })
        try {
            composition.start(); composition.recheckCurrent(); runCurrent()
            val pets = WindowInspector.getGlobalWindowViews().filterIsInstance<PetSpriteView>()
            assertEquals("Resolved HOME must show one companion", 1, pets.size)
            val pet = pets.single()
            test(service, settings, composition, pet)
        } finally {
            composition.stopAndJoin()
            controller.destroy()
        }
    }
    private fun host(composition: ChatCaptureComposition) =
        ChatCaptureComposition::class.java.getDeclaredField("petOverlayHost").also {
            it.isAccessible = true
        }.get(composition) as PetOverlayHost
    private fun surface(composition: ChatCaptureComposition) =
        ChatCaptureComposition::class.java.getDeclaredField("petSurface").also {
            it.isAccessible = true
        }.get(composition) as AndroidPetWindowSurface
    private fun advance(seconds: Long) = shadowOf(Looper.getMainLooper())
        .idleFor(Duration.ofSeconds(seconds))
    @Test fun nullInputFocusOnTheRealHomeCompositionStillStartsAutonomousWalking() = runTest {
        withComposition(confirmedInputFocus = false) { _, _, _, pet ->
            val initialX = (pet.layoutParams as WindowManager.LayoutParams).x
            advance(52)
            assertNotEquals("A HOME screen without an input-focused node must still walk", initialX,
                (pet.layoutParams as WindowManager.LayoutParams).x)
        }
    }
    @Test fun resolvedHomeStartsWalkingAndRepeatedEventsDoNotPostponeIt() = runTest {
        withComposition { service, settings, composition, pet ->
            val initialX = (pet.layoutParams as WindowManager.LayoutParams).x
            val event = AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            repeat(4) {
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(10))
                composition.onAccessibilityEvent(event); runCurrent()
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(12))
            assertNotEquals("A real HOME walk must change the actual window position", initialX,
                (pet.layoutParams as WindowManager.LayoutParams).x)
            settings.replace(AppSettingsDraft.Default.copy(petPresenceMode = PresenceMode.ACTIVE,
                petFixedPosition = true)); runCurrent()
            val fixedX = (pet.layoutParams as WindowManager.LayoutParams).x
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(100))
            assertEquals(fixedX, (pet.layoutParams as WindowManager.LayoutParams).x)
            val oldAvailability = requireNotNull(host(composition).onActivityAvailabilityChanged)
            val oldBounds = requireNotNull(surface(composition).onAvailableBoundsChanged)
            composition.stopAndJoin(); runCurrent()
            assertNull(host(composition).onActivityAvailabilityChanged)
            oldAvailability(); oldBounds()
            service.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
            composition.onAccessibilityEvent(event); composition.onBoundsChanged(); composition.recheckCurrent()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(100)); runCurrent()
            assertTrue(WindowInspector.getGlobalWindowViews().isEmpty())
            event.recycle()
        }
    }
    @Test fun imeAndScreenshotLeaseCancelTheRealWaitingWalk() = runTest {
        withComposition { service, _, composition, pet ->
            val initial = (pet.layoutParams as WindowManager.LayoutParams).x
            shadowOf(service.applicationWindow).setType(AccessibilityWindowInfo.TYPE_INPUT_METHOD)
            composition.onAccessibilityEvent(AccessibilityEvent.obtain(AccessibilityEvent.TYPE_WINDOWS_CHANGED))
            advance(100)
            assertEquals(initial, (pet.layoutParams as WindowManager.LayoutParams).x)
            shadowOf(service.applicationWindow).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
            composition.recheckCurrent()
            val lease = host(composition).acquire()
            advance(100)
            assertEquals(initial, (pet.layoutParams as WindowManager.LayoutParams).x)
            lease.close()
            advance(52)
            assertNotEquals(initial, (pet.layoutParams as WindowManager.LayoutParams).x)
        }
    }
    @Test fun screenOffAndOwnPermissionRevocationHideAndCancelUntilARealReturn() = runTest {
        withComposition { service, _, composition, pet ->
            val initial = (pet.layoutParams as WindowManager.LayoutParams).x
            shadowOf(service.getSystemService(PowerManager::class.java)).setIsInteractive(false)
            service.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle(); runCurrent()
            assertFalse(host(composition).canRunAmbient)
            advance(100)
            assertEquals(initial, (pet.layoutParams as WindowManager.LayoutParams).x)
            shadowOf(service.getSystemService(PowerManager::class.java)).setIsInteractive(true)
            service.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
            shadowOf(Looper.getMainLooper()).idle(); runCurrent()
            assertTrue(host(composition).canRunAmbient)
            ShadowSettings.setCanDrawOverlays(false)
            shadowOf(service.getSystemService(AppOpsManager::class.java)).setMode(
                AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, service.applicationInfo.uid,
                service.packageName, AppOpsManager.MODE_IGNORED)
            shadowOf(Looper.getMainLooper()).idle(); runCurrent()
            assertFalse(host(composition).canRunAmbient)
            advance(100)
            assertEquals(initial, (pet.layoutParams as WindowManager.LayoutParams).x)
        }
    }
    @Test fun fixedPositionKeepsManualDraggingAndAnalysisPriorityAvailable() = runTest {
        withComposition { _, settings, composition, pet ->
            settings.replace(AppSettingsDraft.Default.copy(petPresenceMode = PresenceMode.ACTIVE,
                petFixedPosition = true)); runCurrent()
            val before = (pet.layoutParams as WindowManager.LayoutParams).x
            fun touch(action: Int, x: Float) {
                val event = MotionEvent.obtain(0, android.os.SystemClock.uptimeMillis(), action, x, 20f, 0)
                try { pet.dispatchTouchEvent(event) } finally { event.recycle() }
            }
            touch(MotionEvent.ACTION_DOWN, 20f); touch(MotionEvent.ACTION_MOVE, -200f)
            touch(MotionEvent.ACTION_UP, -200f)
            advance(1)
            assertNotEquals(before, (pet.layoutParams as WindowManager.LayoutParams).x)
            host(composition).play(PetAnimation.THINKING)
            assertFalse(host(composition).canRunAmbient)
            host(composition).play(PetAnimation.IDLE)
            assertTrue(host(composition).canPresent)
            advance(100)
            assertTrue(host(composition).isAttached)
        }
    }
}

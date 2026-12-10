package com.jev.probe.pet.scene

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.os.PowerManager
import android.app.KeyguardManager
import android.app.AppOpsManager
import android.content.BroadcastReceiver
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.jev.probe.pet.core.PresenceMode
import com.jev.probe.pet.overlay.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowAccessibilityNodeInfo
import org.robolectric.shadows.ShadowAppOpsManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [AndroidPetSceneObserverTest.FocusMetadataShadow::class,
    AndroidPetSceneObserverTest.PermissionWatchShadow::class])
@Suppress("DEPRECATION")
class AndroidPetSceneObserverTest {
    @Implements(AppOpsManager::class)
    class PermissionWatchShadow : ShadowAppOpsManager() {
        companion object { var rejectWatch = false; var failStop = false }
        @Implementation public override fun startWatchingMode(op: Int, packageName: String?,
            listener: AppOpsManager.OnOpChangedListener?) {
            super.startWatchingMode(op, packageName, listener)
            if (rejectWatch) error("permission observation unavailable after partial registration")
        }
        @Implementation public override fun stopWatchingMode(listener: AppOpsManager.OnOpChangedListener?) {
            super.stopWatchingMode(listener)
            if (failStop) error("permission observer release failed")
        }
    }
    @Implements(AccessibilityNodeInfo::class)
    class FocusMetadataShadow : ShadowAccessibilityNodeInfo() {
        var inputFocus: AccessibilityNodeInfo? = null
        var failFocus = false
        @Implementation fun findFocus(type: Int): AccessibilityNodeInfo? {
            if (failFocus) error("focus unavailable")
            check(type == AccessibilityNodeInfo.FOCUS_INPUT)
            return inputFocus
        }
    }
    class SceneService : AccessibilityService() {
        var sceneRoot: AccessibilityNodeInfo? = AccessibilityNodeInfo.obtain().also {
            AccessibilityNodeInfo::class.java.getDeclaredMethod("setSealed", Boolean::class.javaPrimitiveType)
                .invoke(it, true)
        }
        var sceneWindows: List<AccessibilityWindowInfo> = listOf(AccessibilityWindowInfo.obtain().also {
            shadowOf(it).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
            shadowOf(it).setActive(true)
            shadowOf(it).setFocused(true)
        })
        var failQuery = false
        var failHomeLookup = false
        override fun getPackageManager(): PackageManager {
            if (failHomeLookup) error("HOME lookup unavailable")
            return super.getPackageManager()
        }
        override fun getRootInActiveWindow(): AccessibilityNodeInfo? {
            if (failQuery) error("window unavailable")
            return sceneRoot
        }
        override fun getWindows(): List<AccessibilityWindowInfo> {
            if (failQuery) error("windows unavailable")
            return sceneWindows
        }
        override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
        override fun onInterrupt() = Unit
    }
    private fun fixture(rejectPermissionWatch: Boolean = false,
        test: (SceneService, AndroidPetSceneObserver, () -> Int) -> Unit) {
        val service = Robolectric.buildService(SceneService::class.java).create().get()
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        shadowOf(service.packageManager).addResolveInfoForIntent(home, ResolveInfo().apply {
            activityInfo = ActivityInfo().apply { packageName = "com.miui.home"; name = "Home" }
        })
        shadowOf(service.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        shadowOf(service.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        var callbacks = 0
        PermissionWatchShadow.rejectWatch = rejectPermissionWatch
        val attempt = runCatching { AndroidPetSceneObserver(service, setOf("com.tencent.mm"),
            { PresenceMode.ACTIVE }, { false }, { true }, { true }, { callbacks++ }) }
        PermissionWatchShadow.rejectWatch = false
        assertTrue("Unavailable permission observation must safely park instead of crashing", attempt.isSuccess)
        val observer = attempt.getOrThrow()
        try { test(service, observer) { callbacks } } finally { observer.close() }
    }
    @Test fun resolvedHomeIsSafeAndUnknownForegroundCannotWalk() = fixture { _, observer, _ ->
        val home = observer.current("com.miui.home")
        assertEquals(PetScene.HOME, home.scene)
        assertEquals(PetInputState.CLEAR, home.input)
        assertTrue(home.permitted)
        assertTrue(home.unlocked)
        assertFalse(home.interactive)
        assertEquals(PetScene.UNKNOWN, observer.current(null).scene)
        assertEquals(PetScene.OTHER, observer.current("unknown.app").scene)
        assertEquals(PetScene.SENSITIVE, observer.current("com.android.systemui").scene)
        assertEquals(PetScene.SENSITIVE, observer.current(observerPackage()).scene)
    }
    private fun observerPackage() = "com.jev.probe"
    @Test fun unavailablePermissionObservationNeverGrantsAmbientActivity() = fixture(true) { _, observer, _ ->
        assertFalse(observer.current("com.miui.home").permitted)
    }
    @Test fun partialPermissionRegistrationStillReleasesItsPlatformOwnerOnClose() = fixture(true) { service, observer, callbacks ->
        val owner = AndroidPetSceneObserver::class.java.getDeclaredField("permissionListener").also {
            it.isAccessible = true
        }.get(observer) as AppOpsManager.OnOpChangedListener
        val registered = ShadowAppOpsManager::class.java.getDeclaredField("appOpListeners").also {
            it.isAccessible = true
        }.get(null) as Map<*, *>
        assertTrue(registered.containsKey(owner))
        observer.close()
        assertFalse("Closing must release even a partially registered platform owner", registered.containsKey(owner))
        owner.onOpChanged(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, service.packageName)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(0, callbacks())
    }
    @Test fun recoverablePermissionReleaseExceptionDoesNotAbortCloseOrAllowLateCallbacks() = fixture { service, observer, callbacks ->
        PermissionWatchShadow.failStop = true
        val result = try { runCatching { observer.close() } }
            finally { PermissionWatchShadow.failStop = false }
        assertTrue("Recoverable AppOps release failure must not abort composition shutdown", result.isSuccess)
        service.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(0, callbacks())
        assertFalse(observer.current("com.miui.home").permitted)
    }
    @Test fun homeReplacementAndLookupFailureInvalidateTheSharedHomeSet() = fixture { service, observer, _ ->
        val shared = observer.homePackages
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        shadowOf(service.packageManager).setResolveInfosForIntent(home, listOf(ResolveInfo().apply {
            activityInfo = ActivityInfo().apply { packageName = "new.home"; name = "Home" }
        }))
        assertEquals(PetScene.HOME, observer.current("new.home").scene)
        assertEquals(setOf("new.home"), shared)
        assertEquals(PetScene.SENSITIVE, observer.current("com.miui.home").scene)
        service.failHomeLookup = true
        assertEquals(PetScene.OTHER, observer.current("new.home").scene)
        assertTrue(shared.isEmpty())
    }
    @Test fun overlayPermissionChangesNotifyWithoutWaitingForAnAccessibilityEvent() = fixture { service, observer, callbacks ->
        val ops = service.getSystemService(AppOpsManager::class.java)
        shadowOf(ops).setMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
            service.applicationInfo.uid, service.packageName, AppOpsManager.MODE_IGNORED)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, callbacks())
        observer.close()
        shadowOf(ops).setMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
            service.applicationInfo.uid, service.packageName, AppOpsManager.MODE_ALLOWED)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, callbacks())
    }
    @Test fun globalRestrictionNotificationRechecksOwnPermissionButUnrelatedOpsDoNot() = fixture { _, observer, callbacks ->
        val owner = AndroidPetSceneObserver::class.java.getDeclaredField("permissionListener").also {
            it.isAccessible = true
        }.get(observer) as AppOpsManager.OnOpChangedListener
        owner.onOpChanged(AppOpsManager.OPSTR_CAMERA, "")
        owner.onOpChanged(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, "other.app")
        assertEquals(0, callbacks())
        owner.onOpChanged(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, "")
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, callbacks())
    }
    @Test fun closeFencesForcedOldReceiverAndPreferenceCallbacks() = fixture { service, observer, callbacks ->
        fun field(name: String) = AndroidPetSceneObserver::class.java.getDeclaredField(name).also {
            it.isAccessible = true
        }.get(observer)
        val receiver = field("receiver") as BroadcastReceiver
        val prefsListener = field("preferenceListener") as SharedPreferences.OnSharedPreferenceChangeListener
        observer.close()
        receiver.onReceive(service, Intent(Intent.ACTION_SCREEN_ON))
        prefsListener.onSharedPreferenceChanged(null, "pet_fixed_position")
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(0, callbacks())
        assertFalse(observer.current("com.miui.home").permitted)
    }
    @Test fun homeViewRejectsBackgroundReadsAndExternalMutation() = fixture { _, observer, _ ->
        val result = java.util.concurrent.atomic.AtomicReference<Throwable>()
        Thread { try { observer.current("com.miui.home") } catch (error: Throwable) { result.set(error) } }
            .also { it.start(); it.join() }
        assertTrue(result.get() is IllegalStateException)
        assertTrue(runCatching { (observer.homePackages as MutableSet<String>).clear() }
            .exceptionOrNull() is UnsupportedOperationException)
    }
    @Test fun imeAndFailedInputQueriesNeverBecomeClear() = fixture { service, observer, _ ->
        shadowOf(service.sceneWindows.single()).setType(AccessibilityWindowInfo.TYPE_INPUT_METHOD)
        assertEquals(PetInputState.BLOCKED, observer.current("com.miui.home").input)
        service.failQuery = true
        assertEquals(PetInputState.UNKNOWN, observer.current("com.miui.home").input)
        service.failQuery = false; service.sceneRoot = null
        shadowOf(service.sceneWindows.single()).setType(AccessibilityWindowInfo.TYPE_APPLICATION)
        assertEquals(PetInputState.UNKNOWN, observer.current("com.miui.home").input)
    }
    @Test fun editableInputFocusBlocksAndUnfocusedOrFailedFocusQueriesAreUnknown() = fixture { service, observer, _ ->
        val focus = AccessibilityNodeInfo.obtain().apply { isEditable = true; isFocused = true }
        val rootShadow = org.robolectric.shadow.api.Shadow.extract<FocusMetadataShadow>(service.sceneRoot)
        rootShadow.inputFocus = focus
        assertEquals(PetInputState.BLOCKED, observer.current("com.miui.home").input)
        rootShadow.inputFocus = null; rootShadow.failFocus = true
        assertEquals(PetInputState.UNKNOWN, observer.current("com.miui.home").input)
        rootShadow.failFocus = false
        shadowOf(service.sceneWindows.single()).setFocused(false)
        assertEquals(PetInputState.UNKNOWN, observer.current("com.miui.home").input)
    }
    @Test fun nullInputFocusIsClearOnAnActiveFocusedHomeWithoutIme() = fixture { _, observer, _ ->
        assertEquals(PetInputState.CLEAR, observer.current("com.miui.home").input)
    }
    @Test fun confirmedNonEditableInputFocusIsClear() = fixture { service, observer, _ ->
        val rootShadow = org.robolectric.shadow.api.Shadow.extract<FocusMetadataShadow>(service.sceneRoot)
        rootShadow.inputFocus = AccessibilityNodeInfo.obtain().apply {
            isEditable = false; isFocused = true
        }
        assertEquals(PetInputState.CLEAR, observer.current("com.miui.home").input)
    }
    @Test fun unconfirmedNonEditableInputFocusRemainsUnknown() = fixture { service, observer, _ ->
        val rootShadow = org.robolectric.shadow.api.Shadow.extract<FocusMetadataShadow>(service.sceneRoot)
        rootShadow.inputFocus = AccessibilityNodeInfo.obtain().apply {
            isEditable = false; isFocused = false
        }
        assertEquals(PetInputState.UNKNOWN, observer.current("com.miui.home").input)
    }
    @Test fun screenAndLockBroadcastsNotifyAndCloseRejectsLateSignals() = fixture { service, observer, callbacks ->
        shadowOf(service.getSystemService(PowerManager::class.java)).setIsInteractive(false)
        service.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, callbacks())
        assertFalse(observer.current("com.miui.home").permitted)
        shadowOf(service.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        shadowOf(service.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        assertFalse(observer.current("com.miui.home").unlocked)
        observer.close()
        service.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, callbacks())
        assertFalse(observer.current("com.miui.home").permitted)
    }
}

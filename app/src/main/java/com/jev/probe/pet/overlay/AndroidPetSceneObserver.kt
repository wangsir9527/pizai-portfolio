package com.jev.probe.pet.overlay

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.AppOpsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.jev.probe.pet.core.PresenceMode
import com.jev.probe.settings.AppSettings
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean

class AndroidPetSceneObserver(private val service: AccessibilityService,
    private val adaptedPackages: Set<String>, private val mode: () -> PresenceMode,
    private val fixed: () -> Boolean, private val enabled: () -> Boolean,
    private val permitted: () -> Boolean, private val onChanged: () -> Unit) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val handler = Handler(Looper.getMainLooper())
    private val resolvedHomes = mutableSetOf<String>()
    /** Stable read-only view consumed by the capture policy, only on the main thread. */
    val homePackages: Set<String> = Collections.unmodifiableSet(resolvedHomes)
    private val prefs = service.getSharedPreferences(AppSettings.PREFS_NAME, Context.MODE_PRIVATE)
    private val appOps = service.getSystemService(AppOpsManager::class.java)
    private val watchingPermission: Boolean
    private val notifyChange = Runnable { if (!closed.get()) onChanged() }
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        signal()
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { signal() }
    }
    private val permissionListener = AppOpsManager.OnOpChangedListener { op, packageName ->
        // A global restriction has no package name but can revoke this registered package's op.
        if (op == AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW &&
            (packageName.isNullOrEmpty() || packageName == service.packageName)) signal()
    }

    init {
        requireMainThread()
        refreshHomes()
        val screenFilter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        val packageFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED); addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED); addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= 33) {
            service.registerReceiver(receiver, screenFilter, Context.RECEIVER_NOT_EXPORTED)
            service.registerReceiver(receiver, packageFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            service.registerReceiver(receiver, screenFilter)
            service.registerReceiver(receiver, packageFilter)
        }
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        watchingPermission = try {
            appOps?.let {
                it.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                    service.packageName, permissionListener)
                true
            } ?: false
        } catch (_: Exception) {
            Log.w("PET_OVERLAY", "stage=scene result=blocked reason=permission_observer_unavailable")
            false
        }
    }

    private fun signal() {
        if (closed.get()) return
        if (Looper.myLooper() == Looper.getMainLooper()) notifyChange.run()
        else handler.post(notifyChange)
    }

    private fun requireMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Pet scene must be observed on the main thread" }
    }

    private fun refreshHomes() {
        // Finish the query before publishing; lookup failure must never retain a stale HOME grant.
        val next = try {
            @Suppress("DEPRECATION")
            service.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
                .mapNotNull { it.activityInfo?.packageName?.takeIf(String::isNotBlank) }.toSet()
        } catch (_: Exception) { emptySet() }
        resolvedHomes.clear()
        resolvedHomes.addAll(next)
    }

    fun current(foregroundPackage: String?): PetActivityContext {
        requireMainThread()
        if (closed.get()) return PetActivityContext(PetScene.UNKNOWN, PetInputState.UNKNOWN,
            mode(), fixed(), false, false, false)
        refreshHomes()
        val scene = when {
            foregroundPackage.isNullOrBlank() -> PetScene.UNKNOWN
            foregroundPackage == service.packageName || foregroundPackage == "com.android.systemui" -> PetScene.SENSITIVE
            foregroundPackage in resolvedHomes -> PetScene.HOME
            foregroundPackage == "com.miui.home" || foregroundPackage.contains("launcher", true) -> PetScene.SENSITIVE
            foregroundPackage in adaptedPackages -> PetScene.CHAT
            else -> PetScene.OTHER
        }
        val screenOn = try { service.getSystemService(PowerManager::class.java)?.isInteractive == true }
            catch (_: Exception) { false }
        val unlocked = try { service.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false }
            catch (_: Exception) { false }
        return PetActivityContext(scene, inputState(scene), mode(), fixed(), false, unlocked,
            watchingPermission && enabled() && permitted() && screenOn)
    }

    private fun inputState(scene: PetScene): PetInputState {
        var root: AccessibilityNodeInfo? = null
        var focus: AccessibilityNodeInfo? = null
        var windows: List<AccessibilityWindowInfo> = emptyList()
        return try {
            windows = service.windows ?: return PetInputState.UNKNOWN
            if (windows.any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }) return PetInputState.BLOCKED
            if (windows.none { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.isActive && it.isFocused })
                return PetInputState.UNKNOWN
            root = service.rootInActiveWindow ?: return PetInputState.UNKNOWN
            // Android can return null after a remote failure or timeout; it does not confirm safe input.
            focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                ?: return if (scene == PetScene.HOME) PetInputState.CLEAR else PetInputState.UNKNOWN
            if (!focus.isFocused) return PetInputState.UNKNOWN
            if (focus.isEditable) PetInputState.BLOCKED else PetInputState.CLEAR
        } catch (_: Exception) {
            PetInputState.UNKNOWN
        } finally {
            @Suppress("DEPRECATION")
            if (Build.VERSION.SDK_INT < 33) {
                if (focus !== root) focus?.recycle()
                root?.recycle()
                windows.forEach { it.recycle() }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        handler.removeCallbacks(notifyChange)
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        try {
            // Android can keep its local listener even when remote registration failed part-way.
            appOps?.stopWatchingMode(permissionListener)
        } catch (_: Exception) {
            Log.w("PET_OVERLAY", "stage=scene result=failed reason=permission_observer_release_failed")
        } finally {
            service.unregisterReceiver(receiver)
        }
    }
}

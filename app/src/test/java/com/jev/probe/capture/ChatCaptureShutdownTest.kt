package com.jev.probe.capture

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.inspector.WindowInspector
import com.jev.probe.pet.integration.chat.MemorySummaryLoader
import com.jev.probe.pet.integration.model.ModelEndpoint
import com.jev.probe.pet.integration.model.ModelEndpointProvider
import com.jev.probe.pet.memory.KnowledgeRepository
import com.jev.probe.pet.memory.support.InMemoryPetMemoryRepository
import com.jev.probe.settings.AppSettings
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowSettings

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ChatCaptureShutdownTest {
    @After fun restoreMainDispatcher() { Dispatchers.resetMain() }

    @Test fun failed_window_removal_blocks_service_reconnect_instead_of_adding_another_pet() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        ShadowSettings.setCanDrawOverlays(true)
        val controller = Robolectric.buildService(ShutdownTestAccessibilityService::class.java).create()
        val service = controller.get()
        var starts = 0
        val fence = CaptureRuntimeFence<ChatCaptureComposition>(
            ChatCaptureComposition::stopAndJoin, CoroutineScope(
                backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext[Job])))
        suspend fun createComposition(): ChatCaptureComposition {
            starts++
            return ChatCaptureComposition(service, AppSettings(service),
                ModelEndpointProvider { ModelEndpoint("", "", "", emptyMap()) },
                unusedKnowledge(), InMemoryPetMemoryRepository(),
                MemorySummaryLoader { _, _ -> emptyList() }).also { it.start(); it.recheckCurrent() }
        }
        try {
            val registration = fence.registerService(Any(), { true }, startFresh = ::createComposition)
            fence.completeStartupAndStart(registration)
            runCurrent()
            assertEquals("The real composition must have displayed one pet", 1,
                WindowInspector.getGlobalWindowViews().size)
            service.failNextRemove = true

            val reconnect = runCatching {
                val replacement = fence.registerService(Any(), { true }, startFresh = ::createComposition)
                fence.completeStartupAndStart(replacement)
            }

            assertTrue("Shutdown must not claim success when the old window is still registered",
                reconnect.isFailure)
            assertEquals("A failed cleanup must not start a second composition", 1, starts)
            assertEquals(1, WindowInspector.getGlobalWindowViews().size)
        } finally {
            try {
                runCatching { fence.stopForUserDisable() }
                // Fault injection is one-shot; clear the real test window even when an assertion fails.
                val manager = service.getSystemService(WindowManager::class.java)
                WindowInspector.getGlobalWindowViews().toList().forEach(manager::removeViewImmediate)
            } finally { controller.destroy() }
        }
    }

    /** Startup/shutdown must not read or write conversation data. */
    private fun unusedKnowledge(): KnowledgeRepository = Proxy.newProxyInstance(
        KnowledgeRepository::class.java.classLoader, arrayOf(KnowledgeRepository::class.java)
    ) { _, method, _ -> error("Unexpected knowledge access: ${method.name}") } as KnowledgeRepository
}

class ShutdownTestAccessibilityService : AccessibilityService() {
    @Suppress("DEPRECATION")
    private val testRoot = AccessibilityNodeInfo.obtain().apply { packageName = "com.example.calculator" }
    override fun getRootInActiveWindow() = testRoot
    var failNextRemove = false
    private val faultManager: WindowManager by lazy {
        val realManager = super.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        object : WindowManager by realManager {
            override fun getCurrentWindowMetrics() = realManager.currentWindowMetrics
            override fun getMaximumWindowMetrics() = realManager.maximumWindowMetrics
            override fun removeViewImmediate(view: View) {
                if (failNextRemove) { failNextRemove = false; error("remove rejected") }
                realManager.removeViewImmediate(view)
            }
        }
    }
    override fun getSystemService(name: String): Any? =
        if (name == Context.WINDOW_SERVICE) faultManager else super.getSystemService(name)
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
}

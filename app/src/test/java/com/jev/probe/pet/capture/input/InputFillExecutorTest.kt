package com.jev.probe.pet.capture.input

import com.jev.probe.capture.input.*
import com.jev.probe.capture.pipeline.AnalysisToken
import com.jev.probe.capture.pipeline.WindowIdentity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InputFillExecutorTest {
    private val token = AnalysisToken("conversation-1", 1, "request-1")
    private val window = WindowIdentity("com.tencent.mm", 7)
    private val request = FillRequest(token, window, 1, "候选回复")

    @Test fun set_text_mismatch_falls_back_to_focus_then_paste_without_send() = runTest {
        val port = FakePort(setResults = ArrayDeque(listOf(false, false)), readResults = ArrayDeque(listOf("候选回复")))
        val result = InputFillExecutor(port, { true }, StandardTestDispatcher(testScheduler), {}).fill(request)
        assertEquals(FillOutcome.Filled(FillMethod.PASTE), result)
        assertEquals(listOf("set:候选回复", "focus", "set:候选回复", "copy:候选回复", "clear", "paste", "read"), port.calls)
        assertFalse(port.calls.any { it.contains("send", ignoreCase = true) })
    }

    @Test fun stale_candidate_before_click_changes_nothing() = runTest {
        val port = FakePort()
        val result = InputFillExecutor(port, { false }, StandardTestDispatcher(testScheduler), {}).fill(request)
        assertEquals(FillOutcome.SkippedStale, result)
        assertEquals(emptyList<String>(), port.calls)
    }

    @Test fun root_window_change_rejects_candidate_even_when_token_is_current() = runTest {
        val port = FakePort()
        port.activeWindow = WindowIdentity("com.tencent.mobileqq", 8)
        val result = InputFillExecutor(port, { true }, StandardTestDispatcher(testScheduler), {}).fill(request)
        assertEquals(FillOutcome.SkippedStale, result)
        assertEquals(emptyList<String>(), port.calls)
    }

    @Test fun navigation_during_readback_delay_stops_before_writing_new_window() = runTest {
        val port = FakePort(setResults = ArrayDeque(listOf(true)))
        var current = true
        val result = InputFillExecutor(port, { current }, StandardTestDispatcher(testScheduler), { current = false }).fill(request)
        assertEquals(FillOutcome.SkippedStale, result)
        assertEquals(listOf("set:候选回复"), port.calls)
    }

    @Test fun set_text_success_is_verified_by_readback() = runTest {
        val port = FakePort(setResults = ArrayDeque(listOf(true)), readResults = ArrayDeque(listOf("候选回复")))
        val result = InputFillExecutor(port, { true }, StandardTestDispatcher(testScheduler), {}).fill(request)
        assertEquals(FillOutcome.Filled(FillMethod.SET_TEXT), result)
        assertEquals(listOf("set:候选回复", "read"), port.calls)
    }

    @Test fun every_port_operation_runs_on_injected_main_dispatcher() = runBlocking {
        val main = Executors.newSingleThreadExecutor { Thread(it, "test-main") }.asCoroutineDispatcher()
        try {
            val threads = mutableListOf<String>()
            val port = object : ChatInputPort {
                override fun currentWindow(): WindowIdentity { threads += Thread.currentThread().name; return window }
                override fun setText(text: String): Boolean { threads += Thread.currentThread().name; return true }
                override fun focusInput(): Boolean = error("unexpected fallback")
                override fun clearInput(): Boolean = error("unexpected fallback")
                override fun paste(): Boolean = error("unexpected fallback")
                override fun readText(): String { threads += Thread.currentThread().name; return request.text }
                override fun copyToClipboard(text: String) = error("unexpected fallback")
            }
            assertEquals(FillOutcome.Filled(FillMethod.SET_TEXT), InputFillExecutor(port, { true }, main, {}).fill(request))
            assertEquals(4, threads.size)
            assertEquals(true, threads.all { it.startsWith("test-main") })
        } finally { main.close() }
    }

    private inner class FakePort(
        val setResults: ArrayDeque<Boolean> = ArrayDeque(),
        val readResults: ArrayDeque<String?> = ArrayDeque()
    ) : ChatInputPort {
        val calls = mutableListOf<String>()
        var activeWindow = window
        override fun currentWindow() = activeWindow
        override fun setText(text: String): Boolean { calls += "set:$text"; return setResults.removeFirstOrNull() ?: false }
        override fun focusInput(): Boolean { calls += "focus"; return true }
        override fun clearInput(): Boolean { calls += "clear"; return true }
        override fun paste(): Boolean { calls += "paste"; return true }
        override fun readText(): String? { calls += "read"; return readResults.removeFirstOrNull() }
        override fun copyToClipboard(text: String) { calls += "copy:$text" }
    }
}

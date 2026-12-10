package com.jev.probe.capture.input

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

class InputFillExecutor(
    private val port: ChatInputPort,
    private val isCurrent: (FillRequest) -> Boolean,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val delayMs: suspend (Long) -> Unit = { delay(it) }
) {
    suspend fun fill(request: FillRequest): FillOutcome = withContext(mainDispatcher) {
        fun valid() = isCurrent(request) && port.currentWindow() == request.window
        if (!valid()) return@withContext FillOutcome.SkippedStale

        if (port.setText(request.text)) {
            delayMs(150)
            if (!valid()) return@withContext FillOutcome.SkippedStale
            if (port.readText()?.contains(request.text) == true) return@withContext FillOutcome.Filled(FillMethod.SET_TEXT)
        }

        if (!valid()) return@withContext FillOutcome.SkippedStale
        port.focusInput()
        delayMs(300)
        if (!valid()) return@withContext FillOutcome.SkippedStale
        if (port.setText(request.text)) {
            delayMs(150)
            if (!valid()) return@withContext FillOutcome.SkippedStale
            if (port.readText()?.contains(request.text) == true) return@withContext FillOutcome.Filled(FillMethod.SET_TEXT)
        }

        if (!valid()) return@withContext FillOutcome.SkippedStale
        port.copyToClipboard(request.text)
        if (!valid()) return@withContext FillOutcome.SkippedStale
        port.clearInput()
        if (!valid()) return@withContext FillOutcome.SkippedStale
        val pasted = port.paste()
        delayMs(150)
        if (!valid()) return@withContext FillOutcome.SkippedStale
        val readBack = port.readText()
        if (readBack?.contains(request.text) == true || (pasted && readBack == null)) {
            FillOutcome.Filled(FillMethod.PASTE)
        } else {
            FillOutcome.CopiedForManualPaste
        }
    }
}

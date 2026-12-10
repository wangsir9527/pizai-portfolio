package com.jev.probe.capture.input

import com.jev.probe.capture.pipeline.AnalysisToken
import com.jev.probe.capture.pipeline.WindowIdentity

data class FillRequest(val token: AnalysisToken, val window: WindowIdentity, val windowEpoch: Long, val text: String)

/** Editing-only operations. There is deliberately no send action. */
interface ChatInputPort {
    fun currentWindow(): WindowIdentity?
    fun setText(text: String): Boolean
    fun focusInput(): Boolean
    fun clearInput(): Boolean
    fun paste(): Boolean
    fun readText(): String?
    fun copyToClipboard(text: String)
}

enum class FillMethod { SET_TEXT, PASTE }
sealed interface FillOutcome {
    data class Filled(val method: FillMethod) : FillOutcome
    data object CopiedForManualPaste : FillOutcome
    data object SkippedStale : FillOutcome
}

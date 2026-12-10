package com.jev.probe.pet.overlay

import com.jev.probe.capture.ChatCaptureUi
import com.jev.probe.capture.pipeline.AnalysisRequest
import com.jev.probe.capture.pipeline.AnalysisStage
import com.jev.probe.capture.pipeline.AnalysisUpdate
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.pet.core.PresenceMode
import com.jev.probe.pet.core.RuntimeContextKey
import com.jev.probe.pet.integration.chat.SafeReplyCandidates
import kotlin.math.roundToInt

/** The single Plan 02 capture UI projection. It never manufactures an approved pet action. */
class PetCaptureUiAdapter(private val host: PetOverlayHost, private val panel: ReplyPanelController,
    private val presenceMode: () -> PresenceMode,
    private val fillCandidate: (AnalysisRequest, String) -> Unit,
    private val canAttach: () -> Boolean = { true },
    private val onWindowFailure: (String) -> Unit = {},
    private val runtimeCandidatesAvailable: () -> Boolean = { true }) : ChatCaptureUi {
    private var model = ReplyPanelUiModel()
    private var candidateRequest: AnalysisRequest? = null
    private var candidateTexts: List<String> = emptyList()
    private var hasJudgment = false

    override fun reset() {
        candidateRequest = null
        candidateTexts = emptyList()
        hasJudgment = false
        model = ReplyPanelUiModel()
        try { panel.reset() } catch (error: Exception) {
            onWindowFailure(error.javaClass.simpleName)
            safely { host.detach() }
        }
    }

    override fun idle(snapshot: ChatSnapshot?) {
        if (!canAttach()) return
        safely {
            if (!host.isAttached) host.attach(presenceMode()) else host.setMode(presenceMode())
        }
        model = model.copy(captureNote = snapshot?.note)
        safely { panel.render(model) }
    }

    override fun render(update: AnalysisUpdate) {
        when (update) {
            is AnalysisUpdate.Started -> {
                candidateRequest = null
                candidateTexts = emptyList()
                panel.discardRetainedCandidates()
                hasJudgment = false
                model = ReplyPanelUiModel(analysisStarted = true, loading = true,
                    captureNote = update.request.envelope.snapshot.note)
                safely { panel.render(model); if (host.isAttached) panel.open() }
            }
            is AnalysisUpdate.ContextReady -> {
                model = model.copy(contextNoteCount = update.noteCount,
                    contextHistoryCount = update.historyCount,
                    contextSummary = if (update.degraded) "知识库暂不可用" else null)
                safely { panel.render(model) }
            }
            is AnalysisUpdate.JudgmentReady -> {
                hasJudgment = true
                val judgment = update.analysis
                val danger = judgment.dangerLevel?.let { "${it.score.roundToInt()}/${it.maxLevel} · ${dangerWord(it.score.roundToInt())}" }
                val intent = judgment.trueIntent?.let {
                    "${intentLabel(it.choice)} · 把握 ${(it.confidence * 100).roundToInt()}%"
                }
                val details = buildList {
                    judgment.sheNeeds?.let { add("要${needLabel(it.choice)}") }
                    judgment.bestAction?.let { add(actionLabel(it.choice)) }
                    judgment.shouldReplyNow?.let { add(if (it >= 0.5) "可给实质" else "先别给实质") }
                    judgment.tensionResolved?.let { if (it >= 0.7) add("紧张已缓解") }
                }.joinToString(" · ")
                model = model.copy(loading = true, dangerText = danger, intentText = intent,
                    contextSummary = details.ifBlank { model.contextSummary }, errorMessage = null)
                safely { panel.render(model) }
            }
            is AnalysisUpdate.RepliesReady -> {
                val candidates = SafeReplyCandidates.normalize(update.replies)
                candidateRequest = update.request
                candidateTexts = candidates.map { it.text }
                val candidatePercents = candidates.map { it.percent }
                val source = sourceOf(update.request)
                val useRuntime = runtimeCandidatesAvailable()
                if (useRuntime) panel.retainCandidates(candidateTexts, candidatePercents, source)
                else panel.discardRetainedCandidates()
                model = model.copy(
                    loading = false,
                    candidates = if (useRuntime) emptyList() else candidateTexts,
                    candidatePercents = if (useRuntime) emptyList() else candidatePercents,
                    candidateSource = if (useRuntime) null else source,
                    errorMessage = null
                )
                safely {
                    panel.render(model)
                    if (!useRuntime && host.isAttached) panel.open()
                }
            }
            is AnalysisUpdate.Failed -> {
                candidateRequest = null
                candidateTexts = emptyList()
                panel.discardRetainedCandidates()
                if (update.failure.stage == AnalysisStage.JUDGMENT || hasJudgment) {
                    model = model.copy(loading = false, candidates = emptyList(),
                        candidatePercents = emptyList(), candidateSource = null,
                        errorMessage = update.failure.userMessage)
                    safely { panel.render(model); if (host.isAttached) panel.open() }
                }
            }
            is AnalysisUpdate.Finished -> Unit
        }
    }

    fun onFillCandidate(text: String, source: RuntimeContextKey) {
        val request = candidateRequest ?: return
        if (source != sourceOf(request) || text !in candidateTexts) return
        fillCandidate(request, text)
        safely { panel.close() } // expose the input field; the fill executor still rechecks currentness.
    }

    override fun hide() { clearModel(); safely { host.detach() } }
    override fun park() {
        reset()
        if (!canAttach()) {
            safely { host.detach() }
            return
        }
        safely {
            if (!host.isAttached) host.attach(presenceMode()) else host.setMode(presenceMode())
        }
    }
    override fun error(message: String) {
        // Clear stale reply affordances without losing judgment state needed by deferred failures.
        candidateRequest = null
        candidateTexts = emptyList()
        panel.discardRetainedCandidates()
        model = model.copy(loading = false, candidates = emptyList(), candidatePercents = emptyList(),
            candidateSource = null, errorMessage = message)
        if (host.isAttached) safely { panel.render(model); panel.open() }
    }
    override fun isShowing(): Boolean = host.isAttached

    private fun clearModel() {
        candidateRequest = null
        candidateTexts = emptyList()
        panel.discardRetainedCandidates()
        hasJudgment = false
        model = ReplyPanelUiModel()
    }

    private inline fun safely(block: () -> Unit) {
        try { block() } catch (error: Exception) { onWindowFailure(error.javaClass.simpleName) }
    }

    companion object {
        fun sourceOf(request: AnalysisRequest): RuntimeContextKey = RuntimeContextKey(
            request.envelope.packageName, request.envelope.windowId, request.envelope.windowEpoch,
            request.token.conversationId, request.token.generationId, request.token.requestId)

        private fun dangerWord(level: Int) = when {
            level >= 8 -> "很危险"
            level >= 6 -> "偏危险"
            level >= 3 -> "留神"
            else -> "安全"
        }
        private fun intentLabel(value: String) = mapOf(
            "confirm_you_care" to "确认你在不在乎", "vent_anger" to "在发泄情绪",
            "request_action" to "要你办事", "seek_explanation" to "要个解释",
            "casual_chat" to "随便聊聊", "close_topic" to "事情过去了")[value] ?: value
        private fun needLabel(value: String) = mapOf(
            "apology" to "道歉", "action" to "具体行动", "explanation" to "解释",
            "care" to "你的在乎", "nothing" to "（不用做什么）")[value] ?: value
        private fun actionLabel(value: String) = mapOf(
            "check_history" to "翻聊天记录", "apologize" to "先道歉",
            "give_commitment" to "给承诺", "explain" to "解释清楚",
            "acknowledge" to "接住情绪", "say_less" to "少说两句",
            "make_plan" to "定个安排")[value] ?: value
    }
}

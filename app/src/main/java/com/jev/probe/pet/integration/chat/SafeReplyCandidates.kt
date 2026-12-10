package com.jev.probe.pet.integration.chat

import com.jev.probe.core.RankedReply
import com.jev.probe.pet.core.SafeTextBoundary
import kotlin.math.roundToInt

internal data class SafeReplyCandidate(val text: String, val percent: Int)

/** Canonical candidate identity shared by runtime, UI, fallback, retention, and fill checks. */
internal object SafeReplyCandidates {
    fun normalize(replies: List<RankedReply>): List<SafeReplyCandidate> = replies.asSequence()
        .map { reply ->
            SafeReplyCandidate(
                SafeTextBoundary.sanitizeAndTruncate(reply.text, MAX_CODE_POINTS).trim(),
                if (reply.prob.isFinite())
                    (reply.prob.coerceIn(0.0, 1.0) * 100).roundToInt()
                else 0
            )
        }
        .filter { it.text.isNotBlank() }
        .take(MAX_CANDIDATES)
        .toList()

    private const val MAX_CANDIDATES = 3
    private const val MAX_CODE_POINTS = 160
}

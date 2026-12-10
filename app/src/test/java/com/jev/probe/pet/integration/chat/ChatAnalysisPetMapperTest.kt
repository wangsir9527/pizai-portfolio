package com.jev.probe.pet.integration.chat

import com.jev.probe.core.*
import com.jev.probe.pet.core.*
import com.jev.probe.pet.memory.SafeEventRecord
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ChatAnalysisPetMapperTest {
    private val mapper = ChatAnalysisPetMapper()

    @Test fun `danger scale is normalized and invalid risk is conservatively sensitive high`() {
        val low = mapper.map(analysis(danger = Score(1.0, 0.9, 9)), emptyList()).scene
        val medium = mapper.map(analysis(danger = Score(4.0, 0.9, 9)), emptyList()).scene
        val scaledHigh = mapper.map(analysis(danger = Score(2.0, 0.9, 3)), emptyList()).scene
        assertEquals(SceneRisk.LOW, low.risk)
        assertEquals(SceneRisk.MEDIUM, medium.risk)
        assertEquals(SceneRisk.HIGH, scaledHigh.risk)

        listOf<Score?>(null, Score(Double.NaN, 0.9, 9), Score(10.0, 0.9, 9), Score(1.0, 0.9, 0))
            .forEach { invalid ->
                val scene = mapper.map(analysis(danger = invalid), emptyList()).scene
                assertEquals(SceneRisk.HIGH, scene.risk)
                assertEquals(SceneSensitivity.SENSITIVE, scene.sensitivity)
                assertEquals(SceneSentiment.LOW, scene.sentiment)
            }
    }

    @Test fun `venting and unknown choices map to safe controlled scene labels only`() {
        val vent = mapper.map(analysis(
            intent = Choice("vent_anger", 0.9, emptyMap()),
            danger = Score(1.0, 0.9, 9),
            need = Choice("care", 0.8, emptyMap()),
            action = Choice("acknowledge", 0.8, emptyMap()),
            shouldReply = 0.8
        ), emptyList()).scene
        assertEquals(SceneSentiment.LOW, vent.sentiment)
        assertEquals("intent=VENT_ANGER;need=CARE;action=ACKNOWLEDGE;reply=true", vent.summary)

        val raw = "RAW-CHAT-SENTINEL-do-not-copy"
        val unknown = mapper.map(analysis(
            intent = Choice(raw, 0.9, emptyMap()),
            danger = Score(0.0, 0.9, 9),
            need = Choice(raw, 0.9, emptyMap()),
            action = Choice(raw, 0.9, emptyMap())
        ), listOf(RankedReply(raw, 1.0)))
        assertEquals(SceneSensitivity.SENSITIVE, unknown.scene.sensitivity)
        assertFalse(unknown.scene.summary.orEmpty().contains(raw))
        assertTrue(unknown.scene.summary.orEmpty().contains("UNKNOWN"))

        val event = PetEvent.AnalysisCompleted(EventId("e"), Instant.EPOCH,
            RuntimeContextKey("pkg", 1, 1, "c", 1, "r"), unknown.scene, unknown.candidates)
        val safe = SafeEventRecord.from(event).toString()
        assertFalse(safe.contains(raw))
        assertEquals(1, safe.substringAfter("candidateCount=").substringBefore(')').toInt())
    }

    @Test fun `resolved casual scene is positive and candidate UI input is bounded in memory`() {
        val replies = listOf(
            RankedReply(" first ", 0.9),
            RankedReply(" ", 0.8),
            RankedReply("second\u0001line", 0.7),
            RankedReply("长".repeat(300), 0.6),
            RankedReply("fourth", 0.5)
        )
        val mapped = mapper.map(analysis(
            intent = Choice("casual_chat", 0.9, emptyMap()),
            danger = Score(1.0, 0.9, 9),
            tension = 0.8
        ), replies)
        assertEquals(SceneSentiment.POSITIVE, mapped.scene.sentiment)
        assertEquals(3, mapped.candidates.size)
        assertEquals("first", mapped.candidates[0])
        assertFalse(mapped.candidates[1].any(Char::isISOControl))
        assertTrue(mapped.candidates[2].codePointCount(0, mapped.candidates[2].length) <= 160)
        assertFalse(mapped.candidates.contains("fourth"))
    }

    @Test fun `candidate cleaning removes bidi and malformed utf16 while preserving emoji`() {
        val mapped = mapper.map(analysis(), listOf(
            RankedReply("safe👩‍💻${'\u202E'}spoof${'\uD800'}end", 1.0)
        ))
        val candidate = mapped.candidates.single()
        assertTrue(candidate.contains("👩‍💻"))
        assertFalse(candidate.contains('\u202E'))
        assertFalse(candidate.contains('\uD800'))
        assertTrue(SafeTextBoundary.isSafe(candidate))
    }

    private fun analysis(
        intent: Choice? = Choice("request_action", 0.8, emptyMap()),
        danger: Score? = Score(1.0, 0.9, 9),
        need: Choice? = Choice("action", 0.8, emptyMap()),
        action: Choice? = Choice("make_plan", 0.8, emptyMap()),
        shouldReply: Double? = 0.4,
        tension: Double? = 0.2
    ) = Analysis(intent, danger, need, shouldReply, action, tension, null, emptyList(), 1L,
        error = "MODEL-ERROR-SENTINEL")
}

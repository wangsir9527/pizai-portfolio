package com.jev.probe.pet.memory.db

import com.jev.probe.pet.core.*
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class SafeSnapshotCodecTest {
    private val codec = SafeSnapshotCodec()

    @Test fun `完整运行时快照可无损往返并保持两个256窗口和预留`() {
        val source = RuntimeContextKey("com.tencent.mm", 7, 11, "conversation-1", 12, "request-1")
        val state = PetState(
            presenceMode = PresenceMode.ACTIVE,
            mood = PetMood.MISCHIEVOUS,
            energy = .75f,
            intimacy = 63,
            teasingAcceptance = .8f,
            activity = PetActivity.RESPONDING,
            lastInteractionAt = Instant.parse("2026-09-24T01:02:03.456Z"),
            proactiveBudget = 2,
            proactiveBudgetDay = LocalDate.parse("2026-09-24"),
            cooldowns = mapOf(ActionType.PET_BUBBLE to Instant.parse("2026-09-24T02:00:00Z")),
            context = PetContext(
                source = source,
                isSensitiveScene = true,
                sceneRisk = SceneRisk.MEDIUM,
                dismissalStreak = 2,
                ignoredStreak = 3,
                lastFailure = RuntimeFailure(AnalysisFailureReason.TIMEOUT, true)
            )
        )
        val snapshot = RuntimeSnapshot(
            state = state,
            version = 9,
            recentEventIds = (1..256).map { EventId("event-$it") },
            recentActionIds = (1..256).map { ActionRequestId("action-$it") },
            pendingReservations = mapOf(
                ActionRequestId("action-256") to ProactiveReservation(
                    LocalDate.parse("2026-09-24"), ActionType.PET_BUBBLE, 1)
            )
        )

        val encoded = codec.encode(snapshot)
        val decoded = codec.decode(encoded)

        assertEquals(SnapshotDecodeResult.Success(snapshot), decoded)
        assertEquals(encoded, codec.encode((decoded as SnapshotDecodeResult.Success).snapshot))
    }

    @Test fun `当前未发布快照只编码真实运行状态并可回读`() {
        val snapshot = RuntimeSnapshot(PetState(), 1, emptyList(), emptyList(), emptyMap())
        val encoded = codec.encode(snapshot)
        val state = org.json.JSONObject(encoded.stateJson)
        val context = state.getJSONObject("context")

        assertEquals(
            setOf("source", "isSensitiveScene", "sceneRisk", "dismissalStreak", "ignoredStreak", "lastFailure"),
            context.keySet()
        )
        assertEquals(SnapshotDecodeResult.Success(snapshot), codec.decode(encoded))
    }

    @Test fun `未知枚举和损坏JSON返回结构化失败而不是默认状态`() {
        val encoded = codec.encode(RuntimeSnapshot(PetState(), 1, emptyList(), emptyList(), emptyMap()))

        val unknownEnum = codec.decode(encoded.copy(
            stateJson = encoded.stateJson.replace("\"IDLE\"", "\"NOT_A_MOOD\"", ignoreCase = false)
        ))
        val corruptJson = codec.decode(encoded.copy(pendingReservationsJson = "{not-json"))

        assertEquals(SnapshotDecodeFailure.UNKNOWN_ENUM,
            (unknownEnum as SnapshotDecodeResult.Failure).reason)
        assertEquals(SnapshotDecodeFailure.CORRUPT_JSON,
            (corruptJson as SnapshotDecodeResult.Failure).reason)
    }

    @Test fun `恢复时只归一化允许的越界数值`() {
        val encoded = codec.encode(RuntimeSnapshot(PetState(), 3, emptyList(), emptyList(), emptyMap()))
        val changed = encoded.copy(stateJson = encoded.stateJson
            .replace("\"energy\":1", "\"energy\":99")
            .replace("\"intimacy\":0", "\"intimacy\":999")
            .replace("\"proactiveBudget\":3", "\"proactiveBudget\":99"))

        val result = codec.decode(changed) as SnapshotDecodeResult.Success

        assertEquals(1f, result.snapshot.state.energy)
        assertEquals(100, result.snapshot.state.intimacy)
        assertEquals(3, result.snapshot.state.proactiveBudget)
    }

    @Test fun `整数字段拒绝任何精度丢失且精确处理Int边界`() {
        val encoded = withSource()
        val invalid = listOf(
            encoded.stateJson.replace("\"intimacy\":0", "\"intimacy\":1.0000000000000000001"),
            encoded.stateJson.replace("\"windowId\":7", "\"windowId\":1.0000000000000000001"),
            encoded.stateJson.replace("\"windowId\":7", "\"windowId\":2147483648"),
            encoded.stateJson.replace("\"windowId\":7", "\"windowId\":-2147483649")
        )
        invalid.forEach { assertFailure(codec.decode(encoded.copy(stateJson = it))) }

        listOf(Int.MIN_VALUE, Int.MAX_VALUE).forEach { boundary ->
            val changed = encoded.copy(stateJson = encoded.stateJson
                .replace("\"windowId\":7", "\"windowId\":$boundary"))
            val result = codec.decode(changed) as SnapshotDecodeResult.Success
            assertEquals(boundary, result.snapshot.state.context.source?.windowId)
        }
    }

    @Test fun `Long字段拒绝高精度小数和越界并接受最大合法值`() {
        val encoded = withSource()
        listOf(
            "9007199254740992.5",
            "9223372036854775808",
            "-9223372036854775809",
            Long.MIN_VALUE.toString()
        ).forEach { value ->
            val changed = encoded.copy(stateJson = encoded.stateJson
                .replace("\"windowEpoch\":11", "\"windowEpoch\":$value"))
            assertFailure(codec.decode(changed))
        }
        val max = encoded.copy(stateJson = encoded.stateJson
            .replace("\"windowEpoch\":11", "\"windowEpoch\":${Long.MAX_VALUE}"))
        assertEquals(Long.MAX_VALUE,
            (codec.decode(max) as SnapshotDecodeResult.Success).snapshot.state.context.source?.windowEpoch)
    }

    @Test fun `非有限浮点及溢出指数不能被归一化成默认值`() {
        val encoded = codec.encode(RuntimeSnapshot(PetState(), 1, emptyList(), emptyList(), emptyMap()))
        listOf("NaN", "Infinity", "-Infinity", "1e9999").forEach { value ->
            val changed = encoded.copy(stateJson = encoded.stateJson
                .replace("\"energy\":1", "\"energy\":$value"))
            assertFailure(codec.decode(changed))
        }
    }

    @Test fun `任意层级重复key都作为损坏而不是采用最后值`() {
        val encoded = withSource(conversationId = "escaped-\"-}-]-[")
        val duplicateRoot = encoded.copy(stateJson = encoded.stateJson
            .replace("\"mood\":\"IDLE\"", "\"mood\":\"IDLE\",\"mood\":\"PROUD\""))
        val duplicateCooldown = encoded.copy(stateJson = encoded.stateJson
            .replace("\"cooldowns\":{}", "\"cooldowns\":{\"PET_BUBBLE\":\"2026-09-24T00:00:00Z\",\"PET_BUBBLE\":\"2026-09-25T00:00:00Z\"}"))
        val reservation = "{\"day\":\"2026-09-24\",\"actionType\":\"PET_BUBBLE\",\"budgetCost\":1}"
        val duplicateReservation = encoded.copy(
            pendingReservationsJson = "{\"a\\\"}]\":$reservation,\"a\\\"}]\":$reservation}")

        listOf(duplicateRoot, duplicateCooldown, duplicateReservation).forEach {
            assertEquals(SnapshotDecodeFailure.CORRUPT_JSON,
                (codec.decode(it) as SnapshotDecodeResult.Failure).reason)
        }
    }

    @Test fun `去重窗口和预留恢复均严格限制256项`() {
        val encoded = codec.encode(RuntimeSnapshot(PetState(), 1, emptyList(), emptyList(), emptyMap()))
        val eventIds = (1..257).joinToString(prefix = "[", postfix = "]") { "\"e$it\"" }
        val actionIds = (1..257).joinToString(prefix = "[", postfix = "]") { "\"a$it\"" }
        val reservations = (1..257).joinToString(prefix = "{", postfix = "}") {
            "\"a$it\":{\"day\":\"2026-09-24\",\"actionType\":\"PET_BUBBLE\",\"budgetCost\":1}"
        }

        assertFailure(codec.decode(encoded.copy(recentEventIdsJson = eventIds)))
        assertFailure(codec.decode(encoded.copy(recentActionIdsJson = actionIds)))
        assertFailure(codec.decode(encoded.copy(recentEventIdsJson = "[\"same\",\"same\"]")))
        assertFailure(codec.decode(encoded.copy(recentActionIdsJson = "[\"same\",\"same\"]")))
        assertFailure(codec.decode(encoded.copy(pendingReservationsJson = reservations)))
    }

    @Test fun `非法预留字段逐项结构化失败`() {
        val encoded = codec.encode(RuntimeSnapshot(PetState(), 1, emptyList(), emptyList(), emptyMap()))
        val invalid = listOf(
            "{\"\":{\"day\":\"2026-09-24\",\"actionType\":\"PET_BUBBLE\",\"budgetCost\":1}}",
            "{\"a\":{\"day\":\"not-a-date\",\"actionType\":\"PET_BUBBLE\",\"budgetCost\":1}}",
            "{\"a\":{\"day\":\"2026-09-24\",\"actionType\":\"NOT_AN_ACTION\",\"budgetCost\":1}}",
            "{\"a\":{\"day\":\"2026-09-24\",\"actionType\":\"PET_BUBBLE\",\"budgetCost\":0}}",
            "{\"a\":{\"day\":\"2026-09-24\",\"actionType\":\"PET_BUBBLE\",\"budgetCost\":-1}}",
            "{\"a\":{\"day\":\"2026-09-24\",\"actionType\":\"PET_BUBBLE\",\"budgetCost\":1.1}}",
            "{\"a\":{\"day\":\"2026-09-24\",\"actionType\":\"PET_BUBBLE\",\"budgetCost\":2147483648}}"
        )
        invalid.forEach { assertFailure(codec.decode(encoded.copy(pendingReservationsJson = it))) }
    }

    @Test fun `reviewer复现的超长conversationId不能生成无法回读的快照`() {
        assertEncodeRejected(withSourceSnapshot("x".repeat(1_000_100)))
    }

    @Test fun `四个持久化JSON列在精确边界可往返且超一字符即拒绝`() {
        JsonColumn.entries.forEach { column ->
            val boundary = snapshotWithColumnSize(column, 1_000_000)
            val encoded = codec.encode(boundary)

            assertEquals(1_000_000, column.value(encoded).length)
            assertEquals(SnapshotDecodeResult.Success(boundary), codec.decode(encoded))
            assertEncodeRejected(snapshotWithColumnSize(column, 1_000_001))
        }
    }

    private fun withSource(conversationId: String = "conversation-1"): EncodedRuntimeSnapshot {
        return codec.encode(withSourceSnapshot(conversationId))
    }

    private fun withSourceSnapshot(conversationId: String): RuntimeSnapshot {
        val source = RuntimeContextKey("com.tencent.mm", 7, 11, conversationId, 12, "request-1")
        return RuntimeSnapshot(PetState(context = PetContext(source = source)),
            1, emptyList(), emptyList(), emptyMap())
    }

    private fun snapshotWithColumnSize(column: JsonColumn, target: Int): RuntimeSnapshot {
        val source = RuntimeContextKey("pkg", null, 0, "c", 0)
        val reservation = ProactiveReservation(LocalDate.parse("2026-09-24"), ActionType.PET_BUBBLE, 1)
        val seed = RuntimeSnapshot(PetState(context = PetContext(source = source)), 1,
            listOf(EventId("e")), listOf(ActionRequestId("a")),
            mapOf(ActionRequestId("r") to reservation))
        val encoded = codec.encode(seed)
        val value = "x".repeat(target - column.value(encoded).length + 1)
        return when (column) {
            JsonColumn.STATE -> seed.copy(state = seed.state.copy(context = seed.state.context.copy(
                source = source.copy(conversationId = value))))
            JsonColumn.EVENT_IDS -> seed.copy(recentEventIds = listOf(EventId(value)))
            JsonColumn.ACTION_IDS -> seed.copy(recentActionIds = listOf(ActionRequestId(value)))
            JsonColumn.RESERVATIONS -> seed.copy(
                pendingReservations = mapOf(ActionRequestId(value) to reservation))
        }
    }

    private fun assertEncodeRejected(snapshot: RuntimeSnapshot) {
        try {
            codec.encode(snapshot)
            fail("oversized canonical JSON must be rejected")
        } catch (_: IllegalArgumentException) {
            // Expected at the codec boundary before persistence.
        }
    }

    private fun assertFailure(result: SnapshotDecodeResult) {
        assertTrue("expected structured failure but got $result", result is SnapshotDecodeResult.Failure)
    }

    private enum class JsonColumn {
        STATE, EVENT_IDS, ACTION_IDS, RESERVATIONS;

        fun value(encoded: EncodedRuntimeSnapshot): String = when (this) {
            STATE -> encoded.stateJson
            EVENT_IDS -> encoded.recentEventIdsJson
            ACTION_IDS -> encoded.recentActionIdsJson
            RESERVATIONS -> encoded.pendingReservationsJson
        }
    }
}

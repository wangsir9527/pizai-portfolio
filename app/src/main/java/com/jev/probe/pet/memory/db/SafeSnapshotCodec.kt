package com.jev.probe.pet.memory.db

import com.jev.probe.json.*
import com.jev.probe.pet.core.*
import com.jev.probe.pet.memory.SafeEventRecord
import com.jev.probe.pet.memory.SafeReceiptRecord
import com.jev.probe.pet.memory.db.entity.PetEventEntity
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_PERSISTED_JSON_CHARS = 1_000_000

data class EncodedRuntimeSnapshot(
    val version: Long,
    val stateJson: String,
    val recentEventIdsJson: String,
    val recentActionIdsJson: String,
    val pendingReservationsJson: String
)

enum class SnapshotDecodeFailure { CORRUPT_JSON, UNKNOWN_ENUM, INVALID_VALUE }

sealed interface SnapshotDecodeResult {
    data class Success(val snapshot: RuntimeSnapshot) : SnapshotDecodeResult
    data class Failure(val reason: SnapshotDecodeFailure) : SnapshotDecodeResult
}

class PetMemoryCorruptionException(val reason: SnapshotDecodeFailure) :
    IllegalStateException("Pet memory row is not decodable: $reason")

/** Encodes only the frozen Plan 03 state model; transient text never enters this boundary. */
class SafeSnapshotCodec {
    fun encode(snapshot: RuntimeSnapshot): EncodedRuntimeSnapshot {
        val normalized = snapshot.normalized()
        return EncodedRuntimeSnapshot(
            normalized.version,
            stateJson(normalized.state).toString(),
            JSONArray(normalized.recentEventIds.map { it.value }).toString(),
            JSONArray(normalized.recentActionIds.map { it.value }).toString(),
            reservationsJson(normalized.pendingReservations).toString()
        ).also(EncodedRuntimeSnapshot::requirePersistableSize)
    }

    fun decode(encoded: EncodedRuntimeSnapshot): SnapshotDecodeResult {
        return try {
            if (encoded.version < 0) return SnapshotDecodeResult.Failure(SnapshotDecodeFailure.INVALID_VALUE)
            val eventIds = idArray(encoded.recentEventIdsJson, ::EventId)
            val actionIds = idArray(encoded.recentActionIdsJson, ::ActionRequestId)
            if (eventIds.size > 256 || eventIds.distinct().size != eventIds.size ||
                actionIds.size > 256 || actionIds.distinct().size != actionIds.size) {
                return SnapshotDecodeResult.Failure(SnapshotDecodeFailure.INVALID_VALUE)
            }
            val reservations = reservations(StrictJsonReader.parseObject(
                encoded.pendingReservationsJson, MAX_PERSISTED_JSON_CHARS))
            if (reservations.size > 256) {
                return SnapshotDecodeResult.Failure(SnapshotDecodeFailure.INVALID_VALUE)
            }
            SnapshotDecodeResult.Success(RuntimeSnapshot(
                state(StrictJsonReader.parseObject(encoded.stateJson, MAX_PERSISTED_JSON_CHARS)), encoded.version,
                eventIds, actionIds, reservations
            ).normalized())
        } catch (_: UnknownEnumException) {
            SnapshotDecodeResult.Failure(SnapshotDecodeFailure.UNKNOWN_ENUM)
        } catch (failure: StrictJsonException) {
            SnapshotDecodeResult.Failure(if (failure.reason == StrictJsonFailure.RANGE)
                SnapshotDecodeFailure.INVALID_VALUE else SnapshotDecodeFailure.CORRUPT_JSON)
        } catch (_: java.time.DateTimeException) {
            SnapshotDecodeResult.Failure(SnapshotDecodeFailure.INVALID_VALUE)
        } catch (_: IllegalArgumentException) {
            SnapshotDecodeResult.Failure(SnapshotDecodeFailure.INVALID_VALUE)
        }
    }

    fun eventEntity(record: SafeEventRecord): PetEventEntity {
        val payload = JSONObject()
            .putNullable("sourceGenerationId", record.sourceGenerationId)
            .putNullable("sourceRequestId", record.sourceRequestId)
            .putNullable("sentiment", record.sentiment?.name)
            .putNullable("sensitivity", record.sensitivity?.name)
            .putNullable("risk", record.risk?.name)
            .putNullable("needsReply", record.needsReply)
            .put("candidateCount", record.candidateCount.coerceAtLeast(0))
        return PetEventEntity(
            recordKind = RECORD_EVENT,
            eventOrActionId = record.eventId.value,
            eventType = record.type.name,
            actionType = null,
            result = null,
            failureReason = null,
            occurredAt = record.occurredAt.toString(),
            opaqueSourceId = record.sourceConversationId,
            safePayloadJson = payload.toString()
        )
    }

    fun receiptEntity(record: SafeReceiptRecord): PetEventEntity {
        val payload = JSONObject()
            .putNullable("surface", record.surface?.name)
            .put("count", record.count.coerceAtLeast(0))
        return PetEventEntity(
            recordKind = RECORD_RECEIPT,
            eventOrActionId = record.actionId.value,
            eventType = null,
            actionType = record.actionType.name,
            result = record.result.name,
            failureReason = record.failureReason?.name,
            occurredAt = null,
            opaqueSourceId = null,
            safePayloadJson = payload.toString()
        )
    }

    fun batchHash(encoded: EncodedRuntimeSnapshot, records: List<PetEventEntity>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        listOf(
            encoded.version.toString(), encoded.stateJson, encoded.recentEventIdsJson,
            encoded.recentActionIdsJson, encoded.pendingReservationsJson
        ).forEach { digest.addFramed(it) }
        records.sortedWith(compareBy(PetEventEntity::recordKind, PetEventEntity::eventOrActionId))
            .forEach { record ->
                listOf(record.recordKind, record.eventOrActionId, record.eventType, record.actionType,
                    record.result, record.failureReason, record.occurredAt, record.opaqueSourceId,
                    record.safePayloadJson).forEach { digest.addFramed(it) }
            }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun stateJson(state: PetState): JSONObject = JSONObject()
        .put("presenceMode", state.presenceMode.name)
        .put("mood", state.mood.name)
        .put("energy", state.energy.toDouble())
        .put("intimacy", state.intimacy)
        .put("teasingAcceptance", state.teasingAcceptance.toDouble())
        .put("activity", state.activity.name)
        .putNullable("lastInteractionAt", state.lastInteractionAt?.toString())
        .put("proactiveBudget", state.proactiveBudget)
        .putNullable("proactiveBudgetDay", state.proactiveBudgetDay?.toString())
        .put("cooldowns", JSONObject().also { out ->
            state.cooldowns.toSortedMap(compareBy { it.name }).forEach { (type, at) -> out.put(type.name, at.toString()) }
        })
        .put("context", contextJson(state.context))

    private fun contextJson(context: PetContext): JSONObject = JSONObject()
        .putNullable("source", context.source?.let(::sourceJson))
        .put("isSensitiveScene", context.isSensitiveScene)
        .put("sceneRisk", context.sceneRisk.name)
        .put("dismissalStreak", context.dismissalStreak)
        .put("ignoredStreak", context.ignoredStreak)
        .putNullable("lastFailure", context.lastFailure?.let {
            JSONObject().put("reason", it.reason.name).put("retryable", it.retryable)
        })

    private fun sourceJson(source: RuntimeContextKey): JSONObject = JSONObject()
        .put("windowPackage", source.windowPackage)
        .putNullable("windowId", source.windowId)
        .put("windowEpoch", source.windowEpoch)
        .put("conversationId", source.conversationId)
        .put("generationId", source.generationId)
        .putNullable("requestId", source.requestId)

    private fun reservationsJson(values: Map<ActionRequestId, ProactiveReservation>): JSONObject =
        JSONObject().also { out ->
            values.entries.sortedBy { it.key.value }.forEach { (id, reservation) ->
                out.put(id.value, JSONObject()
                    .put("day", reservation.day.toString())
                    .put("actionType", reservation.actionType.name)
                    .put("budgetCost", reservation.budgetCost))
            }
        }

    private fun state(json: StrictJsonObject): PetState {
        val cooldownsJson = json.objectValue("cooldowns")
        val cooldowns = linkedMapOf<ActionType, Instant>()
        cooldownsJson.keys().sorted().forEach { key ->
            cooldowns[enumValue(key)] = Instant.parse(cooldownsJson.string(key))
        }
        return PetState(
            presenceMode = enumValue(json.string("presenceMode")),
            mood = enumValue(json.string("mood")),
            energy = json.number("energy").floatFinite(),
            intimacy = json.int("intimacy"),
            teasingAcceptance = json.number("teasingAcceptance").floatFinite(),
            activity = enumValue(json.string("activity")),
            lastInteractionAt = json.optionalString("lastInteractionAt")?.let(Instant::parse),
            proactiveBudget = json.int("proactiveBudget"),
            proactiveBudgetDay = json.optionalString("proactiveBudgetDay")?.let(LocalDate::parse),
            cooldowns = cooldowns,
            context = context(json.objectValue("context"))
        ).normalized()
    }

    private fun context(json: StrictJsonObject): PetContext {
        val failure = json.optionalObject("lastFailure")?.let {
            RuntimeFailure(enumValue(it.string("reason")), it.boolean("retryable"))
        }
        return PetContext(
            source = json.optionalObject("source")?.let(::source),
            isSensitiveScene = json.boolean("isSensitiveScene"),
            sceneRisk = enumValue(json.string("sceneRisk")),
            dismissalStreak = json.int("dismissalStreak"),
            ignoredStreak = json.int("ignoredStreak"),
            lastFailure = failure
        )
    }

    private fun source(json: StrictJsonObject): RuntimeContextKey = RuntimeContextKey(
        windowPackage = json.string("windowPackage"),
        windowId = json.optionalInt("windowId"),
        windowEpoch = json.long("windowEpoch"),
        conversationId = json.string("conversationId"),
        generationId = json.long("generationId"),
        requestId = json.optionalString("requestId")
    )

    private fun reservations(json: StrictJsonObject): Map<ActionRequestId, ProactiveReservation> =
        linkedMapOf<ActionRequestId, ProactiveReservation>().also { result ->
            json.keys().sorted().forEach { rawId ->
                val value = json.objectValue(rawId)
                result[ActionRequestId(rawId)] = ProactiveReservation(
                    LocalDate.parse(value.string("day")),
                    enumValue(value.string("actionType")),
                    value.int("budgetCost")
                )
            }
        }

    private fun <T> idArray(json: String, constructor: (String) -> T): List<T> {
        val array = StrictJsonReader.parse(json, MAX_PERSISTED_JSON_CHARS) as? StrictJsonArray
            ?: throw StrictJsonException(StrictJsonFailure.TYPE)
        return array.values.map { value ->
            val raw = (value as? StrictJsonString)?.value
                ?: throw StrictJsonException(StrictJsonFailure.TYPE)
            constructor(raw)
        }
    }

    private inline fun <reified T : Enum<T>> enumValue(raw: String): T =
        enumValues<T>().firstOrNull { it.name == raw } ?: throw UnknownEnumException()

    private class UnknownEnumException : RuntimeException()

    companion object {
        const val RECORD_EVENT = "EVENT"
        const val RECORD_RECEIPT = "RECEIPT"
    }
}

private fun EncodedRuntimeSnapshot.requirePersistableSize() {
    listOf(stateJson, recentEventIdsJson, recentActionIdsJson, pendingReservationsJson).forEach {
        require(it.length <= MAX_PERSISTED_JSON_CHARS) {
            "Runtime JSON column exceeds persistence limit"
        }
    }
}

private fun JSONObject.putNullable(name: String, value: Any?): JSONObject = put(name, value ?: JSONObject.NULL)

private fun MessageDigest.addFramed(value: String?) {
    val bytes = value?.toByteArray(Charsets.UTF_8) ?: byteArrayOf()
    update((value?.let { bytes.size } ?: -1).toString().toByteArray(Charsets.US_ASCII))
    update(0)
    update(bytes)
    update(0)
}

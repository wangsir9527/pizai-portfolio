package com.jev.probe.pet.integration.model

import com.jev.probe.pet.core.*
import org.json.JSONObject

enum class DecisionParseFailure {
    MALFORMED_JSON,
    DUPLICATE_FIELD,
    INVALID_FIELD_SET,
    INVALID_TYPE,
    UNKNOWN_ENUM,
    OUT_OF_RANGE,
    INVALID_MESSAGE
}

sealed interface DecisionParseResult {
    data class Valid(val decision: BehaviorDecision) : DecisionParseResult
    data class Invalid(val reason: DecisionParseFailure) : DecisionParseResult
}

/** Converts untrusted model output into the frozen core decision contract. */
class BehaviorDecisionParser {
    fun parse(raw: String): DecisionParseResult {
        when (StrictJsonObjectScanner.scan(raw)) {
            StrictObjectScan.DUPLICATE_KEY ->
                return DecisionParseResult.Invalid(DecisionParseFailure.DUPLICATE_FIELD)
            StrictObjectScan.MALFORMED ->
                return DecisionParseResult.Invalid(DecisionParseFailure.MALFORMED_JSON)
            StrictObjectScan.VALID -> Unit
        }
        val json = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return DecisionParseResult.Invalid(DecisionParseFailure.MALFORMED_JSON)
        }
        val keys = buildSet { json.keys().forEachRemaining(::add) }
        if (keys != REQUIRED_FIELDS)
            return DecisionParseResult.Invalid(DecisionParseFailure.INVALID_FIELD_SET)

        val mood = enumField<PetMood>(json, "mood") ?: return invalidEnumOrType(json, "mood")
        val intent = enumField<BehaviorIntent>(json, "intent") ?: return invalidEnumOrType(json, "intent")
        val tone = enumField<PetTone>(json, "tone") ?: return invalidEnumOrType(json, "tone")
        val animationValue = json.get("animation")
        val animation = when (animationValue) {
            JSONObject.NULL -> null
            is String -> PetAnimation.entries.firstOrNull { it.name == animationValue }
                ?: return DecisionParseResult.Invalid(DecisionParseFailure.UNKNOWN_ENUM)
            else -> return DecisionParseResult.Invalid(DecisionParseFailure.INVALID_TYPE)
        }
        val urgency = finiteUnitNumber(json.get("urgency"))
            ?: return invalidNumber(json.get("urgency"))
        val confidence = finiteUnitNumber(json.get("confidence"))
            ?: return invalidNumber(json.get("confidence"))
        @Suppress("UNUSED_VARIABLE")
        val validatedButUnusedUrgency = urgency

        val messageValue = json.get("message")
        val message = when (messageValue) {
            JSONObject.NULL -> null
            is String -> messageValue
            else -> return DecisionParseResult.Invalid(DecisionParseFailure.INVALID_TYPE)
        }
        if (intent == BehaviorIntent.SPEAK) {
            if (!validMessage(message))
                return DecisionParseResult.Invalid(DecisionParseFailure.INVALID_MESSAGE)
        } else if (message != null) {
            return DecisionParseResult.Invalid(DecisionParseFailure.INVALID_MESSAGE)
        }
        return DecisionParseResult.Valid(
            BehaviorDecision(intent, mood, animation, message, tone, confidence.toFloat())
        )
    }

    private inline fun <reified T : Enum<T>> enumField(json: JSONObject, name: String): T? {
        val value = json.get(name) as? String ?: return null
        return enumValues<T>().firstOrNull { it.name == value }
    }

    private fun invalidEnumOrType(json: JSONObject, name: String): DecisionParseResult.Invalid =
        DecisionParseResult.Invalid(
            if (json.get(name) is String) DecisionParseFailure.UNKNOWN_ENUM
            else DecisionParseFailure.INVALID_TYPE
        )

    private fun finiteUnitNumber(value: Any): Double? {
        if (value !is Number) return null
        val number = value.toDouble()
        return number.takeIf { it.isFinite() && it in 0.0..1.0 }
    }

    private fun invalidNumber(value: Any) = DecisionParseResult.Invalid(
        if (value is Number) DecisionParseFailure.OUT_OF_RANGE else DecisionParseFailure.INVALID_TYPE
    )

    private fun validMessage(message: String?): Boolean {
        if (message == null || message.isBlank() || message == "null") return false
        val count = message.codePointCount(0, message.length)
        if (count !in 1..MAX_MESSAGE_CODE_POINTS) return false
        return SafeTextBoundary.isSafe(message)
    }

    companion object {
        private val REQUIRED_FIELDS = setOf(
            "mood", "intent", "animation", "message", "tone", "urgency", "confidence"
        )
        private const val MAX_MESSAGE_CODE_POINTS = 80
    }
}

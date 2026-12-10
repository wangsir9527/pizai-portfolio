package com.jev.probe.pet.integration.model

import com.jev.probe.pet.core.*
import org.junit.Assert.*
import org.junit.Test

class BehaviorDecisionParserTest {
    private val parser = BehaviorDecisionParser()

    @Test fun `valid decision keeps core fields and discards wire urgency`() {
        val result = parser.parse(json())
        assertEquals(
            DecisionParseResult.Valid(
                BehaviorDecision(
                    BehaviorIntent.SPEAK,
                    PetMood.MISCHIEVOUS,
                    PetAnimation.PROUD,
                    "这题你先打，我负责帅。",
                    PetTone.TEASING,
                    0.88f
                )
            ),
            result
        )
    }

    @Test fun `strict parser rejects malformed duplicate coerced and unsafe fields`() {
        val longMessage = "崽".repeat(81)
        val cases = listOf(
            "prefix ${json()}",
            "${json()} suffix",
            "${json()} ${json()}",
            json().replaceFirst("\"mood\":\"MISCHIEVOUS\"", "\"mood\":\"IDLE\",\"mood\":\"PROUD\""),
            json().replace("\"confidence\":0.88", "\"confidence\":0.88,\"extra\":1"),
            json().replace("\"urgency\":0.25,", ""),
            json().replace("\"tone\":\"TEASING\"", "\"tone\":\"LOUD\""),
            json().replace("\"urgency\":0.25", "\"urgency\":\"0.25\""),
            json().replace("\"confidence\":0.88", "\"confidence\":\"NaN\""),
            json().replace("\"urgency\":0.25", "\"urgency\":1e400"),
            json().replace("\"confidence\":0.88", "\"confidence\":-0.01"),
            json().replace("\"message\":\"这题你先打，我负责帅。\"", "\"message\":true"),
            json(message = "\"null\""),
            json(message = "\"   \""),
            json(message = "\"$longMessage\""),
            json(message = "\"hello\\u0001\""),
            json(intent = "ANIMATE", message = "\"should-not-exist\""),
            json(intent = "SILENT", message = "{}")
        )

        cases.forEachIndexed { index, raw ->
            val result = parser.parse(raw)
            assertTrue("case $index unexpectedly valid: $result", result is DecisionParseResult.Invalid)
            assertFalse(result.toString().contains("这题你先打"))
            assertFalse(result.toString().contains(longMessage))
        }
    }

    @Test fun `strict parser rejects json extensions and escaped duplicate keys`() {
        val cases = listOf(
            json().replace('"', '\''),
            json().replaceFirst("\"mood\"", "mood"),
            json().dropLast(1) + ",}",
            json().replaceFirst("{", "{/*comment*/"),
            json().replace("\"urgency\":0.25", "\"urgency\":+0.25"),
            json().replace("\"urgency\":0.25", "\"urgency\":01"),
            json().replaceFirst("\"intent\":", "\"mo\\u006fd\":\"IDLE\",\"intent\":")
        )

        cases.forEachIndexed { index, raw ->
            assertTrue("non-standard case $index unexpectedly valid",
                parser.parse(raw) is DecisionParseResult.Invalid)
        }
    }

    @Test fun `speech rejects bidi controls and unpaired surrogates but keeps valid emoji`() {
        val unsafe = listOf(
            json(message = "\"safe\\u202Eevil\""),
            json(message = "\"safe${'\u202E'}evil\""),
            json(message = "\"broken${'\uD800'}text\""),
            json(message = "\"broken\\uD800text\"")
        )
        unsafe.forEach { assertTrue(parser.parse(it) is DecisionParseResult.Invalid) }

        val valid = parser.parse(json(message = "\"皮崽👩‍💻上线\""))
        assertTrue(valid is DecisionParseResult.Valid)
        assertEquals("皮崽👩‍💻上线", (valid as DecisionParseResult.Valid).decision.message)
    }

    @Test fun `parser accepts every currently frozen core enum value`() {
        PetMood.entries.forEach { assertValid(json(mood = it.name)) }
        PetTone.entries.forEach { assertValid(json(tone = it.name)) }
        PetAnimation.entries.forEach { assertValid(json(animation = it.name)) }
        assertValid(json(intent = "SILENT", message = "null", animation = "null"))
        assertValid(json(intent = "ANIMATE", message = "null"))
        assertValid(json(intent = "SPEAK"))
    }

    private fun assertValid(raw: String) {
        assertTrue("expected valid: $raw", parser.parse(raw) is DecisionParseResult.Valid)
    }

    private fun json(
        mood: String = "MISCHIEVOUS",
        intent: String = "SPEAK",
        animation: String = "PROUD",
        message: String = "\"这题你先打，我负责帅。\"",
        tone: String = "TEASING"
    ): String {
        val animationJson = if (animation == "null") "null" else "\"$animation\""
        return """{"mood":"$mood","intent":"$intent","animation":$animationJson,"message":$message,"tone":"$tone","urgency":0.25,"confidence":0.88}"""
    }
}

package com.jev.probe.pet.memory.db

import com.jev.probe.json.StrictJsonArray
import com.jev.probe.json.StrictJsonException
import com.jev.probe.json.StrictJsonReader
import com.jev.probe.json.StrictJsonString

internal class KnowledgeFieldCodecException : IllegalArgumentException()

/** Canonical codec shared by legacy import and daily Room access. */
internal object KnowledgeFieldCodec {
    fun encodeStringList(values: List<String>): String {
        if (values.size > MAX_ITEMS) fail()
        val encoded = buildString {
            append('[')
            values.forEachIndexed { index, value ->
                if (index > 0) append(',')
                appendJsonString(value)
                if (length > MAX_JSON_CHARS) fail()
            }
            append(']')
        }
        if (encoded.length > MAX_JSON_CHARS) fail()
        return encoded
    }

    fun decodeStringList(json: String): List<String> = try {
        val array = StrictJsonReader.parse(json, MAX_JSON_CHARS, MAX_ITEMS) as? StrictJsonArray ?: fail()
        array.values.map { value -> (value as? StrictJsonString)?.value ?: fail() }
    } catch (failure: KnowledgeFieldCodecException) {
        throw failure
    } catch (_: StrictJsonException) {
        fail()
    }

    private fun StringBuilder.appendJsonString(value: String) {
        append('"')
        value.forEach { character ->
            when (character) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000c' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (character.code < 0x20) {
                    append("\\u")
                    append(character.code.toString(16).padStart(4, '0'))
                } else append(character)
            }
        }
        append('"')
    }

    private fun fail(): Nothing = throw KnowledgeFieldCodecException()

    const val MAX_JSON_CHARS = 16 * 1024 * 1024
    private const val MAX_ITEMS = 10_000
}

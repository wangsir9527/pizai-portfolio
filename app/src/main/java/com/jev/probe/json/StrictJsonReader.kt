package com.jev.probe.json

import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

internal enum class StrictJsonFailure { SYNTAX, DUPLICATE_KEY, TYPE, RANGE, INVALID_UTF8 }

internal class StrictJsonException(val reason: StrictJsonFailure) :
    IllegalArgumentException("Strict JSON failure: $reason")

internal sealed interface StrictJsonValue
internal data class StrictJsonString(val value: String) : StrictJsonValue
internal data class StrictJsonNumber(val token: String) : StrictJsonValue {
    fun intExact(): Int = exactInteger(INT_MIN, INT_MAX).intValueExact()

    fun longExact(): Long = exactInteger(LONG_MIN, LONG_MAX).longValueExact()

    fun floatFinite(): Float {
        val value = try { BigDecimal(token).toFloat() }
            catch (_: NumberFormatException) { throw StrictJsonException(StrictJsonFailure.SYNTAX) }
        if (!value.isFinite()) throw StrictJsonException(StrictJsonFailure.RANGE)
        return value
    }

    private fun exactInteger(min: BigDecimal, max: BigDecimal): BigDecimal {
        val decimal = try { BigDecimal(token) }
            catch (_: NumberFormatException) { throw StrictJsonException(StrictJsonFailure.SYNTAX) }
        if (decimal.stripTrailingZeros().scale() > 0) throw StrictJsonException(StrictJsonFailure.TYPE)
        if (decimal < min || decimal > max) throw StrictJsonException(StrictJsonFailure.RANGE)
        return decimal
    }

    private companion object {
        val INT_MIN = BigDecimal.valueOf(Int.MIN_VALUE.toLong())
        val INT_MAX = BigDecimal.valueOf(Int.MAX_VALUE.toLong())
        val LONG_MIN = BigDecimal.valueOf(Long.MIN_VALUE)
        val LONG_MAX = BigDecimal.valueOf(Long.MAX_VALUE)
    }
}
internal data class StrictJsonBoolean(val value: Boolean) : StrictJsonValue
internal data object StrictJsonNull : StrictJsonValue
internal data class StrictJsonArray(val values: List<StrictJsonValue>) : StrictJsonValue
internal data class StrictJsonObject(private val values: Map<String, StrictJsonValue>) : StrictJsonValue {
    fun keys(): Set<String> = values.keys
    fun value(name: String): StrictJsonValue = values[name]
        ?: throw StrictJsonException(StrictJsonFailure.TYPE)
    fun string(name: String): String = (value(name) as? StrictJsonString)?.value
        ?: throw StrictJsonException(StrictJsonFailure.TYPE)
    fun optionalString(name: String): String? = when (val value = value(name)) {
        StrictJsonNull -> null
        is StrictJsonString -> value.value
        else -> throw StrictJsonException(StrictJsonFailure.TYPE)
    }
    fun number(name: String): StrictJsonNumber = value(name) as? StrictJsonNumber
        ?: throw StrictJsonException(StrictJsonFailure.TYPE)
    fun int(name: String): Int = number(name).intExact()
    fun long(name: String): Long = number(name).longExact()
    fun optionalInt(name: String): Int? = when (val value = value(name)) {
        StrictJsonNull -> null
        is StrictJsonNumber -> value.intExact()
        else -> throw StrictJsonException(StrictJsonFailure.TYPE)
    }
    fun boolean(name: String): Boolean = (value(name) as? StrictJsonBoolean)?.value
        ?: throw StrictJsonException(StrictJsonFailure.TYPE)
    fun objectValue(name: String): StrictJsonObject = value(name) as? StrictJsonObject
        ?: throw StrictJsonException(StrictJsonFailure.TYPE)
    fun optionalObject(name: String): StrictJsonObject? = when (val value = value(name)) {
        StrictJsonNull -> null
        is StrictJsonObject -> value
        else -> throw StrictJsonException(StrictJsonFailure.TYPE)
    }
}

/** Small recursive-descent JSON reader with exact number tokens and duplicate-key rejection. */
internal object StrictJsonReader {
    fun parse(
        json: String,
        maxChars: Int,
        maxItems: Int = DEFAULT_MAX_ITEMS
    ): StrictJsonValue = Parser(json, maxChars, maxItems).parse()
    fun parse(
        bytes: ByteArray,
        maxBytes: Int,
        maxItems: Int = DEFAULT_MAX_ITEMS
    ): StrictJsonValue {
        if (maxBytes < 0 || bytes.size > maxBytes) throw StrictJsonException(StrictJsonFailure.RANGE)
        return parse(decodeUtf8(bytes), maxBytes, maxItems)
    }
    fun parseObject(
        json: String,
        maxChars: Int,
        maxItems: Int = DEFAULT_MAX_ITEMS
    ): StrictJsonObject =
        parse(json, maxChars, maxItems) as? StrictJsonObject
        ?: throw StrictJsonException(StrictJsonFailure.TYPE)
    fun parseObject(
        bytes: ByteArray,
        maxBytes: Int,
        maxItems: Int = DEFAULT_MAX_ITEMS
    ): StrictJsonObject =
        parse(bytes, maxBytes, maxItems) as? StrictJsonObject
        ?: throw StrictJsonException(StrictJsonFailure.TYPE)

    private fun decodeUtf8(bytes: ByteArray): String = try {
        StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: java.nio.charset.CharacterCodingException) {
        throw StrictJsonException(StrictJsonFailure.INVALID_UTF8)
    }

    private class Parser(
        private val input: String,
        maxChars: Int,
        private val maxItems: Int
    ) {
        private var offset = 0

        init {
            if (maxChars < 0 || input.length > maxChars || maxItems < 0) {
                throw StrictJsonException(StrictJsonFailure.RANGE)
            }
        }

        fun parse(): StrictJsonValue {
            skipWhitespace()
            val result = value(0)
            skipWhitespace()
            if (offset != input.length) fail()
            return result
        }

        private fun value(depth: Int): StrictJsonValue {
            if (depth >= MAX_DEPTH) throw StrictJsonException(StrictJsonFailure.RANGE)
            if (offset >= input.length) fail()
            return when (input[offset]) {
                '{' -> objectValue(depth + 1)
                '[' -> arrayValue(depth + 1)
                '"' -> StrictJsonString(stringValue())
                't' -> literal("true", StrictJsonBoolean(true))
                'f' -> literal("false", StrictJsonBoolean(false))
                'n' -> literal("null", StrictJsonNull)
                '-', in '0'..'9' -> numberValue()
                else -> fail()
            }
        }

        private fun objectValue(depth: Int): StrictJsonObject {
            offset++
            skipWhitespace()
            val fields = linkedMapOf<String, StrictJsonValue>()
            if (take('}')) return StrictJsonObject(fields)
            while (true) {
                if (offset >= input.length || input[offset] != '"') fail()
                val key = stringValue()
                if (fields.containsKey(key)) throw StrictJsonException(StrictJsonFailure.DUPLICATE_KEY)
                skipWhitespace()
                requireChar(':')
                skipWhitespace()
                fields[key] = value(depth)
                if (fields.size > maxItems) throw StrictJsonException(StrictJsonFailure.RANGE)
                skipWhitespace()
                if (take('}')) return StrictJsonObject(fields)
                requireChar(',')
                skipWhitespace()
            }
        }

        private fun arrayValue(depth: Int): StrictJsonArray {
            offset++
            skipWhitespace()
            val items = mutableListOf<StrictJsonValue>()
            if (take(']')) return StrictJsonArray(items)
            while (true) {
                items += value(depth)
                if (items.size > maxItems) throw StrictJsonException(StrictJsonFailure.RANGE)
                skipWhitespace()
                if (take(']')) return StrictJsonArray(items)
                requireChar(',')
                skipWhitespace()
            }
        }

        private fun stringValue(): String {
            requireChar('"')
            val result = StringBuilder()
            while (offset < input.length) {
                val char = input[offset++]
                when {
                    char == '"' -> return result.toString()
                    char == '\\' -> result.append(escape())
                    char.code < 0x20 -> fail()
                    else -> result.append(char)
                }
            }
            fail()
        }

        private fun escape(): Char {
            if (offset >= input.length) fail()
            return when (val escaped = input[offset++]) {
                '"', '\\', '/' -> escaped
                'b' -> '\b'
                'f' -> '\u000c'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> unicodeEscape()
                else -> fail()
            }
        }

        private fun unicodeEscape(): Char {
            if (offset + 4 > input.length) fail()
            var value = 0
            repeat(4) {
                val digit = input[offset++].digitToIntOrNull(16) ?: fail()
                value = value * 16 + digit
            }
            return value.toChar()
        }

        private fun numberValue(): StrictJsonNumber {
            val start = offset
            take('-')
            if (take('0')) {
                if (offset < input.length && input[offset] in '0'..'9') fail()
            } else {
                requireDigit('1'..'9')
                while (offset < input.length && input[offset] in '0'..'9') offset++
            }
            if (take('.')) {
                requireDigit('0'..'9')
                while (offset < input.length && input[offset] in '0'..'9') offset++
            }
            if (take('e') || take('E')) {
                take('+') || take('-')
                requireDigit('0'..'9')
                while (offset < input.length && input[offset] in '0'..'9') offset++
            }
            return StrictJsonNumber(input.substring(start, offset))
        }

        private fun <T : StrictJsonValue> literal(token: String, value: T): T {
            if (!input.regionMatches(offset, token, 0, token.length)) fail()
            offset += token.length
            return value
        }

        private fun requireDigit(range: CharRange) {
            if (offset >= input.length || input[offset] !in range) fail()
            offset++
        }

        private fun requireChar(expected: Char) {
            if (!take(expected)) fail()
        }

        private fun take(expected: Char): Boolean {
            if (offset < input.length && input[offset] == expected) {
                offset++
                return true
            }
            return false
        }

        private fun skipWhitespace() {
            while (offset < input.length && input[offset] in " \t\r\n") offset++
        }

        private fun fail(): Nothing = throw StrictJsonException(StrictJsonFailure.SYNTAX)
    }

    private const val MAX_DEPTH = 64
    private const val DEFAULT_MAX_ITEMS = 10_000
}

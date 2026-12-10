package com.jev.probe.pet.integration.model

import com.jev.probe.pet.core.SafeTextBoundary

internal enum class StrictObjectScan { VALID, DUPLICATE_KEY, MALFORMED }

/** Strict RFC-style lexer for the flat primitive object emitted by the behavior model. */
internal object StrictJsonObjectScanner {
    fun scan(raw: String): StrictObjectScan = Cursor(raw).scanObject()

    private class Cursor(private val raw: String) {
        private var offset = 0

        fun scanObject(): StrictObjectScan {
            skipWhitespace()
            if (!take('{')) return StrictObjectScan.MALFORMED
            skipWhitespace()
            if (take('}')) return finish()
            val keys = mutableSetOf<String>()
            while (true) {
                val key = parseString() ?: return StrictObjectScan.MALFORMED
                if (!keys.add(key)) return StrictObjectScan.DUPLICATE_KEY
                skipWhitespace()
                if (!take(':')) return StrictObjectScan.MALFORMED
                skipWhitespace()
                if (!parseValue()) return StrictObjectScan.MALFORMED
                skipWhitespace()
                when {
                    take('}') -> return finish()
                    take(',') -> skipWhitespace()
                    else -> return StrictObjectScan.MALFORMED
                }
            }
        }

        private fun finish(): StrictObjectScan {
            skipWhitespace()
            return if (offset == raw.length) StrictObjectScan.VALID else StrictObjectScan.MALFORMED
        }

        private fun parseValue(): Boolean = when (raw.getOrNull(offset)) {
            '"' -> parseString() != null
            'n' -> takeLiteral("null")
            't' -> takeLiteral("true")
            'f' -> takeLiteral("false")
            else -> parseNumber()
        }

        private fun parseNumber(): Boolean {
            val start = offset
            take('-')
            when (raw.getOrNull(offset)) {
                '0' -> {
                    offset++
                    if (raw.getOrNull(offset)?.isDigit() == true) return false
                }
                in '1'..'9' -> while (raw.getOrNull(offset)?.isDigit() == true) offset++
                else -> return false
            }
            if (take('.')) {
                if (raw.getOrNull(offset)?.isDigit() != true) return false
                while (raw.getOrNull(offset)?.isDigit() == true) offset++
            }
            if (raw.getOrNull(offset) == 'e' || raw.getOrNull(offset) == 'E') {
                offset++
                if (raw.getOrNull(offset) == '+' || raw.getOrNull(offset) == '-') offset++
                if (raw.getOrNull(offset)?.isDigit() != true) return false
                while (raw.getOrNull(offset)?.isDigit() == true) offset++
            }
            return offset > start
        }

        private fun parseString(): String? {
            if (!take('"')) return null
            val value = StringBuilder()
            while (offset < raw.length) {
                val char = raw[offset++]
                when {
                    char == '"' -> return value.toString().takeIf(SafeTextBoundary::isWellFormed)
                    char.code < 0x20 -> return null
                    char != '\\' -> value.append(char)
                    offset >= raw.length -> return null
                    else -> when (val escaped = raw[offset++]) {
                        '"', '\\', '/' -> value.append(escaped)
                        'b' -> value.append('\b')
                        'f' -> value.append('\u000C')
                        'n' -> value.append('\n')
                        'r' -> value.append('\r')
                        't' -> value.append('\t')
                        'u' -> {
                            if (offset + 4 > raw.length) return null
                            val code = raw.substring(offset, offset + 4).toIntOrNull(16) ?: return null
                            value.append(code.toChar())
                            offset += 4
                        }
                        else -> return null
                    }
                }
            }
            return null
        }

        private fun takeLiteral(value: String): Boolean {
            if (!raw.startsWith(value, offset)) return false
            offset += value.length
            return true
        }

        private fun take(expected: Char): Boolean {
            if (raw.getOrNull(offset) != expected) return false
            offset++
            return true
        }

        private fun skipWhitespace() {
            while (raw.getOrNull(offset) in JSON_WHITESPACE) offset++
        }
    }

    private val JSON_WHITESPACE = setOf(' ', '\t', '\r', '\n')
}

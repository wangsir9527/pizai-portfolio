package com.jev.probe.pet.core

/** Unicode boundary shared by model text, candidates, memory summaries, and prompts. */
internal object SafeTextBoundary {
    fun isSafe(value: String): Boolean {
        var offset = 0
        while (offset < value.length) {
            val decoded = decode(value, offset) ?: return false
            if (isDangerous(decoded.first)) return false
            offset = decoded.second
        }
        return true
    }

    fun isWellFormed(value: String): Boolean {
        var offset = 0
        while (offset < value.length) {
            offset = decode(value, offset)?.second ?: return false
        }
        return true
    }

    fun sanitizeAndTruncate(value: String, maxCodePoints: Int): String {
        require(maxCodePoints >= 0)
        if (maxCodePoints == 0) return ""
        return buildString {
            var offset = 0
            var written = 0
            while (offset < value.length && written < maxCodePoints) {
                val decoded = decode(value, offset)
                val codePoint = decoded?.first
                appendCodePoint(if (codePoint == null || isDangerous(codePoint)) ' '.code else codePoint)
                offset = decoded?.second ?: offset + 1
                written++
            }
        }
    }

    private fun decode(value: String, offset: Int): Pair<Int, Int>? {
        val first = value[offset]
        return when {
            Character.isHighSurrogate(first) -> {
                if (offset + 1 >= value.length) null else {
                    val second = value[offset + 1]
                    if (!Character.isLowSurrogate(second)) null
                    else Character.toCodePoint(first, second) to offset + 2
                }
            }
            Character.isLowSurrogate(first) -> null
            else -> first.code to offset + 1
        }
    }

    private fun isDangerous(codePoint: Int): Boolean =
        Character.isISOControl(codePoint) || codePoint == 0x061C ||
            codePoint == 0x200E || codePoint == 0x200F ||
            codePoint in 0x202A..0x202E || codePoint in 0x2066..0x206F
}

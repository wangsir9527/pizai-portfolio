package com.jev.probe.capture.ocr

import com.jev.probe.core.Msg

data class OcrTextLine(val text: String, val top: Int, val bottom: Int)

object OcrTextGrouper {
    private val pureTime = Regex("""\d{1,2}[:：]\d{2}""")
    private val tailTime = Regex("""\d{1,2}[:：]\d{2}$""")

    fun group(lines: List<OcrTextLine>): List<Msg> {
        val usable = lines.filter { it.text.isNotBlank() && !pureTime.matches(it.text.trim()) }
            .sortedBy { it.top }
        val result = mutableListOf<Msg>()
        val buffer = StringBuilder()
        var previous: OcrTextLine? = null
        usable.forEach { line ->
            previous?.let { prev ->
                val gap = line.top - prev.bottom
                val height = (prev.bottom - prev.top).coerceAtLeast(1)
                if (gap > height * 1.2f && buffer.isNotEmpty()) {
                    result += Msg("other", buffer.toString())
                    buffer.setLength(0)
                }
            }
            if (buffer.isNotEmpty()) buffer.append(' ')
            buffer.append(line.text.trim())
            previous = line
        }
        if (buffer.isNotEmpty()) result += Msg("other", buffer.toString())
        return result
    }

    fun cleanBubble(raw: String): String {
        var value = raw.trim()
        var changed: Boolean
        do {
            changed = false
            listOf("已读", "未读").forEach { tail ->
                if (value.endsWith(tail)) {
                    value = value.removeSuffix(tail).trim()
                    changed = true
                }
            }
            tailTime.find(value)?.let {
                value = value.substring(0, it.range.first).trim()
                changed = true
            }
        } while (changed && value.isNotEmpty())
        return value
    }
}

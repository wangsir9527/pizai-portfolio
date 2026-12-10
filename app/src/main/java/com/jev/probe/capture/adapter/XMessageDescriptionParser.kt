package com.jev.probe.capture.adapter

object XMessageDescriptionParser {
    private val tailTime = Regex("""\d{1,2}[:：]\d{2}\s*(上午|下午|AM|PM|am|pm)?$""")
    private val trailingDots = Regex("""。+$""")

    fun parse(desc: String): Pair<String, String>? {
        val full = desc.indexOf('：')
        val half = desc.indexOf(": ")
        val cut: Int
        val skip: Int
        when {
            full >= 0 && (half < 0 || full <= half) -> { cut = full; skip = 1 }
            half >= 0 -> { cut = half; skip = 2 }
            else -> return null
        }
        val sender = desc.substring(0, cut).trim()
        var body = desc.substring(cut + skip).trim()
        for (tail in arrayOf("Read。", "Read", "已读。", "已读")) {
            if (body.endsWith(tail)) { body = body.removeSuffix(tail).trim(); break }
        }
        body = trailingDots.replace(body, "").trim()
        tailTime.find(body)?.let { body = body.substring(0, it.range.first).trim() }
        body = trailingDots.replace(body, "").trim()
        if (sender.isEmpty() || body.isEmpty()) return null
        return sender to body
    }
}

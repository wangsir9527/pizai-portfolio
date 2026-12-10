package com.jev.probe.capture.ocr

import com.jev.probe.core.BubbleRect

object OcrRequestSignature {
    fun of(packageName: String, title: String?, rects: List<BubbleRect>): String =
        if (rects.isEmpty()) "$packageName|${title.orEmpty()}" else
            "$packageName|${title.orEmpty()}|" + rects.joinToString(";") {
                val r = it.rect
                "${r.left},${r.top},${r.right},${r.bottom},${it.side}"
            }
}

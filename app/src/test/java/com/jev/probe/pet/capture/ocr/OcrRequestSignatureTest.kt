package com.jev.probe.pet.capture.ocr

import android.graphics.Rect
import com.jev.probe.capture.ocr.OcrRequestSignature
import com.jev.probe.core.BubbleRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class OcrRequestSignatureTest {
    @Test fun empty_rect_signature_includes_package_and_title() {
        assertEquals("com.tencent.mm|小王", OcrRequestSignature.of("com.tencent.mm", "小王", emptyList()))
        assertNotEquals(
            OcrRequestSignature.of("com.tencent.mm", "小王", emptyList()),
            OcrRequestSignature.of("com.tencent.mobileqq", "小王", emptyList())
        )
    }

    @Test fun rect_signature_changes_with_package_side_position_and_order() {
        val first = BubbleRect(rect(1, 2, 3, 4), "me")
        val second = BubbleRect(rect(5, 6, 7, 8), "other")
        val baseline = OcrRequestSignature.of("com.tencent.mm", "小王", listOf(first, second))
        assertEquals("com.tencent.mm|小王|1,2,3,4,me;5,6,7,8,other", baseline)
        assertNotEquals(baseline, OcrRequestSignature.of("com.tencent.mobileqq", "小王", listOf(first, second)))
        assertNotEquals(baseline, OcrRequestSignature.of("com.tencent.mm", "小王", listOf(second, first)))
        assertNotEquals(baseline, OcrRequestSignature.of("com.tencent.mm", "小王", listOf(BubbleRect(rect(1, 2, 3, 4), "other"), second)))
    }

    private fun rect(leftValue: Int, topValue: Int, rightValue: Int, bottomValue: Int) = Rect().apply {
        left = leftValue
        top = topValue
        right = rightValue
        bottom = bottomValue
    }
}

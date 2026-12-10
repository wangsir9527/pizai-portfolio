package com.jev.probe.pet.capture.ocr

import com.jev.probe.capture.ocr.OcrTextGrouper
import com.jev.probe.capture.ocr.OcrTextLine
import com.jev.probe.core.Msg
import org.junit.Assert.assertEquals
import org.junit.Test

class OcrTextGrouperTest {
    @Test fun groups_by_gap_and_drops_pure_time() {
        val lines = listOf(
            OcrTextLine("10:32", 1, 11),
            OcrTextLine("第一行", 20, 30),
            OcrTextLine("继续", 32, 42),
            OcrTextLine("新气泡", 60, 70)
        )
        assertEquals(
            listOf(Msg("other", "第一行 继续"), Msg("other", "新气泡")),
            OcrTextGrouper.group(lines)
        )
    }

    @Test fun removes_read_state_and_tail_time_repeatedly() {
        assertEquals("收到", OcrTextGrouper.cleanBubble("收到 10:32 已读"))
    }
}

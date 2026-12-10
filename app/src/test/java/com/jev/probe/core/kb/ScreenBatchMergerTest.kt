package com.jev.probe.core.kb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenBatchMergerTest {
    private fun e(text: String) = LogEntry("other", text, 1L, "app")

    @Test
    fun equal_overlap_scroll_back_manual_and_300_trim_match_legacy_rules() {
        val equal = ScreenBatchMerger.plan(listOf(e("a")), listOf("other\u0000a"), listOf(e("a")), true)
        assertTrue(equal.append.isEmpty())
        assertEquals(null, equal.nextLastScreenKeys)

        val overlap = ScreenBatchMerger.plan(
            listOf(e("a"), e("b")),
            listOf("other\u0000a", "other\u0000b"),
            listOf(e("b"), e("c")),
            true
        )
        assertEquals(listOf("c"), overlap.append.map { it.text })
        assertEquals(listOf("other\u0000b", "other\u0000c"), overlap.nextLastScreenKeys)

        val scrollBack = ScreenBatchMerger.plan(
            listOf(e("a"), e("b")),
            listOf("other\u0000a", "other\u0000b"),
            listOf(e("older")),
            true
        )
        assertTrue(scrollBack.skippedScrollBack)
        assertTrue(scrollBack.append.isEmpty())
        assertEquals(null, scrollBack.nextLastScreenKeys)

        val manual = ScreenBatchMerger.plan(emptyList(), emptyList(), listOf(e("x"), e(" ")), false)
        assertEquals(listOf("x"), manual.append.map { it.text })
        assertEquals(null, manual.nextLastScreenKeys)

        val existing = (0 until 300).map { e("old-$it") }
        val trim = ScreenBatchMerger.plan(existing, emptyList(), listOf(e("new")), false)
        assertEquals(1, trim.trimHeadCount)
        assertFalse(trim.skippedScrollBack)
    }
}

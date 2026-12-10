package com.jev.probe.pet.core

import org.junit.Assert.*
import org.junit.Test

class SafeTextBoundaryTest {
    @Test fun `strict speech policy rejects controls bidi spoofing and malformed utf16`() {
        listOf(
            "line\u0001break",
            "rtl\u061Cmark",
            "rtl\u200Emark",
            "rtl\u202Emark",
            "rtl\u2066mark",
            "broken\uD800text",
            "broken\uDC00text"
        ).forEach { assertFalse(it, SafeTextBoundary.isSafe(it)) }
    }

    @Test fun `sanitizing removes dangerous unicode without harming emoji zwj or legal non bmp`() {
        val safe = "中文👩‍💻𠀀"
        assertTrue(SafeTextBoundary.isSafe(safe))
        assertEquals(safe, SafeTextBoundary.sanitizeAndTruncate(safe, 20))

        val cleaned = SafeTextBoundary.sanitizeAndTruncate(
            "a\u202Eb\uD800c\u0001d", 20)
        assertFalse(cleaned.contains('\u202E'))
        assertFalse(cleaned.contains('\uD800'))
        assertFalse(cleaned.any(Char::isISOControl))
        assertEquals("a b c d", cleaned)
    }

    @Test fun `truncation counts unicode code points rather than utf16 units`() {
        val value = "😀".repeat(81)
        val bounded = SafeTextBoundary.sanitizeAndTruncate(value, 80)
        assertEquals(80, bounded.codePointCount(0, bounded.length))
        assertTrue(SafeTextBoundary.isSafe(bounded))
    }
}

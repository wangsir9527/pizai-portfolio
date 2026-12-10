package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.SafeTextBoundary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PetBubblePresentationTest {
    @Test
    fun `parser bounded emoji text stays whole in bubble and accessibility description`() {
        val raw = "a".repeat(69) + "😀".repeat(11)

        assertEquals(80, raw.codePointCount(0, raw.length))

        val presentation = petBubblePresentation(raw)

        assertEquals(raw, presentation.displayText)
        assertEquals("皮崽：$raw", presentation.contentDescription)
        assertTrue(SafeTextBoundary.isWellFormed(presentation.displayText))
        assertTrue(SafeTextBoundary.isWellFormed(presentation.contentDescription))
    }
}

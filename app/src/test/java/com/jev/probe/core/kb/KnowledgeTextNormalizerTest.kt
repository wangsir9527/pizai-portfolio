package com.jev.probe.core.kb

import org.junit.Assert.assertEquals
import org.junit.Test

class KnowledgeTextNormalizerTest {
    @Test fun `display name strips invisible characters and trailing unread count`() {
        assertEquals("阿蓝", KnowledgeTextNormalizer.displayName(" \u200B阿蓝（ 12 ）\uFEFF "))
        assertEquals("Project", KnowledgeTextNormalizer.displayName("Project (3)"))
    }

    @Test fun `normalized matching text is trimmed lowercase and null safe`() {
        assertEquals("hello 世界", KnowledgeTextNormalizer.normalizeText(" \u200DHeLLo 世界 \uFEFF"))
        assertEquals("contact", KnowledgeTextNormalizer.normalizeName(" CONTACT (9) "))
        assertEquals("", KnowledgeTextNormalizer.normalizeText(null))
        assertEquals("", KnowledgeTextNormalizer.normalizeName(null))
    }
}

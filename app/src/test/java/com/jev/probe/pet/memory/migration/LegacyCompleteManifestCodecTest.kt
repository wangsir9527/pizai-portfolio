package com.jev.probe.pet.memory.migration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyCompleteManifestCodecTest {
    @Test
    fun completion_accepts_twenty_thousand_and_two_entries_but_rejects_one_more() {
        val boundary = completeJson(20_002)
        val decoded = LegacyCompleteManifestCodec.decode(boundary.toByteArray(), boundary.length)

        assertEquals(20_002, decoded?.entries?.size)
        assertTrue(decoded!!.entries.first().relativePath.startsWith("logs/contact-"))

        val overflow = completeJson(20_003)
        assertNull(LegacyCompleteManifestCodec.decode(overflow.toByteArray(), overflow.length))
    }

    private fun completeJson(entryCount: Int): String = buildString(entryCount * 140) {
        append("{\"formatVersion\":1,\"manifestHash\":\"")
        append("0".repeat(64))
        append("\",\"entries\":[")
        repeat(entryCount) { index ->
            if (index > 0) append(',')
            append("{\"relativePath\":\"logs/contact-")
            append(index)
            append(".json\",\"size\":0,\"sha256\":\"")
            append("0".repeat(64))
            append("\"}")
        }
        append("]}")
    }
}

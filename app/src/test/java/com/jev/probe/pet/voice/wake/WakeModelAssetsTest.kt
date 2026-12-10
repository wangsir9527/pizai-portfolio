package com.jev.probe.pet.voice.wake

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeModelAssetsTest {
    private val abcHash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val tokens = "<blk> 0\np 16\ní 61\nz 62\nǎi 147\n"

    @Test fun `validated bytes are accepted before loading native`() {
        assertTrue(verifyWakeArtifact("abc".byteInputStream(), 3, abcHash))
    }

    @Test fun `same length modified asset is rejected`() {
        assertFalse(verifyWakeArtifact("abd".byteInputStream(), 3, abcHash))
    }

    @Test fun `truncated and oversized assets are rejected`() {
        assertFalse(verifyWakeArtifact("ab".byteInputStream(), 3, abcHash))
        assertFalse(verifyWakeArtifact("abcd".byteInputStream(), 3, abcHash))
    }

    @Test fun `single Pizai keyword is accepted using all four tone tokens`() {
        assertTrue(verifyWakeKeywords(tokens, "p í z ǎi @皮崽\n"))
    }

    @Test fun `unknown token or extra wake phrase cannot silently load`() {
        assertFalse(verifyWakeKeywords(tokens.replace("ǎi 147\n", ""), "p í z ǎi @皮崽\n"))
        assertFalse(verifyWakeKeywords(tokens, "p í z ǎi @皮崽\np í @皮\n"))
        assertFalse(verifyWakeKeywords(tokens, "p í z ǎi\n"))
    }
}

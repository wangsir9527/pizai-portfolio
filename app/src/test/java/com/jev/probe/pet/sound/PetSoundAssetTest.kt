package com.jev.probe.pet.sound

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class PetSoundAssetTest {
    private data class Clip(val name: String, val duration: Double, val hash: String, val source: String)
    private val clips = listOf(
        Clip("greeting", 0.38, "f143f1319ac81cf5b7ba06b6998355df49abc94048313f51695861d8c0244f6f", "845517-hq.mp3"),
        Clip("affection", 1.01, "550aa861d3f6bb35aa81715ad61a2f0509926059976380e5efe50baf85e9b73c", "412017-hq.mp3"),
        Clip("protest", 0.68, "2d4d1cb07737ea5c81982cd1d8548cf9c4c7d36effa900cb3b41066940281d40", "845517-hq.mp3")
    )
    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    @Test fun runtimeContainsThreeDistinctLicensedMonoVorbisClips() {
        val hashes = mutableSetOf<String>()
        for (clip in clips) {
            val raw = File("src/main/res/raw/pet_meow_${clip.name}.ogg")
            assertTrue("Missing runtime recording: ${clip.name}", raw.isFile)
            val bytes = raw.readBytes()
            assertEquals(clip.hash, hash(bytes)); hashes += hash(bytes)
            assertArrayEquals(File("../art/pizai-meow-v1/clips/${raw.name}").readBytes(), bytes)
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var offset = 0; var lastGranule = 0L; var identification: ByteArray? = null
            while (offset < bytes.size) {
                assertEquals("OggS", String(bytes, offset, 4, Charsets.US_ASCII))
                assertEquals(0, bytes[offset + 4].toInt())
                val segments = bytes[offset + 26].toInt() and 255
                val body = offset + 27 + segments
                val size = (0 until segments).sumOf { bytes[offset + 27 + it].toInt() and 255 }
                if (offset == 0) identification = bytes.copyOfRange(body, body + size)
                lastGranule = maxOf(lastGranule, buffer.getLong(offset + 6))
                offset = body + size
            }
            val packet = requireNotNull(identification)
            assertEquals(1, packet[0].toInt()); assertEquals("vorbis", String(packet, 1, 6, Charsets.US_ASCII))
            assertEquals(1, packet[11].toInt())
            val sampleRate = ByteBuffer.wrap(packet).order(ByteOrder.LITTLE_ENDIAN).getInt(12)
            assertEquals(44100, sampleRate)
            val seconds = lastGranule.toDouble() / sampleRate
            assertTrue(seconds in 0.3..1.2); assertEquals(clip.duration, seconds, 0.001)
            assertTrue(File("../art/pizai-meow-v1/sources/${clip.source}").isFile)
        }
        assertEquals(3, hashes.size)
    }
    @Test fun originalSourcesArePreservedForLicenseAndProcessingTraceability() {
        assertEquals("83376130d41400aed17ee0a07cc4b1801eefaf6fd1a092749733b7b2f3e7d97b", hash(File("../art/pizai-meow-v1/sources/845517-hq.mp3").readBytes()))
        assertEquals("f03862bbf71599e324b4091381acb34915f38fb459f0a3ae62413bd05c6ee4b5", hash(File("../art/pizai-meow-v1/sources/412017-hq.mp3").readBytes()))
    }
}

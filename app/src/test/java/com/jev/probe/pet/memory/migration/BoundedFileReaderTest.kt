package com.jev.probe.pet.memory.migration

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

class BoundedFileReaderTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun sparse_file_larger_than_limit_is_rejected_before_stream_open() {
        val path = temporaryFolder.newFile("sparse.json").toPath()
        FileChannel.open(path, StandardOpenOption.WRITE).use { channel ->
            channel.position(8)
            channel.write(ByteBuffer.wrap(byteArrayOf('x'.code.toByte())))
        }
        val reader = BoundedFileReader(streamOpener = {
            throw AssertionError("oversized file must be rejected before opening")
        })

        assertFailure(BoundedFileReadFailure.LIMIT_EXCEEDED) {
            reader.read(path, maxBytes = 8)
        }
        assertEquals(9L, path.toFile().length())
    }

    @Test
    fun stream_growth_past_limit_is_rejected_after_reading_at_most_limit() {
        val path = temporaryFolder.newFile("growing-past-limit.json").toPath()
        val reader = BoundedFileReader(
            sizeProvider = { 2L },
            streamOpener = { ByteArrayInputStream("abcd".toByteArray()) }
        )

        assertFailure(BoundedFileReadFailure.LIMIT_EXCEEDED) {
            reader.read(path, maxBytes = 3)
        }
    }

    @Test
    fun growth_or_truncation_during_read_is_rejected_as_size_change() {
        val path = temporaryFolder.newFile("changing.json").toPath()
        listOf("abc", "a").forEach { actual ->
            val reader = BoundedFileReader(
                sizeProvider = { 2L },
                streamOpener = { ByteArrayInputStream(actual.toByteArray()) }
            )

            assertFailure(BoundedFileReadFailure.SIZE_CHANGED) {
                reader.read(path, maxBytes = 3, expectedSize = 2L)
            }
        }
    }

    @Test
    fun expected_manifest_size_is_checked_before_open_and_after_streaming() {
        val path = temporaryFolder.newFile("manifest-size.json").toPath()
        val preflightMismatch = BoundedFileReader(
            sizeProvider = { 3L },
            streamOpener = { throw AssertionError("manifest mismatch must fail before opening") }
        )
        assertFailure(BoundedFileReadFailure.SIZE_CHANGED) {
            preflightMismatch.read(path, maxBytes = 3, expectedSize = 2L)
        }

        val exact = BoundedFileReader(
            sizeProvider = { 3L },
            streamOpener = { ByteArrayInputStream("abc".toByteArray()) }
        )
        assertArrayEquals(
            "abc".toByteArray(),
            exact.read(path, maxBytes = 3, expectedSize = 3L)
        )
    }

    private fun assertFailure(
        expected: BoundedFileReadFailure,
        block: () -> Unit
    ) {
        try {
            block()
            fail("expected bounded read failure: $expected")
        } catch (failure: BoundedFileReadException) {
            assertEquals(expected, failure.reason)
        }
    }
}

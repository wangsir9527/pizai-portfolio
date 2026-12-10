package com.jev.probe.pet.memory.migration

import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path

internal enum class BoundedFileReadFailure { LIMIT_EXCEEDED, SIZE_CHANGED }

internal class BoundedFileReadException(val reason: BoundedFileReadFailure) :
    IOException("Bounded file read failure: $reason")

/** Reads through a hard byte ceiling and rejects size changes observed around the stream read. */
internal class BoundedFileReader(
    private val sizeProvider: (Path) -> Long = { Files.size(it) },
    private val streamOpener: (Path) -> InputStream = { Files.newInputStream(it) }
) {
    fun read(path: Path, maxBytes: Int, expectedSize: Long? = null): ByteArray {
        if (maxBytes < 0) throw BoundedFileReadException(BoundedFileReadFailure.LIMIT_EXCEEDED)
        val sizeBeforeOpen = sizeProvider(path)
        if (sizeBeforeOpen < 0 || expectedSize != null && sizeBeforeOpen != expectedSize) {
            throw BoundedFileReadException(BoundedFileReadFailure.SIZE_CHANGED)
        }
        if (sizeBeforeOpen > maxBytes.toLong()) {
            throw BoundedFileReadException(BoundedFileReadFailure.LIMIT_EXCEEDED)
        }

        val accumulator = BoundedByteAccumulator(maxBytes, sizeBeforeOpen.toInt())
        streamOpener(path).use { input ->
            val chunk = ByteArray(minOf(DEFAULT_BUFFER_SIZE, maxBytes))
            while (accumulator.size < maxBytes) {
                val read = input.read(chunk, 0, minOf(chunk.size, maxBytes - accumulator.size))
                if (read < 0) break
                if (read == 0) {
                    val byte = input.read()
                    if (byte < 0) break
                    accumulator.append(byte.toByte())
                } else {
                    accumulator.append(chunk, read)
                }
            }
            if (input.read() >= 0) {
                throw BoundedFileReadException(BoundedFileReadFailure.LIMIT_EXCEEDED)
            }
        }

        val bytes = accumulator.toByteArray()
        if (bytes.size.toLong() != sizeBeforeOpen || expectedSize != null && bytes.size.toLong() != expectedSize) {
            throw BoundedFileReadException(BoundedFileReadFailure.SIZE_CHANGED)
        }
        return bytes
    }

    private class BoundedByteAccumulator(
        private val maxBytes: Int,
        initialCapacity: Int
    ) {
        private var bytes = ByteArray(initialCapacity)
        var size: Int = 0
            private set

        fun append(value: Byte) {
            ensureCapacity(size + 1)
            bytes[size++] = value
        }

        fun append(source: ByteArray, count: Int) {
            ensureCapacity(size + count)
            source.copyInto(bytes, destinationOffset = size, endIndex = count)
            size += count
        }

        fun toByteArray(): ByteArray = if (size == bytes.size) bytes else bytes.copyOf(size)

        private fun ensureCapacity(required: Int) {
            if (required <= bytes.size) return
            if (required > maxBytes) throw BoundedFileReadException(BoundedFileReadFailure.LIMIT_EXCEEDED)
            val doubled = if (bytes.isEmpty()) 1 else bytes.size.toLong() * 2
            val capacity = maxOf(required.toLong(), doubled).coerceAtMost(maxBytes.toLong()).toInt()
            bytes = bytes.copyOf(capacity)
        }
    }
}

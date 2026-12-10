package com.jev.probe.pet.overlay

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.util.zip.InflaterInputStream
import kotlin.math.abs

/** Minimal RGBA PNG reader shared by the pinned-file and fixed-envelope contract tests. */
internal object PngTestReader {
    data class Result(val width: Int, val height: Int, val cornerAlpha: List<Int>,
        val alphaBounds: SourceEnvelope)

    fun read(bytes: ByteArray): Result {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        val signature = ByteArray(8).also(input::readFully)
        require(signature.contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)))
        var width = 0
        var height = 0
        val compressed = ByteArrayOutputStream()
        while (input.available() > 0) {
            val length = input.readInt()
            val type = ByteArray(4).also(input::readFully).toString(Charsets.US_ASCII)
            val data = ByteArray(length).also(input::readFully)
            input.readInt() // SHA-256 test pins the complete source, including CRC.
            when (type) {
                "IHDR" -> {
                    val header = DataInputStream(ByteArrayInputStream(data))
                    width = header.readInt()
                    height = header.readInt()
                    require(data[8].toInt() == 8 && data[9].toInt() == 6 && data[12].toInt() == 0)
                }
                "IDAT" -> compressed.write(data)
                "IEND" -> break
            }
        }
        require(width > 0 && height > 0)
        val pixels = InflaterInputStream(ByteArrayInputStream(compressed.toByteArray())).readBytes()
        val stride = width * 4
        require(pixels.size == height * (stride + 1))
        var previous = ByteArray(stride)
        var offset = 0
        val corners = mutableListOf<Int>()
        var leftBound = width; var topBound = height; var rightBound = 0; var bottomBound = 0
        repeat(height) { y ->
            val filter = pixels[offset++].toInt() and 0xff
            val row = ByteArray(stride)
            repeat(stride) { i ->
                val raw = pixels[offset++].toInt() and 0xff
                val left = if (i >= 4) row[i - 4].toInt() and 0xff else 0
                val above = previous[i].toInt() and 0xff
                val upperLeft = if (i >= 4) previous[i - 4].toInt() and 0xff else 0
                val predictor = when (filter) {
                    0 -> 0
                    1 -> left
                    2 -> above
                    3 -> (left + above) / 2
                    4 -> {
                        val p = left + above - upperLeft
                        listOf(left, above, upperLeft).minBy { abs(p - it) }
                    }
                    else -> error("Unsupported PNG filter $filter")
                }
                row[i] = (raw + predictor).toByte()
            }
            for (x in 0 until width) if ((row[x * 4 + 3].toInt() and 0xff) != 0) {
                leftBound = minOf(leftBound, x); topBound = minOf(topBound, y)
                rightBound = maxOf(rightBound, x + 1); bottomBound = maxOf(bottomBound, y + 1)
            }
            if (y == 0 || y == height - 1) {
                corners += row[3].toInt() and 0xff
                corners += row[stride - 1].toInt() and 0xff
            }
            previous = row
        }
        return Result(width, height, corners,
            SourceEnvelope(leftBound, topBound, rightBound, bottomBound))
    }
}

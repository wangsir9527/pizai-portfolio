package com.jev.probe.pet.voice.wake

import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.OnlineStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Native capability only: public fixture or silence, never AudioRecord or microphone permission. */
class SherpaWakeBundledAssetsTest {
    @Test fun productionKeywordConsumesSilenceWithoutFalseWake() {
        val assets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        WakeModelAssets.verify(assets)
        val engine = KeywordSpotter(assets, sherpaWakeConfig())
        try {
            val stream = engine.createStream()
            try {
                val hits = mutableSetOf<String>()
                repeat(80) { stream.acceptWaveform(FloatArray(512), 16000); drain(engine, stream, hits) }
                stream.inputFinished()
                drain(engine, stream, hits)
                assertTrue("Silence must not produce a wake", hits.isEmpty())
            } finally { stream.release() }
        } finally { engine.release() }
    }

    @Test fun bundledInt8ModelDetectsDocumentedKeywordsInPublicFixture() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val assets = instrumentation.targetContext.assets
        WakeModelAssets.verify(assets)
        val wav = instrumentation.context.assets.open("voice/kws/fixture-3.wav").use { it.readBytes() }
        assertTrue(verifyWakeArtifact(wav.inputStream(), 257006,
            "710e79fb3450042be50bb2f6432a2a549b53577aea041a577e53a926fcabb614"))
        val samples = pcm16Mono16k(wav)
        val engine = KeywordSpotter(assets, sherpaWakeConfig())
        try {
            // Test-only phrases from the upstream fixture; production still has only @皮崽.
            val stream = engine.createStream("w én s ēn t è k ǎ s uǒ @文森特卡索\nf ǎ g uó @法国")
            try {
                val hits = mutableSetOf<String>()
                var offset = 0
                while (offset < samples.size) {
                    val end = minOf(samples.size, offset + 512)
                    stream.acceptWaveform(samples.copyOfRange(offset, end), 16000)
                    drain(engine, stream, hits)
                    offset = end
                }
                stream.acceptWaveform(FloatArray(12800), 16000)
                stream.inputFinished()
                drain(engine, stream, hits)
                assertTrue("Documented fixture name was not detected", "文森特卡索" in hits)
                assertTrue("Documented fixture country was not detected", "法国" in hits)
            } finally { stream.release() }
        } finally { engine.release() }
    }

    private fun drain(engine: KeywordSpotter, stream: OnlineStream, hits: MutableSet<String>) {
        while (engine.isReady(stream)) {
            engine.decode(stream)
            val keyword = engine.getResult(stream).keyword
            if (keyword.isNotEmpty()) { hits.add(keyword); engine.reset(stream) }
        }
    }

    private fun pcm16Mono16k(wav: ByteArray): FloatArray {
        require(wav.size >= 12 && String(wav, 0, 4, Charsets.US_ASCII) == "RIFF" && String(wav, 8, 4, Charsets.US_ASCII) == "WAVE")
        val bytes = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var checkedFormat = false
        while (offset + 8 <= wav.size) {
            val chunk = String(wav, offset, 4, Charsets.US_ASCII)
            val size = bytes.getInt(offset + 4)
            require(size >= 0 && offset.toLong() + 8 + size <= wav.size)
            val data = offset + 8
            if (chunk == "fmt ") {
                require(size >= 16)
                assertEquals(1, bytes.getShort(data).toInt())
                assertEquals(1, bytes.getShort(data + 2).toInt())
                assertEquals(16000, bytes.getInt(data + 4))
                assertEquals(16, bytes.getShort(data + 14).toInt())
                checkedFormat = true
            }
            if (chunk == "data") {
                require(checkedFormat && size % 2 == 0)
                return FloatArray(size / 2) { bytes.getShort(data + it * 2) / 32768f }
            }
            offset = data + size + (size and 1)
        }
        error("Public fixture has no PCM data")
    }
}

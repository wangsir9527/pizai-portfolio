package com.jev.probe.pet.voice

import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import org.junit.Assert.assertTrue
import org.junit.Test

/** Decodes a public upstream fixture; this test never opens the microphone. */
class SherpaBundledModelTest {
    @Test fun bundledChineseModelDecodesPublicFixture() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val recognizer = OnlineRecognizer(instrumentation.targetContext.assets, sherpaVoiceConfig())
        val stream = recognizer.createStream()
        try {
            val wav = instrumentation.context.assets.open("voice/fixture-0.wav").use { it.readBytes() }
            // The upstream fixture is RIFF PCM16 mono 16 kHz. Find data rather than assuming a 44-byte header.
            var offset = 12
            var dataOffset = -1
            var dataLength = 0
            while (offset + 8 <= wav.size) {
                val chunk = String(wav, offset, 4, Charsets.US_ASCII)
                val size = (0..3).sumOf { (wav[offset + 4 + it].toInt() and 255) shl (it * 8) }
                if (chunk == "data") { dataOffset = offset + 8; dataLength = size; break }
                offset += 8 + size + (size and 1)
            }
            check(dataOffset >= 0 && dataOffset + dataLength <= wav.size)
            val samples = FloatArray(dataLength / 2) { index ->
                val pos = dataOffset + index * 2
                ((wav[pos].toInt() and 255) or (wav[pos + 1].toInt() shl 8)).toShort() / 32768f
            }
            stream.acceptWaveform(samples, 16000)
            // Match upstream CLI's 0.8 s tail so the encoder can process the final chunk.
            stream.acceptWaveform(FloatArray(12800), 16000)
            stream.inputFinished()
            while (recognizer.isReady(stream)) recognizer.decode(stream)
            val text = recognizer.getResult(stream).text
            assertTrue("Public fixture's opening phrase was not recognized: $text", text.contains("昨天是"))
            assertTrue("Public fixture's weekday was not recognized: $text", text.contains("星期三"))
        } finally {
            stream.release()
            recognizer.release()
        }
    }
}

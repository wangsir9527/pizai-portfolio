package com.jev.probe.pet.voice.wake

import android.Manifest
import android.content.Context
import com.jev.probe.pet.voice.VoiceCaptureGate
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SherpaWakeDetectorTest {
    @Test fun `hit is observed before a later decode can overwrite it`() {
        val stream = TestStream(listOf("", "皮崽", ""))
        assertTrue(decodeWakeKeyword(stream))
        assertEquals(2, stream.decoded)
        assertTrue(stream.reset)
    }

    @Test fun `unrelated result cannot wake Pizai`() {
        assertFalse(decodeWakeKeyword(TestStream(listOf("其他"))))
    }

    @Test fun `other recording prevents wake capture even if own input is not silenced`() {
        assertEquals(WakeCaptureState.UNAVAILABLE, wakeCaptureState(41,
            listOf(WakeRecordingMetadata(41, false), WakeRecordingMetadata(42, false))))
        assertEquals(WakeCaptureState.UNAVAILABLE, wakeCaptureState(41,
            listOf(WakeRecordingMetadata(42, true))))
    }

    @Test fun `own anonymous session is recognized but absent initial configuration is starting`() {
        assertEquals(WakeCaptureState.ACTIVE, wakeCaptureState(41, listOf(WakeRecordingMetadata(41, false))))
        assertEquals(WakeCaptureState.STARTING, wakeCaptureState(41, emptyList()))
        assertEquals(WakeCaptureState.UNAVAILABLE, wakeCaptureState(41, listOf(WakeRecordingMetadata(41, true))))
        assertEquals(WakeCaptureState.UNAVAILABLE, wakeCaptureState(41,
            listOf(WakeRecordingMetadata(41, false), WakeRecordingMetadata(41, false))))
    }

    @Test fun `missing microphone permission rejects prepare before model validation`() = runBlocking {
        val detector = SherpaWakeDetector(app(), verifyAssets = { fail("No asset or native work before permission") }, captureGate = VoiceCaptureGate())
        try {
            val error = runCatching { detector.prepare() }.exceptionOrNull()
            assertTrue(error is WakeException)
            assertEquals(WakeProblem.PERMISSION, (error as WakeException).problem)
        } finally { detector.close() }
    }

    @Test fun `bad assets reject prepare before creating native engine`() = runBlocking {
        val context = permittedApp()
        val detector = SherpaWakeDetector(context,
            verifyAssets = { throw WakeException(WakeProblem.MODEL) },
            createEngine = { fail("Native must not see bad assets"); error("unreachable") }, captureGate = VoiceCaptureGate())
        try {
            val error = runCatching { detector.prepare() }.exceptionOrNull()
            assertTrue(error is WakeException)
            assertEquals(WakeProblem.MODEL, (error as WakeException).problem)
        } finally { detector.close() }
    }

    @Test fun `await returns a hit only after microphone and stream are released`() = runBlocking {
        val order = CopyOnWriteArrayList<String>()
        val engine = TestEngine(TestStream(listOf("皮崽"), order), order)
        val audio = TestAudio(order)
        val detector = detector(engine, audio)
        try {
            detector.prepare()
            detector.awaitWake { order.add("listening") }
            assertEquals(listOf("listening", "audio-stop", "audio-release", "stream-release"), order)
        } finally { detector.close() }
    }

    @Test fun `silenced capture fails closed before listening callback`() = runBlocking {
        val audio = TestAudio(unavailable = true)
        val detector = detector(TestEngine(TestStream(emptyList())), audio)
        try {
            detector.prepare()
            val error = runCatching { detector.awaitWake { fail("Silenced input is not listening") } }.exceptionOrNull()
            assertTrue(error is WakeException)
            assertEquals(WakeProblem.AUDIO_BUSY, (error as WakeException).problem)
            assertTrue(audio.released)
        } finally { detector.close() }
    }

    @Test fun `contention observed during final decode rejects the hit after complete cleanup`() = runBlocking {
        val order = CopyOnWriteArrayList<String>()
        val audio = TestAudio(order)
        val stream = TestStream(listOf("皮崽"), order, onDecode = { audio.unavailable = true })
        val gate = VoiceCaptureGate()
        val detector = detector(TestEngine(stream, order), audio, gate)
        try {
            detector.prepare()
            val error = runCatching { detector.awaitWake { order.add("listening") } }.exceptionOrNull()
            assertTrue("An already-observed contender must not produce a wake", error is WakeException)
            assertEquals(WakeProblem.AUDIO_BUSY, (error as WakeException).problem)
            assertEquals(listOf("listening", "audio-stop", "audio-release", "stream-release"), order)
            assertTrue(audio.released)
            assertTrue(detector.captureReleased())
            assertTrue(gate.isSafe)
        } finally { detector.close() }
    }

    @Test fun `short absent configuration is allowed to become active before listening`() = runBlocking {
        val audio = TestAudio(startingPolls = 2)
        val detector = detector(TestEngine(TestStream(listOf("皮崽"))), audio)
        try {
            detector.prepare()
            var listening = false
            detector.awaitWake {
                assertTrue("Configuration was not ready", audio.stateCalls > 2)
                listening = true
            }
            assertTrue(listening)
            assertTrue(detector.captureReleased())
        } finally { detector.close() }
    }

    @Test fun `configuration that never becomes available fails without publishing listening`() = runBlocking {
        val audio = TestAudio(startingPolls = Int.MAX_VALUE)
        val detector = detector(TestEngine(TestStream(emptyList())), audio)
        try {
            detector.prepare()
            val error = runCatching { detector.awaitWake { fail("Unconfirmed input is not listening") } }.exceptionOrNull()
            assertTrue(error is WakeException)
            assertEquals(WakeProblem.AUDIO_BUSY, (error as WakeException).problem)
            assertTrue(audio.released)
        } finally { detector.close() }
    }

    @Test fun `audio release failure blocks hit and the shared capture gate`() = runBlocking {
        val gate = VoiceCaptureGate()
        val order = CopyOnWriteArrayList<String>()
        val detector = detector(TestEngine(TestStream(listOf("皮崽"), order), order), TestAudio(order, releaseFails = true), gate)
        try {
            detector.prepare()
            val error = runCatching { detector.awaitWake {} }.exceptionOrNull()
            assertTrue(error is WakeException)
            assertEquals(WakeProblem.AUDIO_BUSY, (error as WakeException).problem)
            assertFalse(detector.captureReleased())
            assertFalse(gate.isSafe)
            assertTrue(order.contains("stream-release"))
        } finally { detector.close() }
    }

    @Test fun `stream release failure blocks hit and never destroys its engine`() = runBlocking {
        val gate = VoiceCaptureGate()
        val engine = TestEngine(TestStream(listOf("皮崽"), releaseFails = true))
        val detector = detector(engine, TestAudio(), gate)
        try {
            detector.prepare()
            val error = runCatching { detector.awaitWake {} }.exceptionOrNull()
            assertTrue(error is WakeException)
            assertEquals(WakeProblem.MODEL, (error as WakeException).problem)
            assertFalse(detector.captureReleased())
            assertFalse(gate.isSafe)
        } finally { detector.close() }
        assertFalse(engine.released.await(100, TimeUnit.MILLISECONDS))
    }

    @Test fun `caller cancellation interrupts read and failed release poisons gate before join`() = runBlocking {
        withTimeout(5000) {
            // async must be a direct child of the supervisor: cleanup failure is deliberately typed,
            // and must not cancel the test before the failed-release barrier can be inspected.
            supervisorScope {
                val gate = VoiceCaptureGate()
                val audio = TestAudio(block = true, releaseFails = true)
                val detector = detector(TestEngine(TestStream(emptyList())), audio, gate)
                try {
                    detector.prepare()
                    val awaiting = async(Dispatchers.Default) { detector.awaitWake {} }
                    assertTrue(audio.readStarted.await(1000, TimeUnit.MILLISECONDS))
                    awaiting.cancel()
                    assertTrue("Caller cancellation did not stop blocking read", audio.stopped.await(1000, TimeUnit.MILLISECONDS))
                    awaiting.join()
                    assertTrue(awaiting.isCancelled)
                    assertFalse(gate.isSafe)
                    assertFalse(detector.captureReleased())
                    assertEquals(0L, audio.stopped.count)
                } finally { detector.close() }
            }
        }
    }

    @Test fun `stop interrupts blocking read and cancellation releases capture`() = runBlocking {
        withTimeout(5000) {
            val audio = TestAudio(block = true)
            val detector = detector(TestEngine(TestStream(emptyList())), audio)
            try {
                detector.prepare()
                val awaiting = async(Dispatchers.Default) { detector.awaitWake {} }
                assertTrue("Audio read did not start", audio.readStarted.await(1000, TimeUnit.MILLISECONDS))
                detector.stop()
                detector.stop()
                awaiting.join()
                assertTrue(awaiting.isCancelled)
                assertTrue(audio.released)
            } finally { detector.close() }
        }
    }

    @Test fun `close releases native once after recording and stream cleanup`() = runBlocking {
        withTimeout(5000) {
            val order = CopyOnWriteArrayList<String>()
            val engine = TestEngine(TestStream(emptyList(), order), order)
            val audio = TestAudio(order, block = true)
            val detector = detector(engine, audio)
            try {
                detector.prepare()
                val awaiting = async(Dispatchers.Default) { detector.awaitWake {} }
                assertTrue("Audio read did not start", audio.readStarted.await(1000, TimeUnit.MILLISECONDS))
                detector.close()
                detector.close()
                awaiting.join()
                assertTrue(awaiting.isCancelled)
                assertTrue(engine.released.await(1000, TimeUnit.MILLISECONDS))
                assertEquals(1, order.count { it == "engine-release" })
                assertTrue(order.indexOf("engine-release") > order.indexOf("stream-release"))
                assertTrue(order.indexOf("engine-release") > order.indexOf("audio-release"))
            } finally { detector.close() }
        }
    }

    private fun app(): Context = RuntimeEnvironment.getApplication()
    private fun permittedApp(): Context = app().also { shadowOf(it as android.app.Application).grantPermissions(Manifest.permission.RECORD_AUDIO) }
    private fun detector(engine: TestEngine, audio: TestAudio, gate: VoiceCaptureGate = VoiceCaptureGate()) =
        SherpaWakeDetector(permittedApp(), {}, { engine }, { audio }, gate)

    private class TestStream(private val results: List<String>, private val order: MutableList<String> = mutableListOf(),
        private val releaseFails: Boolean = false, private val onDecode: () -> Unit = {}) : WakeKeywordStream {
        var decoded = 0
        var reset = false
        override fun accept(samples: FloatArray) = Unit
        override fun isReady() = decoded < results.size
        override fun decode() { decoded++; onDecode() }
        override fun keyword() = results[decoded - 1]
        override fun reset() { reset = true }
        override fun release() { order.add("stream-release"); if (releaseFails) throw IllegalStateException("Synthetic release failure") }
    }

    private class TestEngine(private val stream: TestStream, private val order: MutableList<String> = mutableListOf()) : WakeKeywordEngine {
        val released = CountDownLatch(1)
        override fun createStream() = stream
        override fun release() { order.add("engine-release"); released.countDown() }
    }

    private class TestAudio(private val order: MutableList<String> = mutableListOf(), private val block: Boolean = false,
        var unavailable: Boolean = false, private val startingPolls: Int = 0, private val releaseFails: Boolean = false) : WakeAudioInput {
        val readStarted = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        private val unblock = CountDownLatch(1)
        var stateCalls = 0
        var released = false
        override fun start() = Unit
        override fun state(): WakeCaptureState {
            stateCalls++
            return when { unavailable -> WakeCaptureState.UNAVAILABLE; stateCalls <= startingPolls -> WakeCaptureState.STARTING; else -> WakeCaptureState.ACTIVE }
        }
        override fun read(pcm: ShortArray): Int {
            readStarted.countDown()
            if (block) { unblock.await(3, TimeUnit.SECONDS); return 0 }
            pcm[0] = 1
            return 1
        }
        override fun stop() { order.add("audio-stop"); stopped.countDown(); unblock.countDown() }
        override fun release() { order.add("audio-release"); if (releaseFails) throw IllegalStateException("Synthetic release failure"); released = true }
    }
}

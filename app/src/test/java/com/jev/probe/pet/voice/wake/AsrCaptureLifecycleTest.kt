package com.jev.probe.pet.voice.wake

import android.Manifest
import android.content.Context
import com.jev.probe.pet.voice.AsrAudioInput
import com.jev.probe.pet.voice.AsrCaptureDependencies
import com.jev.probe.pet.voice.AsrFocus
import com.jev.probe.pet.voice.AsrNativeEngine
import com.jev.probe.pet.voice.AsrNativeStream
import com.jev.probe.pet.voice.SherpaVoiceRecognizer
import com.jev.probe.pet.voice.VoiceCaptureGate
import com.jev.probe.pet.voice.VoiceException
import com.jev.probe.pet.voice.VoiceProblem
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The recognizer/gate/worker are real; only JNI, physical capture and focus are replaced. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AsrCaptureLifecycleTest {
    @Before fun mainDispatcher() { Dispatchers.setMain(Dispatchers.Unconfined) }
    @After fun restoreMain() { Dispatchers.resetMain() }

    @Test fun `caller cancellation stops read but queued real listen waits through every release`() = runBlocking {
        withTimeout(5000) {
            supervisorScope {
                val gate = VoiceCaptureGate()
                val first = Rig(gate, blockRead = true, holdRelease = true, holdStreamRelease = true)
                val second = Rig(gate)
                try {
                    first.recognizer.prepare(); second.recognizer.prepare()
                    val listening = async(Dispatchers.Default) { first.recognizer.listen { _, _ -> } }
                    assertTrue("First input did not begin reading", first.audio.readEntered.await(1000, TimeUnit.MILLISECONDS))
                    listening.cancel()
                    assertTrue("Cancellation did not interrupt the read", first.audio.stopped.await(1000, TimeUnit.MILLISECONDS))
                    assertTrue(first.audio.releaseEntered.await(1000, TimeUnit.MILLISECONDS))
                    val queued = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                        second.recognizer.listen { _, _ -> }
                    }
                    delay(50)
                    assertEquals("New input started before old release completed", 0, second.audio.starts.get())
                    assertFalse(queued.isCompleted)
                    assertFalse(listening.isCompleted)
                    first.audio.allowRelease.countDown()
                    assertTrue(first.stream.releaseEntered.await(1000, TimeUnit.MILLISECONDS))
                    delay(50)
                    assertEquals("New input started before old stream release completed", 0, second.audio.starts.get())
                    assertFalse(queued.isCompleted)
                    assertFalse(listening.isCompleted)
                    first.stream.allowRelease.countDown()
                    listening.join()
                    assertEquals("本地结果", queued.await())
                    assertTrue(gate.isSafe)
                    assertTrue(first.order.contains("stream-release"))
                    assertTrue(first.order.contains("focus-release"))
                } finally { first.finish(); second.finish() }
            }
        }
    }

    @Test fun `audio release failure still releases stream and rejects the queued real listen`() = runBlocking {
        withTimeout(5000) {
            val gate = VoiceCaptureGate()
            val first = Rig(gate, holdRelease = true, audioReleaseFails = true)
            val second = Rig(gate)
            try {
                first.recognizer.prepare(); second.recognizer.prepare()
                val listening = async(Dispatchers.Default) { runCatching { first.recognizer.listen { _, _ -> } }.exceptionOrNull() }
                assertTrue(first.audio.releaseEntered.await(1000, TimeUnit.MILLISECONDS))
                val queued = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    runCatching { second.recognizer.listen { _, _ -> } }.exceptionOrNull()
                }
                delay(50)
                assertFalse(queued.isCompleted)
                assertEquals(0, second.audio.starts.get())
                first.audio.allowRelease.countDown()
                assertBusy(listening.await())
                assertBusy(queued.await())
                assertFalse(gate.isSafe)
                assertEquals(0, second.audio.starts.get())
                assertEquals(1, first.order.count { it == "stream-release" })
                assertTrue(first.order.contains("focus-release"))
            } finally { first.finish(); second.finish() }
        }
    }

    @Test fun `failed stream delete poisons capture and close never deletes its engine`() = runBlocking {
        val gate = VoiceCaptureGate()
        val rig = Rig(gate, streamReleaseFails = true)
        try {
            rig.recognizer.prepare()
            assertBusy(runCatching { rig.recognizer.listen { _, _ -> } }.exceptionOrNull())
            assertFalse(gate.isSafe)
            assertEquals(1, rig.order.count { it == "audio-release" })
            assertTrue(rig.order.contains("focus-release"))
            rig.recognizer.close(); rig.recognizer.close()
            assertFalse("Unknown stream pointer must keep its engine alive", rig.engine.released.await(150, TimeUnit.MILLISECONDS))
            assertEquals(0, rig.engine.releases.get())
        } finally { rig.finish() }
    }

    @Test fun `normal listen reports text only after complete release and closes engine once`() = runBlocking {
        val rig = Rig(VoiceCaptureGate())
        try {
            rig.recognizer.prepare()
            val partials = mutableListOf<String>()
            assertEquals("本地结果", rig.recognizer.listen { text, _ -> partials.add(text) })
            assertEquals(listOf("本地结果"), partials)
            assertEquals(listOf("focus-acquire", "audio-start", "audio-stop", "audio-release", "stream-release", "focus-release"), rig.order)
            rig.recognizer.stop(); rig.recognizer.stop()
            rig.recognizer.close(); rig.recognizer.close()
            assertTrue(rig.engine.released.await(1000, TimeUnit.MILLISECONDS))
            assertEquals(1, rig.engine.releases.get())
            assertEquals(1, rig.order.count { it == "audio-release" })
            assertEquals(1, rig.order.count { it == "stream-release" })
            assertTrue(rig.order.indexOf("engine-release") > rig.order.indexOf("stream-release"))
            assertTrue(rig.order.indexOf("engine-release") > rig.order.indexOf("audio-release"))
        } finally { rig.finish() }
    }

    private fun assertBusy(error: Throwable?) {
        assertTrue("Expected typed capture failure, got ${error?.javaClass?.simpleName}", error is VoiceException)
        assertEquals(VoiceProblem.AUDIO_BUSY, (error as VoiceException).problem)
    }

    private class Rig(gate: VoiceCaptureGate, blockRead: Boolean = false, holdRelease: Boolean = false,
        audioReleaseFails: Boolean = false, streamReleaseFails: Boolean = false, holdStreamRelease: Boolean = false) {
        val order = CopyOnWriteArrayList<String>()
        val audio = TestAudio(order, blockRead, holdRelease, audioReleaseFails)
        val stream = TestStream(order, streamReleaseFails, holdStreamRelease)
        val engine = TestEngine(stream, order)
        private val focus = object : AsrFocus {
            override fun acquire(): Boolean { order.add("focus-acquire"); return true }
            override fun release() { order.add("focus-release") }
        }
        private val context: Context = RuntimeEnvironment.getApplication().also {
            shadowOf(it).grantPermissions(Manifest.permission.RECORD_AUDIO)
        }
        val recognizer = SherpaVoiceRecognizer(context, AsrCaptureDependencies({ engine }, { audio }, focus, gate))
        fun finish() { audio.allowRelease.countDown(); stream.allowRelease.countDown(); recognizer.stop(); recognizer.close() }
    }

    private class TestEngine(private val stream: TestStream, private val order: MutableList<String>) : AsrNativeEngine {
        val released = CountDownLatch(1)
        val releases = AtomicInteger()
        override fun createStream() = stream
        override fun release() { order.add("engine-release"); releases.incrementAndGet(); released.countDown() }
    }

    private class TestStream(private val order: MutableList<String>, private val releaseFails: Boolean,
        holdRelease: Boolean) : AsrNativeStream {
        val releaseEntered = CountDownLatch(1)
        val allowRelease = CountDownLatch(if (holdRelease) 1 else 0)
        override fun accept(samples: FloatArray) = Unit
        override fun isReady() = false
        override fun decode() = Unit
        override fun text() = "本地结果"
        override fun isEndpoint() = true
        override fun release() {
            releaseEntered.countDown()
            check(allowRelease.await(3, TimeUnit.SECONDS)) { "Test did not permit stream release" }
            order.add("stream-release")
            if (releaseFails) throw IllegalStateException("Synthetic delete failure")
        }
    }

    private class TestAudio(private val order: MutableList<String>, private val blockRead: Boolean,
        holdRelease: Boolean, private val releaseFails: Boolean) : AsrAudioInput {
        val readEntered = CountDownLatch(1)
        val stopped = CountDownLatch(1)
        val releaseEntered = CountDownLatch(1)
        val allowRelease = CountDownLatch(if (holdRelease) 1 else 0)
        val starts = AtomicInteger()
        private val allowRead = CountDownLatch(1)
        override val initialized = true
        override val recording: Boolean get() = starts.get() > 0 && stopped.count > 0
        override fun start() { order.add("audio-start"); starts.incrementAndGet() }
        override fun read(pcm: ShortArray): Int {
            readEntered.countDown()
            if (blockRead) { allowRead.await(3, TimeUnit.SECONDS); return 0 }
            pcm[0] = 1
            return 1
        }
        override fun stop() { order.add("audio-stop"); stopped.countDown(); allowRead.countDown() }
        override fun release() {
            releaseEntered.countDown()
            check(allowRelease.await(3, TimeUnit.SECONDS)) { "Test did not permit release" }
            order.add("audio-release")
            if (releaseFails) throw IllegalStateException("Synthetic audio release failure")
        }
    }
}

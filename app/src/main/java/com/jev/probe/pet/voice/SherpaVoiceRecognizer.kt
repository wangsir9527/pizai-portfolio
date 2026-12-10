package com.jev.probe.pet.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun sherpaVoiceConfig() = OnlineRecognizerConfig(
    featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80, dither = 0f),
    modelConfig = OnlineModelConfig(
        transducer = OnlineTransducerModelConfig(
            encoder = "voice/asr/encoder-epoch-99-avg-1.int8.onnx",
            decoder = "voice/asr/decoder-epoch-99-avg-1.int8.onnx",
            joiner = "voice/asr/joiner-epoch-99-avg-1.int8.onnx"
        ),
        tokens = "voice/asr/tokens.txt", numThreads = 2, debug = false,
        provider = "cpu", modelType = "zipformer"
    ),
    enableEndpoint = true,
    endpointConfig = EndpointConfig(
        EndpointRule(false, 8f, 0f), EndpointRule(true, 1.2f, 0f), EndpointRule(false, 0f, 20f)
    ),
    decodingMethod = "greedy_search"
)

// Replace external boundaries without replacing the recognizer's worker, gate or release lifecycle.
internal interface AsrNativeEngine {
    fun createStream(): AsrNativeStream
    fun release()
}

internal interface AsrNativeStream {
    fun accept(samples: FloatArray)
    fun isReady(): Boolean
    fun decode()
    fun text(): String
    fun isEndpoint(): Boolean
    fun release()
}

internal interface AsrAudioInput {
    val initialized: Boolean
    val recording: Boolean
    fun start()
    fun read(pcm: ShortArray): Int
    fun stop()
    fun release()
}

internal interface AsrFocus {
    fun acquire(): Boolean
    fun release()
}

internal data class AsrCaptureDependencies(
    val createEngine: (Context) -> AsrNativeEngine,
    val createAudio: () -> AsrAudioInput,
    val focus: AsrFocus,
    val gate: VoiceCaptureGate,
)

private class SherpaAsrEngine(context: Context) : AsrNativeEngine {
    private val native = OnlineRecognizer(context.assets, sherpaVoiceConfig())

    override fun createStream(): AsrNativeStream {
        val stream = native.createStream()
        return object : AsrNativeStream {
            override fun accept(samples: FloatArray) = stream.acceptWaveform(samples, 16000)
            override fun isReady() = native.isReady(stream)
            override fun decode() = native.decode(stream)
            override fun text() = native.getResult(stream).text
            override fun isEndpoint() = native.isEndpoint(stream)
            override fun release() = stream.release()
        }
    }

    override fun release() = native.release()
}

@Suppress("MissingPermission")
private fun createAsrAudio(): AsrAudioInput {
    val size = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    if (size <= 0) throw VoiceException(VoiceProblem.RECOGNIZER)
    val native = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(size, 4096))
    return object : AsrAudioInput {
        override val initialized get() = native.state == AudioRecord.STATE_INITIALIZED
        override val recording get() = native.recordingState == AudioRecord.RECORDSTATE_RECORDING
        override fun start() = native.startRecording()
        override fun read(pcm: ShortArray) = native.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)
        override fun stop() = native.stop()
        override fun release() = native.release()
    }
}

/** Microphone data never leaves this local recognizer and is never written to disk. */
class SherpaVoiceRecognizer private constructor(context: Context, private val onInterruption: () -> Unit,
    private val dependencies: AsrCaptureDependencies?) : VoiceRecognizer {
    constructor(context: Context, onInterruption: () -> Unit = {}) : this(context, onInterruption, null)
    internal constructor(context: Context, dependencies: AsrCaptureDependencies) : this(context, {}, dependencies)
    private val app = context.applicationContext
    private val worker = VoiceSerialWorker()
    private val closed = AtomicBoolean()
    private val generation = AtomicLong()
    private val audioLock = Any()
    private var recording: AsrAudioInput? = null
    // Only the serial worker may access JNI objects, including destruction.
    private var recognizer: AsrNativeEngine? = null
    private var streamReleaseFailed = false
    private val captureGate = dependencies?.gate ?: VoiceCaptureGate.shared
    private val focus: AsrFocus = dependencies?.focus ?: object : AsrFocus {
        private val native = VoiceAudioFocus(app) { stop(); onInterruption() }
        override fun acquire() = native.acquire()
        override fun release() = native.release()
    }

    override suspend fun prepare() = worker.run {
        checkOpen()
        if (recognizer == null) {
            try { recognizer = dependencies?.createEngine?.invoke(app) ?: SherpaAsrEngine(app) }
            catch (_: LinkageError) { throw VoiceException(VoiceProblem.RECOGNIZER) }
            catch (_: RuntimeException) { throw VoiceException(VoiceProblem.RECOGNIZER) }
        }
    }

    override suspend fun listen(onPartial: (String, Float) -> Unit): String? {
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw VoiceException(VoiceProblem.PERMISSION)
        }
        val token = generation.incrementAndGet()
        return coroutineScope {
            val finished = AtomicBoolean()
            // Cancellation must unblock READ_BLOCKING before we can join the serial JNI worker.
            val interruption = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { if (!finished.get()) stop() }
            }
            try {
                captureGate.runCapture { listenCapture(token, onPartial) }
            } finally {
                finished.set(true)
                withContext(NonCancellable) { interruption.cancelAndJoin() }
            }
        }
    }

    private suspend fun listenCapture(token: Long, onPartial: (String, Float) -> Unit): String? = worker.run {
            checkTurn(token)
            val engine = recognizer ?: throw VoiceException(VoiceProblem.RECOGNIZER)
            val stream = try { engine.createStream() }
                catch (_: RuntimeException) { throw VoiceException(VoiceProblem.RECOGNIZER) }
                catch (_: LinkageError) { throw VoiceException(VoiceProblem.RECOGNIZER) }
            var audio: AsrAudioInput? = null
            try {
                if (!focus.acquire()) throw VoiceException(VoiceProblem.AUDIO_BUSY)
                val created = dependencies?.createAudio?.invoke() ?: createAsrAudio()
                audio = created
                if (!created.initialized) throw VoiceException(VoiceProblem.RECOGNIZER)
                synchronized(audioLock) {
                    checkTurn(token)
                    recording = created
                    created.start()
                }
                if (!created.recording) throw VoiceException(VoiceProblem.AUDIO_BUSY)
                val pcm = ShortArray(512)
                var sampleCount = 0
                var text = ""
                while (sampleCount < 16000 * 25) {
                    currentCoroutineContext().ensureActive()
                    checkTurn(token)
                    val count = created.read(pcm)
                    checkTurn(token)
                    if (count <= 0) throw VoiceException(VoiceProblem.RECOGNIZER)
                    sampleCount += count
                    val frame = voicePcmFrame(pcm, count)
                    stream.accept(frame.samples)
                    while (stream.isReady()) {
                        currentCoroutineContext().ensureActive()
                        checkTurn(token)
                        stream.decode()
                    }
                    text = stream.text().trim()
                    withContext(Dispatchers.Main.immediate) {
                        checkTurn(token)
                        onPartial(text, frame.level)
                    }
                    if (stream.isEndpoint()) break
                }
                text.takeIf { it.isNotBlank() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: VoiceException) {
                throw problem
            } catch (_: SecurityException) {
                throw VoiceException(VoiceProblem.PERMISSION)
            } catch (_: RuntimeException) {
                throw VoiceException(VoiceProblem.RECOGNIZER)
            } catch (_: LinkageError) {
                throw VoiceException(VoiceProblem.RECOGNIZER)
            } finally {
                var releaseFailed = false
                synchronized(audioLock) {
                    voiceCleanup({ audio?.stop() })
                    try { audio?.release() }
                    catch (error: RuntimeException) { releaseFailed = true; logRelease("audio", error) }
                    catch (error: LinkageError) { releaseFailed = true; logRelease("audio", error) }
                    if (recording === audio) recording = null
                }
                try { stream.release() }
                catch (error: RuntimeException) { streamReleaseFailed = true; releaseFailed = true; logRelease("stream", error) }
                catch (error: LinkageError) { streamReleaseFailed = true; releaseFailed = true; logRelease("stream", error) }
                voiceCleanup({ focus.release() })
                if (releaseFailed) {
                    captureGate.releaseFailed(audio, stream, engine)
                    throw VoiceException(VoiceProblem.AUDIO_BUSY)
                }
            }
    }

    override fun stop() {
        generation.incrementAndGet()
        // Stop on the caller thread so a blocking read is interrupted without waiting for JNI.
        synchronized(audioLock) { voiceCleanup({ recording?.stop() }) }
        voiceCleanup({ focus.release() })
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        stop()
        worker.close release@ {
            // A failed stream delete has unknown ownership; deleting its engine could crash JNI.
            if (streamReleaseFailed) return@release
            val native = recognizer
            recognizer = null
            try { native?.release() }
            catch (error: RuntimeException) { captureGate.releaseFailed(native); logRelease("engine", error) }
            catch (error: LinkageError) { captureGate.releaseFailed(native); logRelease("engine", error) }
        }
    }

    private fun logRelease(part: String, error: Throwable) {
        Log.w("PizaiVoice", "stage=release part=$part category=${error.javaClass.simpleName}")
    }

    private fun checkOpen() { if (closed.get()) throw CancellationException("Recognizer closed") }
    private fun checkTurn(token: Long) {
        if (closed.get() || token != generation.get()) throw CancellationException("Voice turn stopped")
    }
}

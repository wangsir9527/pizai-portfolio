package com.jev.probe.pet.voice.wake

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.jev.probe.pet.voice.VoiceCaptureGate
import com.jev.probe.pet.voice.VoiceException
import com.jev.probe.pet.voice.VoiceProblem
import com.jev.probe.pet.voice.VoiceSerialWorker
import com.jev.probe.pet.voice.voicePcmFrame
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.IOException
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class WakeCaptureState { STARTING, ACTIVE, UNAVAILABLE }
internal data class WakeRecordingMetadata(val session: Int, val silenced: Boolean)
internal fun wakeCaptureState(ownSession: Int, recordings: List<WakeRecordingMetadata>): WakeCaptureState {
    if (ownSession <= 0 || recordings.any { it.session != ownSession } || recordings.size > 1) return WakeCaptureState.UNAVAILABLE
    val own = recordings.singleOrNull() ?: return WakeCaptureState.STARTING
    return if (own.silenced) WakeCaptureState.UNAVAILABLE else WakeCaptureState.ACTIVE
}

internal interface WakeKeywordEngine {
    fun createStream(): WakeKeywordStream
    fun release()
}

internal interface WakeKeywordStream {
    fun accept(samples: FloatArray)
    fun isReady(): Boolean
    fun decode()
    fun keyword(): String
    fun reset()
    fun release()
}

internal interface WakeAudioInput {
    fun start()
    fun state(): WakeCaptureState
    fun read(pcm: ShortArray): Int
    fun stop()
    fun release()
}

internal fun decodeWakeKeyword(stream: WakeKeywordStream, checkActive: () -> Unit = {}): Boolean {
    while (stream.isReady()) {
        checkActive()
        stream.decode()
        // The next decode can overwrite this result. Read it immediately, not at the end of a frame.
        val keyword = stream.keyword()
        checkActive()
        if (keyword == "皮崽") { stream.reset(); return true }
    }
    return false
}

internal fun sherpaWakeConfig() = KeywordSpotterConfig(
    featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80, dither = 0f),
    modelConfig = OnlineModelConfig(
        transducer = OnlineTransducerModelConfig(WakeModelAssets.ENCODER, WakeModelAssets.DECODER, WakeModelAssets.JOINER),
        tokens = WakeModelAssets.TOKENS, numThreads = 1, debug = false, provider = "cpu", modelType = "zipformer2",
    ),
    keywordsFile = WakeModelAssets.KEYWORDS,
    maxActivePaths = 4, keywordsScore = 1.5f, keywordsThreshold = 0.25f, numTrailingBlanks = 2,
)

private class SherpaKeywordEngine(context: Context) : WakeKeywordEngine {
    private val native = KeywordSpotter(context.assets, sherpaWakeConfig())
    override fun createStream(): WakeKeywordStream {
        val stream = native.createStream()
        return object : WakeKeywordStream {
            override fun accept(samples: FloatArray) = stream.acceptWaveform(samples, 16000)
            override fun isReady() = native.isReady(stream)
            override fun decode() = native.decode(stream)
            override fun keyword() = native.getResult(stream).keyword
            override fun reset() = native.reset(stream)
            override fun release() = stream.release()
        }
    }
    override fun release() = native.release()
}

internal class SherpaWakeDetector(
    context: Context,
    private val verifyAssets: (Context) -> Unit = { WakeModelAssets.verify(it.assets) },
    private val createEngine: (Context) -> WakeKeywordEngine = { SherpaKeywordEngine(it) },
    private val createAudio: (() -> WakeAudioInput)? = null,
    private val captureGate: VoiceCaptureGate = VoiceCaptureGate.shared,
) : WakeDetector {
    private val app = context.applicationContext
    private val worker = VoiceSerialWorker()
    private val closed = AtomicBoolean()
    private val awaiting = AtomicBoolean()
    private val released = AtomicBoolean(true)
    private val generation = AtomicLong()
    private val audioLock = Any()
    private var recording: WakeAudioInput? = null
    // Only the serial worker may access engine/stream pointers, including their destruction.
    private var engine: WakeKeywordEngine? = null
    private var streamReleaseFailed = false

    override suspend fun prepare() {
        checkPermission()
        worker.run {
            checkOpen()
            if (engine == null) {
                try {
                    withContext(Dispatchers.IO) { verifyAssets(app) }
                    checkOpen()
                    engine = nativeCall { createEngine(app) }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (problem: WakeException) { throw problem }
                catch (_: IOException) { throw WakeException(WakeProblem.MODEL) }
                catch (_: RuntimeException) { throw WakeException(WakeProblem.MODEL) }
            }
        }
    }

    override suspend fun awaitWake(onListening: () -> Unit) {
        checkPermission()
        checkOpen()
        if (!awaiting.compareAndSet(false, true)) throw WakeException(WakeProblem.AUDIO_BUSY)
        val token = generation.incrementAndGet()
        try {
            coroutineScope {
                val finished = AtomicBoolean()
                // Parent cancellation must unblock READ_BLOCKING without waiting for the JNI worker.
                val interruption = launch(start = CoroutineStart.UNDISPATCHED) {
                    try { awaitCancellation() } finally { if (!finished.get()) stop() }
                }
                try {
                    captureGate.runCapture { worker.run { capture(token, onListening) } }
                } finally {
                    finished.set(true)
                    withContext(NonCancellable) { interruption.cancelAndJoin() }
                }
            }
        } catch (problem: VoiceException) {
            if (problem.problem == VoiceProblem.AUDIO_BUSY) throw WakeException(WakeProblem.AUDIO_BUSY)
            throw problem
        } finally { awaiting.set(false) }
    }

    private suspend fun capture(token: Long, onListening: () -> Unit) {
        checkTurn(token)
        val native = engine ?: throw WakeException(WakeProblem.MODEL)
        released.set(false)
        var stream: WakeKeywordStream? = null
        var audio: WakeAudioInput? = null
        try {
            val createdStream = nativeCall { native.createStream() }
            stream = createdStream
            val createdAudio = audioCall { createAudio?.invoke() ?: AndroidWakeAudioInput.create(app) }
            audio = createdAudio
            synchronized(audioLock) {
                checkTurn(token)
                recording = createdAudio
                audioCall { createdAudio.start() }
            }
            awaitCaptureReady(createdAudio, token)
            currentCoroutineContext().ensureActive()
            checkTurn(token)
            // Callback reports confirmed capture, not merely successful AudioRecord construction.
            onListening()
            val pcm = ShortArray(512)
            while (true) {
                currentCoroutineContext().ensureActive()
                checkTurn(token)
                if (audioCall { createdAudio.state() } != WakeCaptureState.ACTIVE) throw WakeException(WakeProblem.AUDIO_BUSY)
                val count = audioCall { createdAudio.read(pcm) }
                currentCoroutineContext().ensureActive()
                checkTurn(token)
                if (count <= 0 || count > pcm.size) throw WakeException(WakeProblem.AUDIO_BUSY)
                if (audioCall { createdAudio.state() } != WakeCaptureState.ACTIVE) throw WakeException(WakeProblem.AUDIO_BUSY)
                nativeCall { createdStream.accept(voicePcmFrame(pcm, count).samples) }
                val coroutine = currentCoroutineContext()
                if (nativeCall { decodeWakeKeyword(createdStream) { coroutine.ensureActive(); checkTurn(token) } }) {
                    // A contender may be observed while JNI decodes this final frame. Refuse the
                    // hit before handoff even if AudioRecord.stop did not cancel our coroutine.
                    coroutine.ensureActive()
                    checkTurn(token)
                    if (audioCall { createdAudio.state() } != WakeCaptureState.ACTIVE) throw WakeException(WakeProblem.AUDIO_BUSY)
                    return
                }
            }
        } finally {
            var failure: WakeProblem? = null
            synchronized(audioLock) {
                try { audio?.stop() } catch (error: RuntimeException) { logRelease("stop", error) }
                catch (error: LinkageError) { logRelease("stop", error) }
                try { audio?.release() }
                catch (error: RuntimeException) { failure = WakeProblem.AUDIO_BUSY; logRelease("audio", error) }
                catch (error: LinkageError) { failure = WakeProblem.AUDIO_BUSY; logRelease("audio", error) }
                if (recording === audio) recording = null
            }
            try { stream?.release() }
            catch (error: RuntimeException) { streamReleaseFailed = true; failure = failure ?: WakeProblem.MODEL; logRelease("stream", error) }
            catch (error: LinkageError) { streamReleaseFailed = true; failure = failure ?: WakeProblem.MODEL; logRelease("stream", error) }
            val cleanupProblem = failure
            if (cleanupProblem == null) released.set(true)
            else {
                // Keep wrappers/native pointers alive: JNI delete may have partially failed.
                captureGate.releaseFailed(audio, stream, native)
                throw WakeException(cleanupProblem)
            }
        }
    }

    private suspend fun awaitCaptureReady(audio: WakeAudioInput, token: Long) {
        val ready = withTimeoutOrNull(1000) {
            while (true) {
                currentCoroutineContext().ensureActive()
                checkTurn(token)
                when (audioCall { audio.state() }) {
                    WakeCaptureState.ACTIVE -> return@withTimeoutOrNull true
                    WakeCaptureState.UNAVAILABLE -> throw WakeException(WakeProblem.AUDIO_BUSY)
                    WakeCaptureState.STARTING -> delay(20)
                }
            }
            @Suppress("UNREACHABLE_CODE") false
        }
        if (ready != true) throw WakeException(WakeProblem.AUDIO_BUSY)
    }

    override fun stop() {
        generation.incrementAndGet()
        synchronized(audioLock) {
            try { recording?.stop() }
            catch (error: RuntimeException) { logRelease("stop", error) }
            catch (error: LinkageError) { logRelease("stop", error) }
        }
    }

    override fun captureReleased(): Boolean = released.get()

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        stop()
        worker.close {
            if (!streamReleaseFailed) {
                val native = engine
                engine = null
                try { native?.release() }
                catch (error: RuntimeException) { captureGate.releaseFailed(native); logRelease("engine", error) }
                catch (error: LinkageError) { captureGate.releaseFailed(native); logRelease("engine", error) }
            }
        }
    }

    private fun checkPermission() {
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) throw WakeException(WakeProblem.PERMISSION)
    }
    private fun checkOpen() { if (closed.get()) throw CancellationException("Wake detector closed") }
    private fun checkTurn(token: Long) {
        if (closed.get() || token != generation.get()) throw CancellationException("Wake detector stopped")
    }
}

private inline fun <T> nativeCall(operation: () -> T): T = try { operation() }
catch (cancelled: CancellationException) { throw cancelled }
catch (problem: WakeException) { throw problem }
catch (_: RuntimeException) { throw WakeException(WakeProblem.MODEL) }
catch (_: LinkageError) { throw WakeException(WakeProblem.MODEL) }

private inline fun <T> audioCall(operation: () -> T): T = try { operation() }
catch (cancelled: CancellationException) { throw cancelled }
catch (problem: WakeException) { throw problem }
catch (_: SecurityException) { throw WakeException(WakeProblem.PERMISSION) }
catch (_: RuntimeException) { throw WakeException(WakeProblem.AUDIO_BUSY) }

private fun logRelease(part: String, error: Throwable) {
    Log.w("PizaiWake", "stage=release part=$part category=${error.javaClass.simpleName}")
}

/** Reads only recording metadata. Never takes audio focus, stores PCM, or sends a cloud request. */
private class AndroidWakeAudioInput(
    private val record: AudioRecord,
    private val manager: AudioManager,
    private val context: Context,
) : WakeAudioInput {
    private val lock = Any()
    private val unavailable = AtomicBoolean()
    private val ended = AtomicBoolean()
    private val seenActive = AtomicBoolean()
    private var globalRegistered = false
    private var ownRegistered = false
    private val ownCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            if (!ended.get() && configs.any { it.isClientSilenced }) interrupt()
        }
    }
    private val globalCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            if (ended.get()) return
            val state = classify(configs)
            if (state == WakeCaptureState.UNAVAILABLE || (seenActive.get() && state == WakeCaptureState.STARTING)) interrupt()
        }
    }

    override fun start() = synchronized(lock) {
        if (record.state != AudioRecord.STATE_INITIALIZED || manager.activeRecordingConfigurations.isNotEmpty()) {
            throw WakeException(WakeProblem.AUDIO_BUSY)
        }
        manager.registerAudioRecordingCallback(globalCallback, Handler(Looper.getMainLooper()))
        globalRegistered = true
        record.registerAudioRecordingCallback(context.mainExecutor, ownCallback)
        ownRegistered = true
        // Registration and polling narrow the race, but cannot atomically claim Android's input.
        if (unavailable.get() || manager.activeRecordingConfigurations.isNotEmpty()) throw WakeException(WakeProblem.AUDIO_BUSY)
        record.startRecording()
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) throw WakeException(WakeProblem.AUDIO_BUSY)
    }

    override fun state(): WakeCaptureState {
        if (ended.get() || unavailable.get() || manager.isMicrophoneMute || manager.mode != AudioManager.MODE_NORMAL) return WakeCaptureState.UNAVAILABLE
        val global = classify(manager.activeRecordingConfigurations)
        val own = record.activeRecordingConfiguration
        if (global == WakeCaptureState.UNAVAILABLE || own?.isClientSilenced == true) { interrupt(); return WakeCaptureState.UNAVAILABLE }
        if (global == WakeCaptureState.STARTING || own == null) {
            if (seenActive.get()) { interrupt(); return WakeCaptureState.UNAVAILABLE }
            return WakeCaptureState.STARTING
        }
        seenActive.set(true)
        return WakeCaptureState.ACTIVE
    }

    private fun classify(configs: List<AudioRecordingConfiguration>) = wakeCaptureState(record.audioSessionId,
        configs.map { WakeRecordingMetadata(it.clientAudioSessionId, it.isClientSilenced) })

    private fun interrupt() {
        unavailable.set(true)
        try { stop() } catch (error: RuntimeException) { logRelease("interrupt", error) }
    }

    override fun read(pcm: ShortArray): Int = record.read(pcm, 0, pcm.size, AudioRecord.READ_BLOCKING)

    override fun stop() = synchronized(lock) {
        if (!ended.get() && record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
    }

    override fun release() {
        ended.set(true)
        var failure: RuntimeException? = null
        if (ownRegistered) try { record.unregisterAudioRecordingCallback(ownCallback) } catch (error: RuntimeException) { failure = error }
        if (globalRegistered) try { manager.unregisterAudioRecordingCallback(globalCallback) } catch (error: RuntimeException) { failure = failure ?: error }
        synchronized(lock) {
            try { record.release() } catch (error: RuntimeException) { failure = failure ?: error }
        }
        failure?.let { throw it }
    }

    companion object {
        @Suppress("MissingPermission")
        fun create(context: Context): WakeAudioInput {
            val manager = context.getSystemService(AudioManager::class.java) ?: throw WakeException(WakeProblem.AUDIO_BUSY)
            if (manager.activeRecordingConfigurations.isNotEmpty()) throw WakeException(WakeProblem.AUDIO_BUSY)
            val size = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (size <= 0) throw WakeException(WakeProblem.AUDIO_BUSY)
            val format = AudioFormat.Builder().setSampleRate(16000).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
            val record = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(format).setBufferSizeInBytes(maxOf(size, 4096)).setPrivacySensitive(false).build()
            return AndroidWakeAudioInput(record, manager, context)
        }
    }
}

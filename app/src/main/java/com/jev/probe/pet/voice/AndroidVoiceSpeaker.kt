package com.jev.probe.pet.voice

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Uses only an installed offline Chinese voice; cloud and English fallback are not allowed. */
class AndroidVoiceSpeaker(context: Context, private val onInterruption: () -> Unit = {}) : VoiceSpeaker {
    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean()
    private val utterance = VoiceUtteranceGate()
    private val focus = VoiceAudioFocus(app) { stop(); onInterruption() }
    private var engine: TextToSpeech? = null
    private var initializing: TextToSpeech? = null
    private var preparation: CancellableContinuation<Unit>? = null
    private var nextId = 0L

    override suspend fun prepare() = withContext(Dispatchers.Main.immediate) {
        if (closed.get()) throw VoiceException(VoiceProblem.SPEAKER)
        if (engine != null) return@withContext
        suspendCancellableCoroutine<Unit> { continuation ->
            preparation = continuation
            var candidate: TextToSpeech? = null
            try {
                candidate = TextToSpeech(app) { status ->
                    // Some engines invoke initialization during construction; defer until assigned.
                    main.post {
                        val ready = candidate ?: return@post
                        if (!continuation.isActive || closed.get()) {
                            if (engine !== ready) voiceCleanup({ ready.shutdown() })
                            return@post
                        }
                        try {
                            val voice = offlineChineseVoice(ready.voices)
                            if (status != TextToSpeech.SUCCESS || voice == null || ready.setVoice(voice) != TextToSpeech.SUCCESS) {
                                throw VoiceException(VoiceProblem.SPEAKER)
                            }
                            ready.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                            val listenerReady = ready.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                                override fun onStart(utteranceId: String?) = Unit
                                override fun onDone(utteranceId: String?) { utteranceId?.let(utterance::done) }
                                @Deprecated("Legacy TTS callback")
                                override fun onError(utteranceId: String?) { utteranceId?.let(utterance::error) }
                                override fun onError(utteranceId: String?, errorCode: Int) { utteranceId?.let(utterance::error) }
                                override fun onStop(utteranceId: String?, interrupted: Boolean) { utteranceId?.let(utterance::error) }
                            })
                            if (listenerReady != TextToSpeech.SUCCESS) throw VoiceException(VoiceProblem.SPEAKER)
                            engine = ready
                            initializing = null
                            preparation = null
                            continuation.resume(Unit)
                        } catch (_: RuntimeException) {
                            voiceCleanup({ ready.shutdown() })
                            initializing = null
                            preparation = null
                            if (continuation.isActive) continuation.resumeWithException(VoiceException(VoiceProblem.SPEAKER))
                        }
                    }
                }
                initializing = candidate
                continuation.invokeOnCancellation {
                    onMain {
                        if (engine !== candidate) voiceCleanup({ candidate.shutdown() })
                        if (initializing === candidate) initializing = null
                        if (preparation === continuation) preparation = null
                    }
                }
            } catch (_: RuntimeException) {
                voiceCleanup({ candidate?.shutdown() })
                initializing = null
                preparation = null
                if (continuation.isActive) continuation.resumeWithException(VoiceException(VoiceProblem.SPEAKER))
            }
        }
    }

    override suspend fun speak(text: String) = withContext(Dispatchers.Main.immediate) {
        val ready = engine ?: throw VoiceException(VoiceProblem.SPEAKER)
        if (closed.get()) throw VoiceException(VoiceProblem.SPEAKER)
        val granted = try { focus.acquire() } catch (_: RuntimeException) { false }
        if (!granted) throw VoiceException(VoiceProblem.AUDIO_BUSY)
        val id = "pizai-${++nextId}"
        try {
            utterance.await(id) {
                if (ready.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
                    throw VoiceException(VoiceProblem.SPEAKER)
                }
            }
        } finally { voiceCleanup({ ready.stop() }, { focus.release() }) }
    }

    override fun stop() {
        utterance.stop()
        onMain { voiceCleanup({ engine?.stop() }, { focus.release() }) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        stop()
        onMain {
            val pending = preparation
            val starting = initializing
            val ready = engine
            preparation = null
            initializing = null
            engine = null
            voiceCleanup({ pending?.cancel() }, { starting?.shutdown() }, { ready?.shutdown() })
        }
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
    }
}

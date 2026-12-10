package com.jev.probe.pet.voice

import android.speech.tts.Voice
import android.speech.tts.TextToSpeech
import android.util.Log
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.sqrt

internal data class VoicePcmFrame(val samples: FloatArray, val level: Float)

internal fun voicePcmFrame(pcm: ShortArray, count: Int): VoicePcmFrame {
    require(count in 0..pcm.size)
    val samples = FloatArray(count) { pcm[it] / 32768f }
    val rms = if (count == 0) 0f else sqrt(samples.sumOf { (it * it).toDouble() } / count).toFloat()
    return VoicePcmFrame(samples, (rms * 4f).coerceIn(0f, 1f))
}

internal fun offlineChineseVoice(voices: Set<Voice>?): Voice? = voices.orEmpty()
    .filter {
        // Oplus' installed Chinese voices report the vendor locale "chn", not standard "zh".
        (it.locale.language == "zh" || it.locale.language == "chn") && !it.isNetworkConnectionRequired &&
            !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)
    }
    .sortedWith(compareByDescending<Voice> { it.locale.country == "CN" }.thenByDescending { it.quality }.thenBy { it.name })
    .firstOrNull()

/** A failed stop must not skip microphone, focus or native release; never log exception messages. */
internal fun voiceCleanup(vararg releases: () -> Unit) {
    releases.forEachIndexed { index, release ->
        try { release() }
        catch (error: RuntimeException) { Log.w("PizaiVoice", "stage=cleanup part=$index category=${error.javaClass.simpleName}") }
        catch (error: LinkageError) { Log.w("PizaiVoice", "stage=cleanup part=$index category=${error.javaClass.simpleName}") }
    }
}

/** TTS enqueue success is not playback completion; only this utterance's callback may resume it. */
internal class VoiceUtteranceGate {
    private var pending: Pair<String, CancellableContinuation<Unit>>? = null

    suspend fun await(id: String, enqueue: () -> Unit) = suspendCancellableCoroutine<Unit> { continuation ->
        synchronized(this) {
            check(pending == null) { "An utterance is already active" }
            pending = id to continuation
        }
        continuation.invokeOnCancellation { take(id) }
        try { enqueue() } catch (error: Exception) { take(id)?.resumeWithException(error) }
    }

    fun done(id: String) { take(id)?.resume(Unit) }
    fun error(id: String) { take(id)?.resumeWithException(VoiceException(VoiceProblem.SPEAKER)) }
    fun stop() {
        val previous = synchronized(this) { pending.also { pending = null } }
        previous?.second?.cancel()
    }

    @Synchronized private fun take(id: String): CancellableContinuation<Unit>? {
        if (pending?.first != id) return null
        return pending?.second.also { pending = null }
    }
}

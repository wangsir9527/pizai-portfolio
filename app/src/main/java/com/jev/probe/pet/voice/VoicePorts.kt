package com.jev.probe.pet.voice

interface VoiceRecognizer {
    suspend fun prepare()
    /** Null means silence. The microphone is released before this call returns. */
    suspend fun listen(onPartial: (String, Float) -> Unit): String?
    fun stop()
    fun close()
}

interface VoiceSpeaker {
    suspend fun prepare()
    /** Completes on playback completion, not when synthesis is enqueued. */
    suspend fun speak(text: String)
    fun stop()
    fun close()
}

fun interface VoiceDialogueGateway { suspend fun reply(messages: List<VoiceMessage>): String }
data class VoiceMessage(val role: String, val text: String)
data class VoiceTurn(val user: String, val assistant: String)
enum class VoicePhase { IDLE, PREPARING, LISTENING, THINKING, SPEAKING, ERROR }
enum class VoiceProblem { PERMISSION, RECOGNIZER, SPEAKER, CONFIGURATION, MODEL, TIMEOUT, AUDIO_BUSY }
class VoiceException(val problem: VoiceProblem) : RuntimeException(problem.name)
data class VoiceState(
    val phase: VoicePhase = VoicePhase.IDLE,
    val partial: String = "",
    val level: Float = 0f,
    val turns: List<VoiceTurn> = emptyList(),
    val problem: VoiceProblem? = null,
    val silent: Boolean = false
)

internal fun boundedVoiceText(text: String, limit: Int): String {
    val clean = text.trim()
    val count = clean.codePointCount(0, clean.length)
    return if (count <= limit) clean else clean.substring(0, clean.offsetByCodePoints(0, limit))
}

package com.jev.probe.pet.voice

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/** Owned by one foreground screen. Methods and state publication run on its main dispatcher. */
class VoiceConversation(
    private val scope: CoroutineScope,
    private val recognizer: VoiceRecognizer,
    private val speaker: VoiceSpeaker,
    private val dialogue: VoiceDialogueGateway,
    private val allowed: () -> Boolean = { true },
    private val log: (String) -> Unit = {}
) : AutoCloseable {
    private val mutableState = MutableStateFlow(VoiceState())
    val state: StateFlow<VoiceState> = mutableState.asStateFlow()
    private var job: Job? = null
    private var generation = 0L
    private var closed = false
    private var stageStarted = System.nanoTime()

    fun start(greeting: String? = null) {
        if (closed || job?.isActive == true) return
        val id = ++generation
        val previous = job
        job = scope.launch {
            // Joining a retired worker prevents its finally block from stopping new hardware.
            previous?.join()
            if (!current(id)) return@launch
            try {
                checkPermission()
                publish(id, state.value.copy(phase = VoicePhase.PREPARING, problem = null, partial = "", level = 0f, silent = false))
                withTimeout(30_000) { recognizer.prepare(); speaker.prepare() }
                if (!greeting.isNullOrBlank()) {
                    checkPermission()
                    publish(id, state.value.copy(phase = VoicePhase.SPEAKING))
                    withTimeout(15_000) { speaker.speak(boundedVoiceText(greeting, 80)) }
                    delay(400)
                }
                while (current(id)) {
                    checkPermission()
                    publish(id, state.value.copy(phase = VoicePhase.LISTENING, partial = "", level = 0f))
                    val heard = withTimeout(30_000) {
                        recognizer.listen { partial, level ->
                            if (current(id) && state.value.phase == VoicePhase.LISTENING)
                                publish(id, state.value.copy(partial = boundedVoiceText(partial, 500), level = level.coerceIn(0f, 1f)))
                        }
                    }
                    recognizer.stop()
                    currentCoroutineContext().ensureActive()
                    if (!current(id)) break
                    val user = boundedVoiceText(heard.orEmpty(), 500)
                    if (user.isBlank()) {
                        publish(id, state.value.copy(phase = VoicePhase.IDLE, partial = "", level = 0f, silent = true))
                        break
                    }
                    checkPermission()
                    publish(id, state.value.copy(phase = VoicePhase.THINKING, partial = user, level = 0f))
                    val messages = state.value.turns.flatMap {
                        listOf(VoiceMessage("user", it.user), VoiceMessage("assistant", it.assistant))
                    } + VoiceMessage("user", user)
                    val reply = boundedVoiceText(withTimeout(45_000) { dialogue.reply(messages) }, 300)
                    currentCoroutineContext().ensureActive()
                    if (!current(id)) break
                    if (reply.isBlank()) throw VoiceException(VoiceProblem.MODEL)
                    checkPermission()
                    val turns = (state.value.turns + VoiceTurn(user, reply)).takeLast(6)
                    publish(id, state.value.copy(phase = VoicePhase.SPEAKING, partial = "", turns = turns))
                    withTimeout(60_000) { speaker.speak(reply) }
                    // Microphone remains off while the loudspeaker's final syllable decays.
                    delay(400)
                }
            } catch (_: TimeoutCancellationException) {
                failure(id, VoiceProblem.TIMEOUT)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: VoiceException) {
                failure(id, failure.problem)
            } catch (_: Exception) {
                val problem = when (state.value.phase) {
                    VoicePhase.THINKING -> VoiceProblem.MODEL
                    VoicePhase.SPEAKING -> VoiceProblem.SPEAKER
                    else -> VoiceProblem.RECOGNIZER
                }
                failure(id, problem)
            } finally {
                runCatching { recognizer.stop() }
                runCatching { speaker.stop() }
            }
        }
    }

    fun stop() {
        if (closed) return
        generation++
        job?.cancel()
        runCatching { recognizer.stop() }
        runCatching { speaker.stop() }
        publish(generation, state.value.copy(phase = VoicePhase.IDLE, partial = "", level = 0f, problem = null, silent = false))
    }

    fun interrupt() { stop(); start() }

    override fun close() {
        if (closed) return
        stop()
        closed = true
        // Vendor cleanup failures must not skip the other port or the page's own cleanup.
        runCatching { recognizer.close() }.onFailure { cleanupFailure("recognizer") }
        runCatching { speaker.close() }.onFailure { cleanupFailure("speaker") }
        mutableState.value = VoiceState()
    }

    private fun checkPermission() {
        if (!allowed()) throw VoiceException(VoiceProblem.PERMISSION)
    }
    private fun current(id: Long) = !closed && generation == id
    private fun publish(id: Long, value: VoiceState) {
        if (!current(id)) return
        val previous = state.value
        if (previous.phase != value.phase || previous.problem != value.problem) {
            val now = System.nanoTime()
            val duration = ((now - stageStarted) / 1_000_000).coerceAtLeast(0)
            // Fixed metadata only: no recognized speech, replies, provider errors or secrets.
            runCatching { log("stage=${previous.phase.name} generation=$id durationMs=$duration next=${value.phase.name} result=${value.problem?.name ?: "ok"}") }
            stageStarted = now
        }
        mutableState.value = value
    }
    private fun cleanupFailure(port: String) {
        runCatching { log("stage=close generation=$generation port=$port result=cleanup_failed") }
    }
    private fun failure(id: Long, problem: VoiceProblem) {
        publish(id, state.value.copy(phase = VoicePhase.ERROR, partial = "", level = 0f, problem = problem))
    }
}

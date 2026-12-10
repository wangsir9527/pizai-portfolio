package com.jev.probe.pet.voice.wake

/** Passive local name detector. Successful return means capture resources are already released. */
interface WakeDetector : AutoCloseable {
    suspend fun prepare()
    suspend fun awaitWake(onListening: () -> Unit)
    fun stop()
    /** Check only after the detection job has joined; cancellation must not hide release failures. */
    fun captureReleased(): Boolean = true
    override fun close()
}

enum class WakeProblem { PERMISSION, AUDIO_BUSY, MODEL, TIMEOUT }
class WakeException(val problem: WakeProblem) : Exception(problem.name)

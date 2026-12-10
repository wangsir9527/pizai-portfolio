package com.jev.probe.pet.sound

/** Owns a serial admission/reservation/play transaction, never a pending load queue. */
class PetSoundPlayer(
    private val engine: PetSoundEngine,
    private val store: PetSoundBudgetStore,
    private val nowEpochMs: () -> Long,
    private val localDay: () -> String,
    private val environment: () -> PetSoundEnvironment
) {
    private data class Admission(val request: PetSoundRequest, val settings: PetSoundSettings,
        val budget: PetSoundBudget, val epoch: Long, val day: String)
    private val seen = mutableSetOf<String>()
    private var generation = 0L
    private var closed = false
    private var busy = false
    private var playing: Admission? = null

    @Synchronized
    fun request(request: PetSoundRequest, settings: PetSoundSettings): PetSoundResult {
        if (closed) return PetSoundResult.CLOSED
        // JVM monitors are reentrant: a synchronous store/engine callback must not nest
        // another admission while the outer reservation is still being persisted.
        if (busy) return PetSoundResult.SUPPRESSED
        if (!seen.add(request.id)) return PetSoundResult.DUPLICATE
        busy = true
        val mine = generation
        try {
            val epoch = nowEpochMs()
            val day = localDay()
            val env = environment()
            invalidated(mine)?.let { return it }
            val budget = store.load()
            invalidated(mine)?.let { return it }
            val decision = PetSoundPolicy.decide(settings, env, budget, request, epoch, day)
            if (decision != PetSoundResult.STARTED) return decision
            val ready = engine.ready(request.sound)
            invalidated(mine)?.let { return it }
            if (!ready) return PetSoundResult.NOT_READY
            val saved = store.save(PetSoundPolicy.reserve(budget, request, epoch, day))
            invalidated(mine)?.let { return it }
            if (!saved) return PetSoundResult.FAILED
            val latest = environment()
            invalidated(mine)?.let { return it }
            // Recheck delayed scene changes without consuming our own reservation or
            // changing the transaction's budget/time snapshot. Never roll it back.
            val recheck = PetSoundPolicy.decide(settings, latest, budget, request, epoch, day)
            if (recheck != PetSoundResult.STARTED) return recheck
            playing = Admission(request, settings, budget, epoch, day)
            val accepted = engine.play(request.sound, settings.volumePercent / 100f)
            invalidated(mine)?.let { return it }
            if (!accepted) playing = null
            // Failed play retains the durable reservation: asynchronous rollback could
            // erase a newer reservation or grant a fourth proactive sound.
            return if (accepted) PetSoundResult.STARTED else PetSoundResult.FAILED
        } catch (_: Exception) {
            playing = null
            runCatching { engine.stop() }
            return invalidated(mine) ?: PetSoundResult.FAILED
        } finally {
            busy = false
        }
    }

    private fun invalidated(mine: Long): PetSoundResult? = when {
        closed -> PetSoundResult.CLOSED
        mine != generation -> PetSoundResult.SUPPRESSED
        else -> null
    }

    @Synchronized
    fun onEnvironmentChanged() {
        if (closed) return
        generation++
        val admission = playing ?: return
        val safe = runCatching {
            PetSoundPolicy.decide(admission.settings, environment(), admission.budget,
                admission.request, admission.epoch, admission.day) == PetSoundResult.STARTED
        }.getOrDefault(false)
        if (!safe) stop()
    }

    @Synchronized
    fun stop() {
        if (closed) return
        generation++
        playing = null
        runCatching { engine.stop() }
    }

    @Synchronized
    fun close() {
        if (closed) return
        closed = true
        generation++
        playing = null
        seen.clear()
        runCatching { engine.close() }
    }
}

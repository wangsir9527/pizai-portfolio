package com.jev.probe.pet.sound

import android.content.Context
import android.media.SoundPool
import android.os.SystemClock
import com.jev.probe.pet.overlay.FrameScheduler
import com.jev.probe.pet.overlay.ScheduledFrame

/** The hardware boundary only; tests substitute Android I/O, not admission logic. */
internal interface PetSoundPool {
    fun setOnLoadComplete(listener: ((Int, Int) -> Unit)?)
    fun load(rawRes: Int): Int
    fun play(sample: Int, volume: Float): Int
    fun stop(stream: Int)
    fun release()
}

internal class AndroidSoundPool(private val context: Context) : PetSoundPool {
    private val pool = SoundPool.Builder().setMaxStreams(1)
        .setAudioAttributes(PetSoundCatalog.attributes).build()
    override fun setOnLoadComplete(listener: ((Int, Int) -> Unit)?) {
        pool.setOnLoadCompleteListener(if (listener == null) null else
            SoundPool.OnLoadCompleteListener { _, sample, status -> listener(sample, status) })
    }
    override fun load(rawRes: Int) = pool.load(context, rawRes, 1)
    override fun play(sample: Int, volume: Float) = pool.play(sample, volume, volume, 1, 0, 1f)
    override fun stop(stream: Int) = pool.stop(stream)
    override fun release() = pool.release()
}

/** Single stream with a cancellable, bounded monitor; no focus, queue, or worker scope. */
class AndroidPetSoundEngine internal constructor(
    private val pool: PetSoundPool?,
    private val scheduler: FrameScheduler,
    private val nowUptimeMs: () -> Long,
    private val environment: () -> PetSoundEnvironment,
    private val report: (PetAudioFailure) -> Unit
) : PetSoundEngine {
    constructor(context: Context, environment: () -> PetSoundEnvironment,
        scheduler: FrameScheduler, nowUptimeMs: () -> Long = SystemClock::uptimeMillis,
        report: (PetAudioFailure) -> Unit = ::reportPetAudioFailure) : this(
        createPool(context.applicationContext, report), scheduler, nowUptimeMs, environment, report)

    private val samples = mutableMapOf<PetSoundId, Int>()
    private val loaded = mutableMapOf<Int, Boolean>()
    private val earlyLoads = mutableMapOf<Int, Int>()
    private var initializing = true
    private var closed = pool == null
    private var lifecycleGeneration = 0L
    private var generation = 0L
    private var stream = 0
    private var pending: ScheduledFrame? = null

    init {
        // Share onLoaded's monitor for publication and early-result consumption.
        // JVM monitors are reentrant, so same-thread load callbacks remain supported.
        synchronized(this) {
            if (!closed) {
                val life = lifecycleGeneration
                try {
                    pool?.setOnLoadComplete { sample, status -> onLoaded(life, sample, status) }
                    for (sound in PetSoundId.entries) {
                        try {
                            val sample = requireNotNull(pool).load(PetSoundCatalog.clip(sound).rawRes)
                            if (sample > 0) {
                                samples[sound] = sample
                                earlyLoads.remove(sample)?.let { finishLoad(sample, it) }
                            } else report(PetAudioFailure.LOAD)
                        } catch (_: Exception) { report(PetAudioFailure.LOAD) }
                    }
                } catch (_: Exception) {
                    report(PetAudioFailure.LISTENER)
                    close()
                }
            }
            initializing = false
            earlyLoads.clear()
        }
    }

    @Synchronized
    private fun onLoaded(life: Long, sample: Int, status: Int) {
        if (closed || life != lifecycleGeneration || sample <= 0) return
        if (sample in samples.values) finishLoad(sample, status)
        else if (initializing) earlyLoads.putIfAbsent(sample, status)
    }

    private fun finishLoad(sample: Int, status: Int) {
        // A failed load is terminal; repeated/late platform callbacks cannot revive it.
        if (loaded.putIfAbsent(sample, status == 0) == null && status != 0)
            report(PetAudioFailure.LOAD_STATUS)
    }

    private fun readEnvironment(): PetSoundEnvironment? = try { environment() }
    catch (_: Exception) { report(PetAudioFailure.ENVIRONMENT); null }

    private fun safe(env: PetSoundEnvironment): Boolean = env.known && env.ringerNormal &&
        env.dndAllowsAll && env.audioModeNormal && !env.externalMediaActive &&
        env.streamAudible && env.unlocked && env.visible && env.permitted

    @Synchronized
    override fun ready(sound: PetSoundId): Boolean {
        if (closed || loaded[samples[sound]] != true) return false
        val mine = generation
        val env = readEnvironment() ?: return false
        return !closed && mine == generation && safe(env)
    }

    @Synchronized
    override fun play(sound: PetSoundId, volume: Float): Boolean {
        if (closed || !volume.isFinite() || volume <= 0 || volume > 1 ||
            loaded[samples[sound]] != true) return false
        val beforeQuery = generation
        val initial = readEnvironment() ?: return false
        if (closed || generation != beforeQuery || !safe(initial)) return false
        stop()
        if (closed) return false
        val mine = generation
        val candidate = try { requireNotNull(pool).play(requireNotNull(samples[sound]), volume) }
        catch (_: Exception) {
            // No stream ID was returned, so stop cannot identify a partial play.
            report(PetAudioFailure.PLAY)
            close()
            return false
        }
        if (candidate <= 0) { report(PetAudioFailure.PLAY_REJECTED); return false }
        if (closed || generation != mine) { stopStream(candidate); return false }
        stream = candidate
        val start = try { nowUptimeMs() }
        catch (_: Exception) { report(PetAudioFailure.SCHEDULE); stop(); return false }
        if (closed || generation != mine) return false
        val duration = PetSoundCatalog.clip(sound).durationMs
        if (start < 0 || start > Long.MAX_VALUE - duration) { stop(); return false }
        scheduleMonitor(mine, start, start + duration, initial)
        return !closed && mine == generation && stream == candidate
    }

    private fun scheduleMonitor(mine: Long, previous: Long, end: Long, initial: PetSoundEnvironment) {
        try {
            val remaining = end - previous
            val task = scheduler.schedule(minOf(100L, remaining)) {
                monitor(mine, previous, end, initial)
            }
            if (!closed && generation == mine) pending = task else task.cancel()
        } catch (_: Exception) {
            report(PetAudioFailure.SCHEDULE)
            stop()
        }
    }

    @Synchronized
    private fun monitor(mine: Long, previous: Long, end: Long, initial: PetSoundEnvironment) {
        if (closed || generation != mine || stream == 0) return
        pending = null
        val now = try { nowUptimeMs() }
        catch (_: Exception) { report(PetAudioFailure.SCHEDULE); stop(); return }
        if (closed || generation != mine) return
        if (now < previous || now >= end) { stop(); return }
        val env = readEnvironment()
        if (closed || generation != mine) return
        // Loss of ACTIVE/HOME also stops an admitted proactive clip. Interactive
        // playback initially outside those scenes is still allowed by C1 policy.
        if (env == null || !safe(env) || (initial.activeMode && !env.activeMode) ||
            (initial.home && !env.home)) {
            report(PetAudioFailure.MONITOR_SUPPRESSED)
            stop()
            return
        }
        scheduleMonitor(mine, now, end, initial)
    }

    private fun stopStream(value: Int): Boolean = try { pool?.stop(value); true }
    catch (_: Exception) { report(PetAudioFailure.STOP); false }

    @Synchronized
    override fun stop() {
        if (closed) return
        generation++
        val task = pending
        pending = null
        try { task?.cancel() } catch (_: Exception) { report(PetAudioFailure.SCHEDULE) }
        val previous = stream
        stream = 0
        // Retire the pool if stop is unreliable; starting another stream would stack.
        if (previous != 0 && !stopStream(previous)) close()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        stop()
        if (closed) return
        closed = true
        lifecycleGeneration++
        generation++
        samples.clear()
        loaded.clear()
        try { pool?.setOnLoadComplete(null) } catch (_: Exception) { report(PetAudioFailure.LISTENER) }
        try { pool?.release() } catch (_: Exception) { report(PetAudioFailure.RELEASE) }
    }

    companion object {
        private fun createPool(context: Context, report: (PetAudioFailure) -> Unit): PetSoundPool? =
            try { AndroidSoundPool(context) }
            catch (_: Exception) { report(PetAudioFailure.CREATE); null }
    }
}

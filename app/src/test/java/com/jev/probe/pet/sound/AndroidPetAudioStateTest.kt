package com.jev.probe.pet.sound

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.content.Intent
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.PowerManager
import com.jev.probe.pet.overlay.FrameScheduler
import com.jev.probe.pet.overlay.ScheduledFrame
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implements
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.RealObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@Suppress("DEPRECATION") // Robolectric's power-state fixture API.
class AndroidPetAudioStateTest {
    private val context = RuntimeEnvironment.getApplication()
    private val safe = PetSoundEnvironment(true, true, true, true, false, true, true, true, true, true, true)
    private val audio get() = context.getSystemService(AudioManager::class.java)
    private fun baseline() {
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        audio.mode = AudioManager.MODE_NORMAL
        shadowOf(audio).setIsMusicActive(false)
        shadowOf(audio).setStreamVolume(5)
        val notification = context.getSystemService(NotificationManager::class.java)
        shadowOf(notification).setNotificationPolicyAccessGranted(true)
        notification.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
    }
    @Test fun actualSonificationControlStreamRatherThanMusicDeterminesAudibility() {
        baseline()
        val stream = PetSoundCatalog.attributes.volumeControlStream
        assertEquals(AudioManager.STREAM_SYSTEM, stream) // AOSP characterization, OEM remains pending.
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
        AndroidPetAudioState(context).use { state ->
            assertTrue(state.snapshot(safe).known)
            assertTrue(state.snapshot(safe).streamAudible)
            audio.setStreamVolume(stream, 0, 0)
            assertFalse(state.snapshot(safe).streamAudible)
        }
    }
    @Test @Config(sdk = [30])
    fun minimumSdkConstructsWithoutApi31ModeListenerAndStillQueriesAllGates() {
        baseline()
        val attempt = runCatching { AndroidPetAudioState(context) }
        assertTrue("API30 must construct without linking an API31 listener", attempt.isSuccess)
        attempt.getOrThrow().use { state ->
            assertTrue(state.snapshot(safe).known)
            audio.mode = AudioManager.MODE_IN_COMMUNICATION
            assertFalse(state.snapshot(safe).audioModeNormal)
        }
    }
    @Test fun sonificationDoesNotExcuseRealMusicActivity() {
        baseline()
        AndroidPetAudioState(context).use { state ->
            assertFalse(state.snapshot(safe).externalMediaActive)
            shadowOf(audio).setIsMusicActive(true)
            assertTrue(state.snapshot(safe).externalMediaActive)
        }
    }
    @Test fun ringerVibrateSilentAndDndAreSuppressed() {
        baseline()
        AndroidPetAudioState(context).use { state ->
            for (mode in listOf(AudioManager.RINGER_MODE_VIBRATE, AudioManager.RINGER_MODE_SILENT)) {
                audio.ringerMode = mode; assertFalse(state.snapshot(safe).ringerNormal)
            }
            audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
            for (filter in listOf(NotificationManager.INTERRUPTION_FILTER_NONE,
                NotificationManager.INTERRUPTION_FILTER_ALARMS, NotificationManager.INTERRUPTION_FILTER_PRIORITY)) {
                context.getSystemService(NotificationManager::class.java).setInterruptionFilter(filter)
                assertFalse(state.snapshot(safe).dndAllowsAll)
            }
        }
    }
    @Test fun callCommunicationKeyguardAndScreenAreSuppressed() {
        baseline()
        AndroidPetAudioState(context).use { state ->
            for (mode in listOf(AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_RINGTONE)) {
                audio.mode = mode; assertFalse(state.snapshot(safe).audioModeNormal)
            }
            audio.mode = AudioManager.MODE_NORMAL
            shadowOf(context.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
            assertFalse(state.snapshot(safe).unlocked)
            shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(false)
            assertFalse(state.snapshot(safe).visible)
        }
    }
    @Test fun hostUnknownHiddenAndPermissionLossCannotBeOverridden() {
        baseline()
        AndroidPetAudioState(context).use { state ->
            assertFalse(state.snapshot(safe.copy(known = false)).known)
            assertFalse(state.snapshot(safe.copy(visible = false)).visible)
            assertFalse(state.snapshot(safe.copy(permitted = false)).permitted)
            assertFalse(state.snapshot(safe.copy(unlocked = false)).unlocked)
            assertFalse(state.snapshot(safe.copy(activeMode = false)).activeMode)
            assertFalse(state.snapshot(safe.copy(home = false)).home)
        }
    }
    @Test fun unavailableSystemQueryReturnsUnknownAndFixedReason() {
        baseline(); val reasons = mutableListOf<PetAudioFailure>()
        val unavailable = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? { error("private platform detail") }
        }
        AndroidPetAudioState(unavailable, report = { reasons += it }).use { state ->
            assertFalse(state.snapshot(safe).known)
            assertTrue(reasons.isNotEmpty())
        }
    }
    @Test fun protectedBroadcastRechecksButCloseCannotNotifyOrGrantKnownState() {
        baseline(); var changes = 0
        val state = AndroidPetAudioState(context, onChanged = { changes++ })
        context.sendBroadcast(Intent(AudioManager.RINGER_MODE_CHANGED_ACTION))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, changes)
        state.close(); state.close()
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(1, changes); assertFalse(state.snapshot(safe).known)
    }
    @Test fun queryFailureAfterSuccessfulObservationAndUnknownDndStaySilent() {
        baseline(); var unavailable = false; val reasons = mutableListOf<PetAudioFailure>()
        val wrapper = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSystemService(name: String): Any? {
                if (unavailable) error("private query detail")
                return super.getSystemService(name)
            }
        }
        AndroidPetAudioState(wrapper, report = { reasons += it }).use { state ->
            assertTrue(state.snapshot(safe).known)
            unavailable = true
            assertFalse(state.snapshot(safe).known)
            assertEquals(listOf(PetAudioFailure.STATE_QUERY), reasons)
            unavailable = false
            context.getSystemService(NotificationManager::class.java).setInterruptionFilter(0)
            assertFalse(state.snapshot(safe).known)
        }
    }
    @Test fun partialObserverFailureIsSilentAndStillUnregisters() {
        baseline(); var unregisters = 0; var late: BroadcastReceiver? = null
        val wrapper = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun registerReceiver(receiver: BroadcastReceiver?, filter: IntentFilter?, flags: Int): Intent? {
                late = receiver
                super.registerReceiver(receiver, filter, flags)
                error("private observer detail")
            }
            override fun unregisterReceiver(receiver: BroadcastReceiver?) {
                unregisters++; super.unregisterReceiver(receiver)
            }
        }
        var changes = 0; val reasons = mutableListOf<PetAudioFailure>()
        val state = AndroidPetAudioState(wrapper, onChanged = { changes++ }, report = { reasons += it })
        assertFalse(state.snapshot(safe).known); assertEquals(listOf(PetAudioFailure.OBSERVE), reasons)
        state.close(); late?.onReceive(context, Intent(Intent.ACTION_SCREEN_OFF))
        assertEquals(1, unregisters); assertEquals(0, changes)
    }
}

class AndroidPetSoundEngineTest {
    private class Pool : PetSoundPool {
        var listener: ((Int, Int) -> Unit)? = null
        var oldListener: ((Int, Int) -> Unit)? = null
        val resources = mutableListOf<Int>()
        val plays = mutableListOf<Pair<Int, Float>>()
        val stopped = mutableListOf<Int>()
        var released = 0
        var playResult = 10
        var failLoad = false
        var failPlay = false
        var failStop = false
        var failRelease = false
        var loadsAfterRelease = 0
        var duringLoad: (Int) -> Unit = {}
        var duringPlay: () -> Unit = {}
        override fun setOnLoadComplete(listener: ((Int, Int) -> Unit)?) {
            this.listener = listener; if (listener != null) oldListener = listener
        }
        override fun load(rawRes: Int): Int {
            if (failLoad) error("private")
            if (released > 0) loadsAfterRelease++
            resources += rawRes
            val sample = resources.size
            duringLoad(sample)
            return sample
        }
        override fun play(sample: Int, volume: Float): Int {
            if (failPlay) error("private")
            plays += sample to volume; duringPlay(); return playResult
        }
        override fun stop(stream: Int) { stopped += stream; if (failStop) error("private") }
        override fun release() { released++; if (failRelease) error("private") }
        fun loaded(status: Int = 0) { resources.indices.forEach { listener?.invoke(it + 1, status) } }
    }
    private class Scheduler : FrameScheduler {
        data class Task(val due: Long, val block: () -> Unit, var cancelled: Boolean = false)
        var now = 0L
        val tasks = mutableListOf<Task>()
        override fun schedule(delayMs: Long, block: () -> Unit): ScheduledFrame {
            val task = Task(now + delayMs, block); tasks += task
            return ScheduledFrame { task.cancelled = true }
        }
        fun next() {
            val task = tasks.first { !it.cancelled }; tasks.remove(task)
            now = task.due; task.block()
        }
    }
    private class Fixture {
        val pool = Pool(); val scheduler = Scheduler(); val reasons = mutableListOf<PetAudioFailure>()
        var env = PetSoundEnvironment(true, true, true, true, false, true, true, true, true, true, true)
        var onClock: () -> Unit = {}
        val engine = AndroidPetSoundEngine(pool, scheduler, { onClock(); scheduler.now }, { env }, { reasons += it })
    }
    @Test fun loadingDoesNotQueueAndUsesEachCatalogRecording() {
        val f = Fixture()
        assertFalse(f.engine.play(PetSoundId.GREETING, 0.2f))
        f.pool.loaded()
        assertTrue(f.engine.ready(PetSoundId.GREETING)); assertTrue(f.pool.plays.isEmpty())
        assertEquals(listOf(com.jev.probe.R.raw.pet_meow_greeting, com.jev.probe.R.raw.pet_meow_affection,
            com.jev.probe.R.raw.pet_meow_protest), f.pool.resources)
        assertTrue(f.engine.play(PetSoundId.AFFECTION, 0.2f)); assertEquals(listOf(2 to 0.2f), f.pool.plays)
    }
    @Test fun asynchronousLoadDuringInitializationPublishesReadyBeforeCallbackConsumerPlays() {
        initializationCallback(status = 0, closing = false)
    }
    @Test fun asynchronousFailureDuringInitializationStaysTerminalWhileOtherClipPlays() {
        initializationCallback(status = 1, closing = false)
    }
    @Test fun asynchronousCloseDuringInitializationCannotLoadAfterReleaseOrRevive() {
        initializationCallback(status = 0, closing = true)
    }
    private fun initializationCallback(status: Int, closing: Boolean) {
        val pool = Pool(); val scheduler = Scheduler(); val reasons = mutableListOf<PetAudioFailure>()
        val loadEntered = CountDownLatch(1); val finishLoad = CountDownLatch(1)
        val callbackEntered = CountDownLatch(1); val callbackDone = CountDownLatch(1)
        val engineRef = AtomicReference<AndroidPetSoundEngine>()
        val construction = AtomicReference<Result<AndroidPetSoundEngine>>()
        val observation = AtomicReference<Result<List<Boolean>>>()
        val safe = PetSoundEnvironment(true, true, true, true, false, true, true, true, true, true, true)
        pool.duringLoad = { sample ->
            if (sample == 2) {
                // The platform already owns this callback before construction returns.
                // Observe that escaped owner without adding a production testing hook.
                val listener = requireNotNull(pool.listener)
                val owner = listener.javaClass.declaredFields.single {
                    it.type == AndroidPetSoundEngine::class.java
                }.also { it.isAccessible = true }.get(listener) as AndroidPetSoundEngine
                engineRef.set(owner)
                loadEntered.countDown()
                check(finishLoad.await(5, TimeUnit.SECONDS))
            }
        }
        val initializer = thread(isDaemon = true) {
            construction.set(runCatching {
                AndroidPetSoundEngine(pool, scheduler, { scheduler.now }, { safe }, { reasons += it })
            })
        }
        var callback: Thread? = null
        try {
            assertTrue("second load must be in flight", loadEntered.await(2, TimeUnit.SECONDS))
            callback = thread(isDaemon = true) {
                observation.set(runCatching {
                    val engine = engineRef.get()
                    callbackEntered.countDown()
                    pool.oldListener?.invoke(1, status)
                    pool.oldListener?.invoke(2, 0)
                    if (closing) {
                        engine.close()
                        listOf(engine.ready(PetSoundId.GREETING), engine.play(PetSoundId.GREETING, 0.2f))
                    } else listOf(engine.ready(PetSoundId.GREETING), engine.ready(PetSoundId.AFFECTION),
                        engine.play(PetSoundId.AFFECTION, 0.2f))
                })
                callbackDone.countDown()
            }
            assertTrue(callbackEntered.await(2, TimeUnit.SECONDS))
            // Let an unsynchronized callback finish in the controlled load window;
            // a serialized callback proceeds only when the initializer is released.
            callbackDone.await(1, TimeUnit.SECONDS)
            finishLoad.countDown()
            initializer.join(5000); callback.join(5000)
            assertFalse("initializer must finish", initializer.isAlive)
            assertFalse("callback must finish", callback.isAlive)
            val engine = construction.get().getOrThrow()
            val observed = observation.get().getOrThrow()
            if (closing) {
                pool.oldListener?.invoke(1, 0)
                assertEquals(listOf(false, false), observed)
                assertFalse(engine.ready(PetSoundId.GREETING))
                assertFalse(engine.play(PetSoundId.GREETING, 0.2f))
                assertEquals(0, pool.loadsAfterRelease)
                assertEquals(1, pool.released); assertTrue(pool.plays.isEmpty())
            } else {
                assertEquals(listOf(status == 0, true, true), observed)
                pool.oldListener?.invoke(1, 0)
                assertEquals(status == 0, engine.ready(PetSoundId.GREETING))
                assertEquals(listOf(2 to 0.2f), pool.plays)
                assertEquals(if (status == 0) emptyList<PetAudioFailure>() else
                    listOf(PetAudioFailure.LOAD_STATUS), reasons)
            }
        } finally {
            finishLoad.countDown(); initializer.join(5000); callback?.join(5000)
            engineRef.get()?.close()
        }
    }
    @Test(timeout = 5000) fun synchronousLoadCallbacksRemainReadyAndFailureCannotRevive() {
        val pool = Pool(); val scheduler = Scheduler()
        val safe = PetSoundEnvironment(true, true, true, true, false, true, true, true, true, true, true)
        pool.duringLoad = { sample ->
            pool.listener?.invoke(sample, if (sample == 1) 1 else 0)
            pool.listener?.invoke(sample, 0)
        }
        val engine = AndroidPetSoundEngine(pool, scheduler, { 0L }, { safe }, {})
        try {
            assertFalse(engine.ready(PetSoundId.GREETING))
            assertFalse(engine.play(PetSoundId.GREETING, 0.2f))
            assertTrue(engine.ready(PetSoundId.AFFECTION))
            assertTrue(engine.ready(PetSoundId.PROTEST))
            assertTrue(engine.play(PetSoundId.AFFECTION, 0.2f))
            assertEquals(listOf(2 to 0.2f), pool.plays)
        } finally { engine.close() }
    }
    @Test fun singleStreamStopsPreviousBeforeStartingReplacement() {
        val f = Fixture(); f.pool.loaded()
        assertTrue(f.engine.play(PetSoundId.GREETING, 0.2f))
        f.pool.playResult = 11
        assertTrue(f.engine.play(PetSoundId.PROTEST, 0.3f))
        assertEquals(listOf(10), f.pool.stopped)
        f.engine.close(); assertEquals(listOf(10, 11), f.pool.stopped)
    }
    @Test fun loadFailureCannotBecomeReadyOrQueuePlayback() {
        val f = Fixture(); f.pool.loaded(1)
        assertFalse(f.engine.ready(PetSoundId.GREETING)); assertFalse(f.engine.play(PetSoundId.GREETING, 0.2f))
        assertTrue(f.reasons.contains(PetAudioFailure.LOAD_STATUS)); assertTrue(f.pool.plays.isEmpty())
    }
    @Test fun closeRejectsForcedLateLoadAndMonitorCallbacks() {
        val f = Fixture(); f.pool.loaded(); assertTrue(f.engine.play(PetSoundId.GREETING, 0.2f))
        val stale = f.scheduler.tasks.toList(); f.engine.close(); f.engine.close()
        f.pool.oldListener?.invoke(1, 0); stale.forEach { it.block() }
        assertFalse(f.engine.ready(PetSoundId.GREETING)); assertFalse(f.engine.play(PetSoundId.GREETING, 0.2f))
        assertEquals(1, f.pool.released); assertEquals(1, f.pool.plays.size)
        assertTrue(f.scheduler.tasks.none { !it.cancelled })
    }
    @Test fun stopCannotBeUndoneByForcedOldMonitor() {
        val f = Fixture(); f.pool.loaded(); assertTrue(f.engine.play(PetSoundId.GREETING, 0.2f))
        val stale = f.scheduler.tasks.toList(); f.engine.stop(); stale.forEach { it.block() }
        assertEquals(1, f.pool.plays.size); assertEquals(listOf(10), f.pool.stopped)
        assertTrue(f.scheduler.tasks.none { !it.cancelled })
    }
    @Test fun finiteMonitorDetectsDndWithoutBroadcastAndNeverPollsPastClip() {
        val f = Fixture(); f.pool.loaded(); assertTrue(f.engine.play(PetSoundId.AFFECTION, 0.2f))
        f.env = f.env.copy(dndAllowsAll = false)
        f.scheduler.next()
        assertEquals(listOf(10), f.pool.stopped)
        assertTrue(f.scheduler.tasks.none { !it.cancelled })
        f.env = f.env.copy(dndAllowsAll = true)
        assertTrue(f.engine.play(PetSoundId.GREETING, 0.2f))
        val start = f.scheduler.now
        while (f.scheduler.tasks.any { !it.cancelled }) f.scheduler.next()
        assertEquals(380L, f.scheduler.now - start)
        assertEquals(listOf(10, 10), f.pool.stopped)
    }
    @Test fun monitorStopsForEverySystemAndHostRestriction() {
        val unsafe: List<(PetSoundEnvironment) -> PetSoundEnvironment> = listOf(
            { it.copy(known = false) }, { it.copy(ringerNormal = false) }, { it.copy(dndAllowsAll = false) },
            { it.copy(audioModeNormal = false) }, { it.copy(externalMediaActive = true) },
            { it.copy(streamAudible = false) }, { it.copy(unlocked = false) }, { it.copy(visible = false) },
            { it.copy(permitted = false) }, { it.copy(activeMode = false) }, { it.copy(home = false) })
        for (change in unsafe) {
            val f = Fixture(); f.pool.loaded(); assertTrue(f.engine.play(PetSoundId.PROTEST, 0.2f))
            f.env = change(f.env); f.scheduler.next()
            assertEquals(listOf(10), f.pool.stopped); assertTrue(f.scheduler.tasks.none { !it.cancelled })
        }
    }
    @Test fun invalidVolumeAndUnsafeStateCannotReachPool() {
        val f = Fixture(); f.pool.loaded()
        for (volume in listOf(0f, -1f, 1.1f, Float.NaN, Float.POSITIVE_INFINITY))
            assertFalse(f.engine.play(PetSoundId.GREETING, volume))
        f.env = f.env.copy(externalMediaActive = true)
        assertFalse(f.engine.ready(PetSoundId.GREETING)); assertFalse(f.engine.play(PetSoundId.GREETING, 0.2f))
        assertTrue(f.pool.plays.isEmpty())
    }
    @Test fun rejectedPlayAndPlatformExceptionsStaySilentWithFixedReasons() {
        val f = Fixture(); f.pool.loaded(); f.pool.playResult = 0
        assertFalse(f.engine.play(PetSoundId.GREETING, 0.2f)); assertTrue(f.reasons.contains(PetAudioFailure.PLAY_REJECTED))
        f.pool.failPlay = true
        assertFalse(f.engine.play(PetSoundId.GREETING, 0.2f)); assertTrue(f.reasons.contains(PetAudioFailure.PLAY))
        val release = Fixture(); release.pool.failRelease = true; release.engine.close()
        assertTrue(release.reasons.contains(PetAudioFailure.RELEASE)); assertFalse(f.engine.ready(PetSoundId.GREETING))
    }
    @Test fun synchronousStopDuringPlatformPlayCannotPublishStreamOrScheduleMonitor() {
        val f = Fixture(); f.pool.loaded(); f.pool.duringPlay = { f.engine.stop() }
        assertFalse(f.engine.play(PetSoundId.GREETING, 0.2f))
        assertEquals(listOf(10), f.pool.stopped); assertTrue(f.scheduler.tasks.none { !it.cancelled })
    }
    @Test fun cancelledOldMonitorCannotStopNewStream() {
        val f = Fixture(); f.pool.loaded(); assertTrue(f.engine.play(PetSoundId.GREETING, 0.2f))
        val stale = f.scheduler.tasks.toList(); f.pool.playResult = 11
        assertTrue(f.engine.play(PetSoundId.PROTEST, 0.2f)); stale.forEach { it.block() }
        assertEquals(listOf(10), f.pool.stopped)
        assertTrue(f.scheduler.tasks.any { !it.cancelled })
    }
    @Test fun reentrantClockReplacementCannotLetOldMonitorStopNewStream() {
        val f = Fixture(); f.pool.loaded(); assertTrue(f.engine.play(PetSoundId.GREETING, 0.2f))
        f.onClock = {
            f.onClock = {}; f.pool.playResult = 11
            assertTrue(f.engine.play(PetSoundId.PROTEST, 0.2f))
            f.scheduler.now = 400 // The old greeting is expired; the new protest is not.
        }
        f.scheduler.next()
        assertEquals(listOf(10), f.pool.stopped)
        assertTrue(f.scheduler.tasks.any { !it.cancelled })
    }
    @Test fun playExceptionRetiresPoolBecauseNoReliableStreamIdExists() {
        val f = Fixture(); f.pool.loaded(); f.pool.failPlay = true
        assertFalse(f.engine.play(PetSoundId.GREETING, 0.2f))
        assertEquals(1, f.pool.released); assertFalse(f.engine.ready(PetSoundId.GREETING))
    }
    @Test fun stopExceptionReleasesPoolAndCannotStackAnotherSound() {
        val f = Fixture(); f.pool.loaded(); assertTrue(f.engine.play(PetSoundId.GREETING, 0.2f))
        f.pool.failStop = true
        assertFalse(f.engine.play(PetSoundId.PROTEST, 0.2f))
        assertEquals(1, f.pool.released); assertEquals(1, f.pool.plays.size)
        assertTrue(f.reasons.contains(PetAudioFailure.STOP))
    }
    @Test fun terminalFailedLoadCannotBeRevivedByRepeatedSuccessCallback() {
        val f = Fixture(); f.pool.loaded(1); f.pool.loaded(0)
        assertFalse(f.engine.ready(PetSoundId.GREETING))
    }
    @Test fun schedulingFailureStopsAndRecordsFixedReason() {
        val pool = Pool(); val reasons = mutableListOf<PetAudioFailure>()
        val safe = PetSoundEnvironment(true, true, true, true, false, true, true, true, true, true, true)
        val engine = AndroidPetSoundEngine(pool, FrameScheduler { _, _ -> error("private scheduler") }, { 0L }, { safe }, { reasons += it })
        pool.loaded(); assertFalse(engine.play(PetSoundId.GREETING, 0.2f))
        assertEquals(listOf(10), pool.stopped); assertEquals(listOf(PetAudioFailure.SCHEDULE), reasons)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [AndroidPetSoundPoolBoundaryTest.BuilderShadow::class])
@Suppress("DEPRECATION")
class AndroidPetSoundPoolBoundaryTest {
    @Implements(SoundPool.Builder::class)
    class BuilderShadow {
        @RealObject lateinit var builder: SoundPool.Builder
        companion object { var streams = 0; var attributes: AudioAttributes? = null }
        @Implementation fun setMaxStreams(value: Int): SoundPool.Builder { streams = value; return builder }
        @Implementation fun setAudioAttributes(value: AudioAttributes): SoundPool.Builder { attributes = value; return builder }
        @Implementation fun build(): SoundPool = SoundPool(1, AudioManager.STREAM_SYSTEM, 0)
    }
    @Test fun adapterEmitsSingleStreamSonificationWithoutLoopFocusOrSystemVolumeMutation() {
        val context = RuntimeEnvironment.getApplication()
        val audio = context.getSystemService(AudioManager::class.java)
        val before = audio.getStreamVolume(AudioManager.STREAM_SYSTEM)
        val port = AndroidSoundPool(context)
        val real = AndroidSoundPool::class.java.getDeclaredField("pool").also { it.isAccessible = true }.get(port) as SoundPool
        val shadow = shadowOf(real)
        var loaded = false
        port.setOnLoadComplete { _, status -> loaded = status == 0 }
        val sample = port.load(com.jev.probe.R.raw.pet_meow_greeting)
        shadow.notifyResourceLoaded(com.jev.probe.R.raw.pet_meow_greeting, true)
        assertTrue(loaded)
        port.play(sample, 0.2f)
        val playback = shadow.getResourcePlaybacks(com.jev.probe.R.raw.pet_meow_greeting).single()
        assertEquals(0, playback.loop); assertEquals(1f, playback.rate, 0f)
        assertEquals(0.2f, playback.leftVolume, 0f); assertEquals(0.2f, playback.rightVolume, 0f)
        assertEquals(1, BuilderShadow.streams)
        assertEquals(AudioAttributes.CONTENT_TYPE_SONIFICATION, BuilderShadow.attributes?.contentType)
        assertEquals(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION, BuilderShadow.attributes?.usage)
        assertEquals(before, audio.getStreamVolume(AudioManager.STREAM_SYSTEM))
        assertNull(shadowOf(audio).lastAudioFocusRequest)
        port.release()
    }
}

package com.jev.probe

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.jev.probe.pet.voice.VoiceCaptureGate
import com.jev.probe.pet.voice.wake.SherpaWakeDetector
import com.jev.probe.pet.voice.wake.WakeDetector
import com.jev.probe.pet.voice.wake.WakeException
import com.jev.probe.pet.voice.wake.WakePhase
import com.jev.probe.pet.voice.wake.WakeProblem
import com.jev.probe.pet.voice.wake.WakeRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Memory-only consent. Neither service reconstruction nor a replayed Intent grants microphone use. */
open class WakeWordService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val session get() = WakeRuntime.session
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    private var operation: Job? = null
    private var health: Job? = null
    private var detector: WakeDetector? = null
    @Volatile private var owner: String? = null
    @Volatile private var generation = 0L
    private var lastStartId = 0
    private var startedAt = 0L
    @Volatile private var destroyed = false
    private var foreground = false
    private var captureSafe = true
    private var modeListener: AudioManager.OnModeChangedListener? = null
    private val interruption = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) interrupt("屏幕已关闭，亮屏待命已结束")
            else blockingReason()?.let(::interrupt)
        }
    }

    override fun onCreate() {
        super.onCreate()
        ContextCompat.registerReceiver(this, interruption, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        if (Build.VERSION.SDK_INT >= 31) {
            modeListener = AudioManager.OnModeChangedListener { mode ->
                if (mode != AudioManager.MODE_NORMAL) interrupt("通话正在使用麦克风，待命已结束")
            }.also { audio.addOnModeChangedListener(mainExecutor, it) }
        }
    }

    protected open fun createDetector(): WakeDetector = SherpaWakeDetector(applicationContext)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val requestedOwner = intent?.getStringExtra(EXTRA_OWNER)
        when (intent?.action) {
            ACTION_ARM -> if (requestedOwner != null && session.claimStart(requestedOwner)) arm(requestedOwner)
                else stopIfUnused(startId)
            ACTION_STOP -> {
                // PendingIntent extras are not authority: an old notification cannot stop a new owner.
                if (requestedOwner != null && session.state.value.owner == requestedOwner) {
                    session.end(requestedOwner)
                    if (owner == requestedOwner) cancelCapture() else stopIfUnused(startId)
                } else stopIfUnused(startId)
            }
            else -> stopIfUnused(startId)
        }
        return START_NOT_STICKY
    }

    private fun arm(value: String) {
        try { ensureChannel() } catch (_: RuntimeException) {
            session.fail(value, "无法开启待命通知，请回到页面重新开启")
            cancelCapture()
            stopIfUnused(lastStartId)
            return
        }
        blockingReason()?.let {
            session.fail(value, it)
            cancelCapture()
            stopIfUnused(lastStartId)
            return
        }
        val predecessor = activeInstance
        val previousJob = if (predecessor === this) operation else predecessor?.operation
        health?.cancel()
        owner = value
        val epoch = ++generation
        startedAt = SystemClock.elapsedRealtime()
        activeInstance = this
        // Invalidating our old epoch precedes cancellation, whose completion callback may run inline.
        predecessor?.cancelCapture()
        val foregroundReady = try {
            showNotification(value)
            true
        } catch (_: RuntimeException) {
            session.fail(value, "无法开启麦克风待命，请回到页面重新开启")
            false
        }
        // Enter the predecessor barrier before returning from arm, even if immediately cancelled.
        val next = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var local: WakeDetector? = null
            try {
                // A cancelled successor still owns its predecessor's physical-release barrier.
                // Joining only the latest cancelled job could otherwise permit an overlapping recorder.
                withContext(NonCancellable) { previousJob?.join() }
                captureSafe = captureSafe && predecessor?.captureSafe != false
                if (predecessor?.captureSafe == false || !VoiceCaptureGate.shared.isSafe) {
                    throw WakeException(WakeProblem.AUDIO_BUSY)
                }
                currentCoroutineContext().ensureActive()
                if (!foregroundReady || !isCurrent(epoch, value) || session.state.value.owner != value) return@launch
                blockingReason()?.let { session.fail(value, it); return@launch }
                val currentDetector = createDetector()
                local = currentDetector
                detector = currentDetector
                withTimeout(STANDBY_LIMIT_MS) {
                    withTimeout(PREPARE_LIMIT_MS) { currentDetector.prepare() }
                    currentCoroutineContext().ensureActive()
                    if (!isCurrent(epoch, value)) return@withTimeout
                    currentDetector.awaitWake {
                        if (isCurrent(epoch, value) && session.listening(value)) scope.launch {
                            if (isCurrent(epoch, value) && session.state.value.phase == WakePhase.LISTENING) {
                                try { showNotification(value) } catch (_: RuntimeException) {
                                    interrupt("待命通知暂时不可用，请重新开启待命")
                                }
                            }
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                if (!isCurrent(epoch, value)) return@launch
                if (!currentDetector.captureReleased() || !VoiceCaptureGate.shared.isSafe) throw WakeException(WakeProblem.AUDIO_BUSY)
                blockingReason()?.let { session.fail(value, it); return@launch }
                val ticket = session.hit(value) ?: return@launch
                // awaitWake has released AudioRecord and stream; asynchronous engine disposal is independent.
                currentDetector.close()
                detector = null
                showNotification(value, ticket)
                if (Settings.canDrawOverlays(this@WakeWordService)) {
                    runCatching { startActivity(chatIntent(ticket)) }
                    Log.i(TAG, "stage=handoff result=attempted")
                }
                // A background launch can be silently blocked. Only consumeWake's OFF acknowledgement wins.
                awaitCancellation()
            } catch (_: TimeoutCancellationException) {
                if (session.state.value.phase == WakePhase.PREPARING) session.fail(value, problemMessage(WakeProblem.TIMEOUT))
                else session.end(value, "30 分钟待命已结束，需要时请重新开启")
                Log.i(TAG, "stage=capture result=timeout")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (problem: WakeException) {
                session.fail(value, problemMessage(problem.problem))
                Log.w(TAG, "stage=capture result=${problem.problem.name}")
            } catch (_: Exception) {
                session.fail(value, "暂时无法开启呼叫，请重新打开语音待命")
                Log.w(TAG, "stage=capture result=unavailable")
            } finally {
                local?.let {
                    runCatching { it.stop() }
                    captureSafe = captureSafe && runCatching { it.captureReleased() }.getOrDefault(false)
                    runCatching { it.close() }
                    if (detector === it) detector = null
                }
            }
        }
        operation = next
        next.invokeOnCompletion { finish(epoch, value) }
        if (!next.isCompleted) health = scope.launch { monitor(epoch, value) }
        Log.i(TAG, "stage=start result=accepted")
    }

    private suspend fun monitor(epoch: Long, value: String) {
        while (isCurrent(epoch, value)) {
            delay(HEALTH_INTERVAL_MS)
            if (!isCurrent(epoch, value)) return
            session.expire(value)
            val state = session.state.value
            if (state.owner != value || state.phase in setOf(WakePhase.OFF, WakePhase.ERROR)) {
                cancelCapture()
                return
            }
            blockingReason()?.let { interrupt(it); return }
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            if (state.phase == WakePhase.PREPARING && elapsed >= PREPARE_LIMIT_MS) {
                interrupt(problemMessage(WakeProblem.TIMEOUT))
                return
            }
            if (state.phase == WakePhase.LISTENING && elapsed >= STANDBY_LIMIT_MS) {
                session.end(value, "30 分钟待命已结束，需要时请重新开启")
                cancelCapture()
                return
            }
        }
    }

    private fun blockingReason(): String? = try {
        val channel = notifications.getNotificationChannel(CHANNEL_ID)
        when {
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED ->
                "麦克风权限未开启，待命已关闭"
            Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                "请开启通知，以保留停止和继续聊天的入口"
            !NotificationManagerCompat.from(this).areNotificationsEnabled() || channel == null || channel.importance == NotificationManager.IMPORTANCE_NONE ->
                "请开启语音待命通知，再重新开启待命"
            !getSystemService(PowerManager::class.java).isInteractive -> "屏幕已关闭，亮屏待命已结束"
            getSystemService(KeyguardManager::class.java).let { it.isKeyguardLocked || it.isDeviceLocked } ->
                "设备已锁定，亮屏待命已结束"
            audio.isMicrophoneMute -> "麦克风已关闭，待命已结束"
            audio.mode != AudioManager.MODE_NORMAL -> "通话正在使用麦克风，待命已结束"
            !VoiceCaptureGate.shared.isSafe -> "麦克风暂时无法安全释放，请退出应用后重试"
            else -> null
        }
    } catch (_: RuntimeException) { "暂时无法检查麦克风，请重新打开语音待命" }

    private fun interrupt(message: String) {
        owner?.let { value ->
            if (session.fail(value, message)) {
                Log.i(TAG, "stage=capture result=interrupted")
                cancelCapture()
            }
        }
    }

    private fun cancelCapture() {
        runCatching { detector?.stop() }
        operation?.cancel()
        health?.cancel()
    }

    private fun isCurrent(epoch: Long, value: String) = !destroyed && generation == epoch && owner == value

    private fun stopIfUnused(startId: Int) {
        if (operation?.isCompleted != false) stopSelfResult(startId)
    }

    private fun finish(epoch: Long, value: String) {
        if (generation != epoch || owner != value) return
        session.end(value)
        health?.cancel()
        if (activeInstance === this) {
            if (foreground) stopForeground(STOP_FOREGROUND_REMOVE)
            foreground = false
            activeInstance = null
        }
        // Later replay/stop deliveries advance Android's startId, but not our session generation.
        stopSelfResult(lastStartId)
    }

    private fun ensureChannel() {
        // User-selected importance belongs to Android settings; never recreate an existing channel.
        if (notifications.getNotificationChannel(CHANNEL_ID) != null) return
        notifications.createNotificationChannel(NotificationChannel(CHANNEL_ID, "皮崽语音待命", NotificationManager.IMPORTANCE_LOW).apply {
            description = "亮屏呼叫与停止入口"
            setShowBadge(false)
        })
    }

    private fun showNotification(value: String, ticket: String? = null) {
        val content = if (ticket == null) Intent().setClassName(this, "com.jev.probe.WakeWordActivity")
            .setData(identity("control", value)) else chatIntent(ticket)
        val stop = Intent(this, WakeWordService::class.java).setAction(ACTION_STOP)
            .setData(identity("stop", value)).putExtra(EXTRA_OWNER, value)
        val pendingFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(if (ticket == null) "皮崽亮屏待命" else "皮崽听见啦")
            .setContentText(if (ticket == null) session.state.value.message else "点这里继续聊；待命录音已结束")
            .setContentIntent(PendingIntent.getActivity(this, 0, content, pendingFlags))
            .addAction(android.R.drawable.ic_media_pause, "停止待命", PendingIntent.getService(this, 0, stop, pendingFlags))
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true).build()
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        foreground = true
    }

    private fun chatIntent(ticket: String) = Intent(this, VoiceChatActivity::class.java)
        .setData(identity("chat", ticket))
        .putExtra(VoiceChatActivity.EXTRA_WAKE_TOKEN, ticket)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

    private fun identity(action: String, value: String): Uri = Uri.Builder()
        .scheme("jev").authority("voice-wake").appendPath(action).appendPath(value).build()

    override fun onDestroy() {
        owner?.let { session.end(it) } // end deliberately leaves existing ERROR feedback untouched.
        destroyed = true
        cancelCapture()
        scope.cancel()
        runCatching { unregisterReceiver(interruption) }
        if (Build.VERSION.SDK_INT >= 31) modeListener?.let { runCatching { audio.removeOnModeChangedListener(it) } }
        // Keep the instance discoverable until its NonCancellable physical cleanup has actually completed.
        if (operation?.isCompleted != false && activeInstance === this) activeInstance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL_ID = "pizai_voice_wake"
        const val ACTION_ARM = "com.jev.probe.wake.ARM"
        const val ACTION_STOP = "com.jev.probe.wake.STOP"
        const val EXTRA_OWNER = "wake_owner"
        private const val NOTIFICATION_ID = 7
        private const val TAG = "PizaiWake"
        private const val PREPARE_LIMIT_MS = 30_000L
        private const val STANDBY_LIMIT_MS = 30 * 60 * 1_000L
        private const val HEALTH_INTERVAL_MS = 500L
        @Volatile private var activeInstance: WakeWordService? = null

        /** Manual chat must wait for capture/stream release, not merely for cancel() or stopService(). */
        suspend fun stopAndAwait(context: Context) {
            val snapshot = withContext(Dispatchers.Main.immediate) {
                val service = activeInstance
                val job = service?.operation
                WakeRuntime.session.stop()
                service?.cancelCapture()
                context.applicationContext.stopService(Intent(context, WakeWordService::class.java))
                service to job
            }
            withContext(NonCancellable) { snapshot.second?.join() }
            if (snapshot.first?.captureSafe == false || !VoiceCaptureGate.shared.isSafe) throw WakeException(WakeProblem.AUDIO_BUSY)
        }

        private fun problemMessage(problem: WakeProblem): String = when (problem) {
            WakeProblem.PERMISSION -> "麦克风权限未开启，待命已关闭"
            WakeProblem.AUDIO_BUSY -> "麦克风被占用或暂时无法安全释放，请结束录音后重试"
            WakeProblem.MODEL -> "呼叫准备失败，请重新打开语音待命"
            WakeProblem.TIMEOUT -> "呼叫准备超时，请重新开启待命"
        }
    }
}

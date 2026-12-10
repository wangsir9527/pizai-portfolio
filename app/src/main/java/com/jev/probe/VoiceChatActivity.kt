package com.jev.probe

import android.Manifest
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import com.jev.probe.pet.core.PetAnimation
import com.jev.probe.pet.integration.model.ModelRoute
import com.jev.probe.pet.overlay.PetSpriteView
import com.jev.probe.pet.voice.AndroidVoiceSpeaker
import com.jev.probe.pet.voice.OpenAiVoiceDialogue
import com.jev.probe.pet.voice.SherpaVoiceRecognizer
import com.jev.probe.pet.voice.VoiceCaptureGate
import com.jev.probe.pet.voice.VoiceConversation
import com.jev.probe.pet.voice.VoiceException
import com.jev.probe.pet.voice.VoicePhase
import com.jev.probe.pet.voice.VoiceProblem
import com.jev.probe.pet.voice.VoiceRecognizer
import com.jev.probe.pet.voice.VoiceState
import com.jev.probe.pet.voice.VoiceTurn
import com.jev.probe.pet.voice.wake.WakeRuntime
import com.jev.probe.security.SecretMigrationResult
import com.jev.probe.settings.ModelSettingsRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** One active pane owns audio; only an explicit press or a fresh wake ticket can start it. */
open class VoiceChatActivity : AppCompatActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var conversation: VoiceConversation
    private lateinit var sprite: PetSpriteView
    private lateinit var status: TextView
    private lateinit var partial: TextView
    private lateinit var hint: TextView
    private lateinit var level: ProgressBar
    private lateinit var start: Button
    private lateinit var end: Button
    private lateinit var history: LinearLayout
    private lateinit var historyTitle: TextView
    private lateinit var historyCard: LinearLayout
    private var renderedTurns: List<VoiceTurn>? = null
    private var renderedPhase: VoicePhase? = null
    private var resumed = false
    private var topResumed = false
    private var pendingWake: String? = null
    private var beginGeneration = 0L
    private var beginJob: Job? = null
    private var handingOff = false
    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val keyguard by lazy { getSystemService(KeyguardManager::class.java) }
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private var receiverRegistered = false
    private var modeListener: AudioManager.OnModeChangedListener? = null
    private val accent = Color.rgb(47, 105, 230)
    private val ink = Color.rgb(29, 47, 74)
    private val secondary = Color.rgb(89, 108, 132)
    private val backgroundColor = Color.rgb(246, 249, 255)

    private val interruptions = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF || !allowed())
                stopForInterruption()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildPage()
        conversation = createConversation(scope, ::allowed)
        render(conversation.state.value)
        takeWakeIntent(intent, restoring = savedInstanceState != null)
        scope.launch { conversation.state.collect(::render) }
        ContextCompat.registerReceiver(this, interruptions,
            IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                addAction(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
        if (Build.VERSION.SDK_INT >= 31) {
            modeListener = AudioManager.OnModeChangedListener { mode ->
                if (mode != AudioManager.MODE_NORMAL) scope.launch { stopForInterruption() }
            }.also { audio.addOnModeChangedListener(mainExecutor, it) }
        }
    }

    protected open fun createConversation(scope: CoroutineScope, allowed: () -> Boolean): VoiceConversation {
        val runtime = ModelSettingsRuntime.get(this)
        // Both audio callbacks enter the same main dispatcher as the state machine.
        val interrupted = { scope.launch { stopForInterruption() }; Unit }
        val recognizer = SherpaVoiceRecognizer(this, onInterruption = interrupted)
        val checkedRecognizer = object : VoiceRecognizer by recognizer {
            override suspend fun prepare() {
                try {
                    if (runtime.prepare() !is SecretMigrationResult.Ready)
                        throw VoiceException(VoiceProblem.CONFIGURATION)
                    val endpoint = runtime.provider.endpoint(ModelRoute.REPLY)
                    if (endpoint.url.isBlank() || endpoint.model.isBlank() || endpoint.key.isBlank())
                        throw VoiceException(VoiceProblem.CONFIGURATION)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    throw VoiceException(VoiceProblem.CONFIGURATION)
                }
                recognizer.prepare()
            }
        }
        return VoiceConversation(scope, checkedRecognizer,
            AndroidVoiceSpeaker(this, onInterruption = interrupted),
            OpenAiVoiceDialogue(runtime.provider), allowed,
            log = { android.util.Log.i("PET_VOICE", it) })
    }

    private fun foregroundReady() = resumed && topResumed && lifecycle.currentState == Lifecycle.State.RESUMED

    private fun allowed(): Boolean = runCatching {
        foregroundReady() && power.isInteractive && VoiceCaptureGate.shared.isSafe &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
            !keyguard.isKeyguardLocked && !keyguard.isDeviceLocked &&
            audio.mode == AudioManager.MODE_NORMAL && !audio.isMicrophoneMute
    }.getOrDefault(false)

    private fun startOrInterrupt() {
        if (!foregroundReady() || beginJob != null) return
        discardPendingWake()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            hint.setIfChanged("需要麦克风权限，授权后再点击开始聊天")
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MICROPHONE_REQUEST)
            return
        }
        if (!allowed()) {
            hint.setIfChanged("请保持亮屏并解锁，结束通话或录音、解除静音后再试")
            return
        }
        val id = ++beginGeneration
        val interruptSpeech = conversation.state.value.phase == VoicePhase.SPEAKING
        handingOff = true
        render(conversation.state.value)
        // Install the job before it starts: an immediate handoff must not leave a completed job
        // assigned after its finally block, and repeated presses must share one physical barrier.
        beginJob = scope.launch(start = CoroutineStart.LAZY) {
            var message: String? = null
            try {
                WakeWordService.stopAndAwait(this@VoiceChatActivity)
                currentCoroutineContext().ensureActive()
                if (id != beginGeneration) return@launch
                if (!allowed()) {
                    message = "对话未开始，保持亮屏并确认麦克风可用后再试"
                    return@launch
                }
                if (interruptSpeech) conversation.interrupt() else conversation.start()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = "待命麦克风暂未安全释放，请停止其他录音或退出应用后再试"
            } finally {
                // A retired request may finish after a newer request. It cannot change that UI.
                if (id == beginGeneration) {
                    beginJob = null
                    handingOff = false
                    render(conversation.state.value)
                    message?.let { hint.setIfChanged(it) }
                }
            }
        }
        beginJob?.start()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeWakeIntent(intent)
        tryWakeStart()
    }

    private fun takeWakeIntent(source: Intent?, restoring: Boolean = false) {
        val value = runCatching { source?.getStringExtra(EXTRA_WAKE_TOKEN) }.getOrNull()
        source?.removeExtra(EXTRA_WAKE_TOKEN)
        if (pendingWake != value) discardPendingWake()
        if (value.isNullOrBlank()) return
        if (restoring || beginJob != null || conversation.state.value.phase !in setOf(VoicePhase.IDLE, VoicePhase.ERROR)) {
            // A replay/new notification must not interrupt an already-running conversation.
            WakeRuntime.session.discardWake(value)
            return
        }
        pendingWake = value
    }

    private fun tryWakeStart() {
        val value = pendingWake ?: return
        if (!foregroundReady()) return
        pendingWake = null
        if (!allowed() || beginJob != null || conversation.state.value.phase !in setOf(VoicePhase.IDLE, VoicePhase.ERROR)) {
            WakeRuntime.session.discardWake(value)
            return
        }
        // KWS issues this ticket only after releasing capture. Calling stopAndAwait here would
        // erase its READY acknowledgement; the native shared capture gate still protects ASR.
        if (WakeRuntime.session.consumeWake(value)) conversation.start(WAKE_GREETING)
    }

    private fun discardPendingWake() {
        val value = pendingWake
        pendingWake = null
        if (value != null) WakeRuntime.session.discardWake(value)
    }

    private fun invalidateBegin() {
        beginGeneration++
        val previous = beginJob
        beginJob = null
        handingOff = false
        previous?.cancel()
        discardPendingWake()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != MICROPHONE_REQUEST) return
        // Permission callbacks acknowledge consent; only another button press starts audio.
        discardPendingWake()
        val granted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        hint.setIfChanged(if (granted) "麦克风已准备好，点击开始聊天" else "未获得麦克风权限，可以再次点击授权")
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        sprite.pauseAnimations(false)
        tryWakeStart()
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        topResumed = isTopResumedActivity
        // Split-screen Activities can both remain RESUMED; only the active pane owns audio.
        if (!isTopResumedActivity) stopForInterruption() else tryWakeStart()
    }

    override fun onPause() {
        resumed = false
        topResumed = false
        stopForInterruption()
        sprite.pauseAnimations(true)
        super.onPause()
    }

    override fun onStop() {
        topResumed = false
        stopForInterruption()
        super.onStop()
    }

    override fun onDestroy() {
        resumed = false
        topResumed = false
        invalidateBegin()
        if (receiverRegistered) unregisterReceiver(interruptions)
        if (Build.VERSION.SDK_INT >= 31) modeListener?.let(audio::removeOnModeChangedListener)
        conversation.close()
        scope.cancel()
        sprite.detach()
        super.onDestroy()
    }

    private fun stopForInterruption() {
        invalidateBegin()
        if (!::conversation.isInitialized || isDestroyed) return
        conversation.stop()
        render(conversation.state.value)
        hint.setIfChanged("对话已暂停，准备好后点击继续聊")
    }

    private fun buildPage() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        val root = column().apply { setBackgroundColor(backgroundColor) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(dp(20) + bars.left, dp(8) + bars.top, dp(20) + bars.right, dp(12) + bars.bottom)
            insets
        }
        root.setPadding(dp(20), dp(8), dp(20), dp(12))
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(button("‹", false).apply {
            textSize = 28f
            minHeight = dp(48); minimumHeight = dp(48)
            setPadding(0, 0, 0, dp(2))
            contentDescription = "返回，结束语音对话"
            setOnClickListener { stopForInterruption(); finish() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        header.addView(column().apply {
            setPadding(dp(10), 0, 0, 0)
            addView(label("和皮崽聊聊", 19f, ink).apply { setTypeface(typeface, Typeface.BOLD) })
            addView(label("说一句，我就陪你接一句", 12f, secondary))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)

        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        val content = column().apply { setPadding(0, dp(18), 0, dp(18)) }
        val hero = card(Color.rgb(234, 242, 255), 28).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(18), dp(20), dp(20))
        }
        val stage = FrameLayout(this)
        stage.addView(View(this).apply { background = rounded(Color.WHITE, 90) },
            FrameLayout.LayoutParams(dp(146), dp(146), Gravity.CENTER))
        sprite = PetSpriteView(this)
        stage.addView(sprite, FrameLayout.LayoutParams(dp(160), dp(160), Gravity.CENTER))
        hero.addView(stage, LinearLayout.LayoutParams(dp(174), dp(174)))
        status = label("", 20f, ink).apply {
            tag = "voice_status"; gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        hero.addView(status)
        hint = label("", 13f, secondary).apply {
            tag = "voice_hint"; gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(12))
        }
        hero.addView(hint)
        level = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            tag = "voice_level"; max = 1000
            progressTintList = ColorStateList.valueOf(accent)
            indeterminateTintList = ColorStateList.valueOf(accent)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        hero.addView(level, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(5)))
        partial = label("", 16f, ink).apply {
            tag = "voice_partial"; gravity = Gravity.CENTER
            minHeight = dp(46); setPadding(0, dp(14), 0, 0)
            setTextIsSelectable(true)
        }
        hero.addView(partial)
        content.addView(hero)
        content.addView(button("呼叫待命", false).apply {
            tag = "voice_wake"
            contentDescription = "呼叫待命，结束当前对话并打开待命控制"
            setOnClickListener {
                stopForInterruption()
                startActivity(Intent(this@VoiceChatActivity, WakeWordActivity::class.java))
            }
        }, spaced(12))
        historyCard = card(Color.WHITE, 22).apply {
            setPadding(dp(16), dp(16), dp(16), dp(8))
            layoutParams = spaced(16)
        }
        historyTitle = label("", 13f, secondary)
        historyCard.addView(historyTitle)
        history = column().apply { tag = "voice_history" }
        historyCard.addView(history)
        content.addView(historyCard)
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        start = button("开始聊天", true).apply { tag = "voice_start"; setOnClickListener { startOrInterrupt() } }
        controls.addView(start, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        end = button("结束对话", false).apply { tag = "voice_stop"; setOnClickListener { stopForInterruption() } }
        controls.addView(end, LinearLayout.LayoutParams(dp(108), ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
        root.addView(controls)
        root.addView(label("语音在本机识别，不保存录音。文字会发给已配置的回复接口；最近 6 轮只留在当前页面，关闭页面清除。", 12f, secondary).apply {
            tag = "voice_privacy"; setPadding(dp(2), dp(12), dp(2), 0)
        })
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }

    private fun render(state: VoiceState) {
        status.setIfChanged(if (handingOff) "正在交接" else when (state.phase) {
            VoicePhase.IDLE -> "准备好陪你聊"
            VoicePhase.PREPARING -> "正在准备声音"
            VoicePhase.LISTENING -> "正在听你说"
            VoicePhase.THINKING -> "皮崽想一想"
            VoicePhase.SPEAKING -> "皮崽正在说"
            VoicePhase.ERROR -> "这次没聊成"
        })
        hint.setIfChanged(if (handingOff) "正在关闭待命，等待麦克风安全释放" else when (state.phase) {
            VoicePhase.IDLE -> if (state.silent) "刚刚没听到你，点击继续聊就好" else "点击开始，自然说话就好"
            VoicePhase.PREPARING -> "第一次准备可能需要一小会儿"
            VoicePhase.LISTENING -> "说完停一停，我就会接着回答"
            VoicePhase.THINKING -> "听见了，让我想一想"
            VoicePhase.SPEAKING -> "想接话，随时点击下面的打断按钮"
            VoicePhase.ERROR -> problemText(state.problem)
        })
        partial.setIfChanged(state.partial)
        level.isIndeterminate = handingOff || state.phase == VoicePhase.PREPARING || state.phase == VoicePhase.THINKING
        if (!level.isIndeterminate) level.progress = if (state.phase == VoicePhase.LISTENING) (state.level * 1000).roundToInt() else 0
        level.visibility = if (!handingOff && (state.phase == VoicePhase.IDLE || state.phase == VoicePhase.ERROR)) View.INVISIBLE else View.VISIBLE
        start.setIfChanged(if (handingOff) "正在交接…" else when (state.phase) {
            VoicePhase.SPEAKING -> "打断，我来说"
            VoicePhase.LISTENING -> "正在聆听"
            VoicePhase.PREPARING -> "正在准备…"
            VoicePhase.THINKING -> "正在想…"
            VoicePhase.ERROR -> "再试一次"
            VoicePhase.IDLE -> if (state.silent || state.turns.isNotEmpty()) "继续聊" else "开始聊天"
        })
        start.isEnabled = !handingOff && state.phase in setOf(VoicePhase.IDLE, VoicePhase.ERROR, VoicePhase.SPEAKING)
        end.isEnabled = handingOff || state.phase !in setOf(VoicePhase.IDLE, VoicePhase.ERROR)
        val visualPhase = if (handingOff) VoicePhase.PREPARING else state.phase
        if (renderedPhase != visualPhase) {
            renderedPhase = visualPhase
            sprite.show(when (visualPhase) {
                VoicePhase.LISTENING -> PetAnimation.CURIOUS
                VoicePhase.PREPARING, VoicePhase.THINKING -> PetAnimation.THINKING_POSE
                VoicePhase.SPEAKING -> PetAnimation.HAPPY
                VoicePhase.ERROR -> PetAnimation.CONCERNED
                VoicePhase.IDLE -> PetAnimation.IDLE
            })
        }
        // Level/partial callbacks are frequent; rebuilding bubbles would jump scrolling and TalkBack.
        val turns = state.turns.takeLast(6)
        if (renderedTurns != turns) {
            renderedTurns = turns
            historyCard.visibility = if (turns.isEmpty()) View.GONE else View.VISIBLE
            historyTitle.setIfChanged("这一页的对话 · ${turns.size}/6")
            history.removeAllViews()
            turns.forEach { turn ->
                addBubble("你", turn.user, true)
                addBubble("皮崽", turn.assistant, false)
            }
        }
    }

    private fun problemText(problem: VoiceProblem?): String = when (problem) {
        VoiceProblem.PERMISSION -> "麦克风暂不可用，请检查权限、解锁和通话状态后再试"
        VoiceProblem.CONFIGURATION -> "请先在设置中配置回复模型，再回来开始聊天"
        VoiceProblem.SPEAKER -> "中文朗读暂不可用，请到系统语音设置安装离线中文声音后重试"
        VoiceProblem.RECOGNIZER -> "暂时没能听清，请检查麦克风后再试一次"
        VoiceProblem.MODEL -> "回复暂时没接上，请检查网络后再试"
        VoiceProblem.TIMEOUT -> "这次等得有点久，点击再试一次"
        VoiceProblem.AUDIO_BUSY -> "声音正被占用，结束通话或播放后再试"
        null -> "暂时无法对话，点击再试一次"
    }

    private fun addBubble(who: String, text: String, user: Boolean) {
        history.addView(column().apply {
            background = rounded(if (user) Color.rgb(241, 245, 251) else Color.rgb(233, 242, 255), 16)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(label(who, 11f, secondary))
            addView(label(text, 15f, ink).apply { setPadding(0, dp(4), 0, 0); setTextIsSelectable(true) })
        }, spaced(10).apply { if (user) leftMargin = dp(24) else rightMargin = dp(24) })
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun card(color: Int, radius: Int) = column().apply { background = rounded(color, radius) }
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(radius).toFloat() }
    private fun label(value: String, size: Float, color: Int) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); setLineSpacing(dp(2).toFloat(), 1f)
    }
    private fun button(value: String, primary: Boolean) = Button(this).apply {
        text = value; textSize = 15f; isAllCaps = false
        minHeight = dp(54); minimumHeight = dp(54); minWidth = 0; minimumWidth = 0
        setPadding(dp(10), dp(10), dp(10), dp(10))
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(secondary, if (primary) Color.WHITE else accent)))
        background = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), rounded(Color.rgb(225, 233, 245), 18))
            addState(intArrayOf(), RippleDrawable(ColorStateList.valueOf(Color.argb(40, 47, 105, 230)),
                rounded(if (primary) accent else Color.rgb(230, 238, 251), 18), null))
        }
        backgroundTintList = null
    }
    private fun TextView.setIfChanged(value: String) { if (text.toString() != value) text = value }
    private fun spaced(top: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(top); bottomMargin = dp(8) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    companion object {
        const val EXTRA_WAKE_TOKEN = "com.jev.probe.extra.WAKE_TOKEN"
        private const val WAKE_GREETING = "我在，耳朵竖好啦，你说。"
        private const val MICROPHONE_REQUEST = 710
    }
}

package com.jev.probe

import android.Manifest
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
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
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import com.jev.probe.pet.core.PetAnimation
import com.jev.probe.pet.overlay.PetSpriteView
import com.jev.probe.pet.voice.VoiceCaptureGate
import com.jev.probe.pet.voice.wake.WakePhase
import com.jev.probe.pet.voice.wake.WakeRuntime
import com.jev.probe.pet.voice.wake.WakeState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Consent is a button press in the active pane, never a stored preference or permission callback. */
open class WakeWordActivity : AppCompatActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val session get() = WakeRuntime.session
    private var resumed = false
    private var topResumed = false
    private lateinit var sprite: PetSpriteView
    private lateinit var status: TextView
    private lateinit var hint: TextView
    private lateinit var start: Button
    private lateinit var stop: Button
    private var renderedPhase: WakePhase? = null
    private val accent = Color.rgb(47, 105, 230)
    private val ink = Color.rgb(29, 47, 74)
    private val secondary = Color.rgb(89, 108, 132)
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildPage()
        // Creating a quiet channel does not request consent or publish a notification.
        runCatching {
            if (notifications.getNotificationChannel(WakeWordService.CHANNEL_ID) == null) {
                notifications.createNotificationChannel(NotificationChannel(WakeWordService.CHANNEL_ID,
                    "皮崽呼叫待命", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "亮屏待命状态、停止按钮与继续聊天入口"
                    setSound(null, null)
                    enableVibration(false)
                })
            }
        }
        render(session.state.value)
        scope.launch { session.state.collect(::render) }
    }

    private fun foregroundReady(): Boolean = resumed && topResumed && lifecycle.currentState == Lifecycle.State.RESUMED

    private fun hardwareReady(): Boolean = runCatching {
        val keyguard = getSystemService(KeyguardManager::class.java)
        val audio = getSystemService(AudioManager::class.java)
        getSystemService(PowerManager::class.java).isInteractive &&
            !keyguard.isKeyguardLocked && !keyguard.isDeviceLocked &&
            audio.mode == AudioManager.MODE_NORMAL && !audio.isMicrophoneMute && VoiceCaptureGate.shared.isSafe
    }.getOrDefault(false)

    private fun notificationPermission(): Boolean = Build.VERSION.SDK_INT < 33 ||
        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun notificationsAllowed(): Boolean = runCatching {
        val channel = notifications.getNotificationChannel(WakeWordService.CHANNEL_ID)
        notificationPermission() && notifications.areNotificationsEnabled() &&
            channel != null && channel.importance != NotificationManager.IMPORTANCE_NONE
    }.getOrDefault(false)

    private fun startStandby() {
        if (!foregroundReady() || !hardwareReady()) {
            hint.setIfChanged("请在亮屏、解锁且无通话的当前页面开启，麦克风也需解除静音")
            return
        }
        val missing = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            missing += Manifest.permission.RECORD_AUDIO
        if (!notificationPermission()) missing += Manifest.permission.POST_NOTIFICATIONS
        if (missing.isNotEmpty()) {
            hint.setIfChanged("需要麦克风和通知权限，授权后请再次点击开启")
            requestPermissions(missing.toTypedArray(), PERMISSION_REQUEST)
            return
        }
        if (!notificationsAllowed()) {
            hint.setIfChanged("请先允许待命通知，通知里会提供停止和继续聊天入口")
            return
        }
        val owner = session.issueStart() ?: return
        try {
            ContextCompat.startForegroundService(this, Intent(this, WakeWordService::class.java)
                .setAction(WakeWordService.ACTION_ARM).putExtra(WakeWordService.EXTRA_OWNER, owner))
        } catch (_: Exception) {
            session.fail(owner, "暂时无法开启待命，请检查权限后再试")
        }
    }

    private fun stopStandby() {
        session.stop()
        runCatching { stopService(Intent(this, WakeWordService::class.java)) }.onFailure {
            hint.setIfChanged("正在关闭待命，请稍候")
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST)
            hint.setIfChanged("权限状态已更新，准备好后再次点击开启亮屏待命")
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        sprite.pauseAnimations(false)
    }

    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        topResumed = isTopResumedActivity
    }

    override fun onPause() {
        resumed = false
        topResumed = false
        sprite.pauseAnimations(true)
        // Leaving this controller is allowed; the explicit foreground-service session owns listening.
        super.onPause()
    }

    override fun onStop() { topResumed = false; super.onStop() }

    override fun onDestroy() {
        resumed = false
        topResumed = false
        scope.cancel()
        sprite.detach()
        super.onDestroy()
    }

    private fun buildPage() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        val root = column().apply { setBackgroundColor(Color.rgb(246, 249, 255)); setPadding(dp(20), dp(8), dp(20), dp(12)) }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(dp(20) + bars.left, dp(8) + bars.top, dp(20) + bars.right, dp(12) + bars.bottom)
            insets
        }
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(button("‹", false).apply {
                textSize = 28f; minHeight = dp(48); minimumHeight = dp(48); setPadding(0, 0, 0, dp(2))
                contentDescription = "返回，已开启的待命会继续"
                setOnClickListener { finish() }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(column().apply {
                setPadding(dp(10), 0, 0, 0)
                addView(label("呼叫皮崽", 19f, ink).apply { setTypeface(typeface, Typeface.BOLD) })
                addView(label("亮着屏，喊声名字", 12f, secondary))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        })
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = column().apply { setPadding(0, dp(18), 0, dp(18)) }
        content.addView(column().apply {
            background = rounded(Color.rgb(234, 242, 255), 28)
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(18), dp(20), dp(24))
            val stage = FrameLayout(this@WakeWordActivity)
            stage.addView(View(this@WakeWordActivity).apply { background = rounded(Color.WHITE, 90) },
                FrameLayout.LayoutParams(dp(146), dp(146), Gravity.CENTER))
            sprite = PetSpriteView(this@WakeWordActivity)
            stage.addView(sprite, FrameLayout.LayoutParams(dp(160), dp(160), Gravity.CENTER))
            addView(stage, LinearLayout.LayoutParams(dp(174), dp(174)))
            status = label("", 20f, ink).apply {
                tag = "wake_status"; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD)
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            addView(status)
            hint = label("", 13f, secondary).apply { tag = "wake_hint"; gravity = Gravity.CENTER; setPadding(0, dp(8), 0, 0) }
            addView(hint)
        })
        content.addView(column().apply {
            background = rounded(Color.WHITE, 22); setPadding(dp(16), dp(16), dp(16), dp(16))
            addView(label("亮屏待命 · 最多 30 分钟", 14f, ink).apply { setTypeface(typeface, Typeface.BOLD) })
            addView(label("切出页面仍会待命；锁屏、通话或主动关闭会停止。", 13f, secondary).apply { setPadding(0, dp(8), 0, 0) })
            addView(label("先喊“皮崽”，等听到回执再说话。结束聊天不会自动恢复待命。", 13f, secondary).apply { setPadding(0, dp(8), 0, 0) })
        }, spaced(16))
        content.addView(button("现在和皮崽聊聊", false).apply {
            tag = "wake_chat"; setOnClickListener { startActivity(Intent(this@WakeWordActivity, VoiceChatActivity::class.java)) }
        }, spaced(12))
        content.addView(button("待命通知设置", false).apply {
            tag = "wake_notifications"; setOnClickListener {
                runCatching { startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName).putExtra(Settings.EXTRA_CHANNEL_ID, WakeWordService.CHANNEL_ID)) }
                    .onFailure { this@WakeWordActivity.hint.setIfChanged("暂时打不开通知设置，请从系统设置中允许皮崽通知") }
            }
        }, spaced(8))
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        start = button("开启亮屏待命", true).apply { tag = "wake_start"; setOnClickListener { startStandby() } }
        controls.addView(start, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        stop = button("关闭待命", false).apply { tag = "wake_stop"; setOnClickListener { stopStandby() } }
        controls.addView(stop, LinearLayout.LayoutParams(dp(108), ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(10) })
        root.addView(controls)
        root.addView(label("仅在本机听名字，不持续转写、不保存录音、不上传音频。默认关闭，需你亲自开启。", 12f, secondary).apply {
            tag = "wake_privacy"; setPadding(dp(2), dp(12), dp(2), 0)
        })
        setContentView(root)
        ViewCompat.requestApplyInsets(root)
    }

    private fun render(state: WakeState) {
        status.setIfChanged(when (state.phase) {
            WakePhase.OFF -> "待命已关闭"
            WakePhase.ARMED -> "正在开启待命"
            WakePhase.PREPARING -> "正在准备耳朵"
            WakePhase.LISTENING -> "亮屏待命中"
            WakePhase.READY -> "听见啦，准备聊天"
            WakePhase.ERROR -> "待命没有开启"
        })
        hint.setIfChanged(if (state.phase == WakePhase.OFF) "开启后，亮屏时喊“皮崽”就能叫我" else state.message)
        val idle = state.phase == WakePhase.OFF || state.phase == WakePhase.ERROR
        start.isEnabled = idle
        stop.isEnabled = !idle
        if (renderedPhase != state.phase) {
            renderedPhase = state.phase
            sprite.show(when (state.phase) {
                WakePhase.OFF, WakePhase.ARMED -> PetAnimation.IDLE
                WakePhase.PREPARING -> PetAnimation.THINKING_POSE
                WakePhase.LISTENING -> PetAnimation.CURIOUS
                WakePhase.READY -> PetAnimation.HAPPY
                WakePhase.ERROR -> PetAnimation.CONCERNED
            })
        }
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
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
    private fun spaced(top: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    companion object { private const val PERMISSION_REQUEST = 711 }
}

package com.jev.probe

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import com.jev.probe.capture.CaptureEnablementResult
import com.jev.probe.capture.CaptureStartupRetryResult
import com.jev.probe.pet.memory.KnowledgeServices
import com.jev.probe.pet.memory.MigrationResult
import com.jev.probe.settings.AppSettings
import com.jev.probe.settings.ModelSettingsRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal suspend fun executeCurrentCaptureToggle(
    generation: Long,
    currentGeneration: () -> Long,
    setEnabled: suspend () -> CaptureEnablementResult,
    publish: (CaptureEnablementResult) -> Unit
) {
    val result = setEnabled()
    if (generation == currentGeneration()) publish(result)
}

internal fun replaceReadinessRefresh(
    scope: CoroutineScope,
    current: Job?,
    block: suspend CoroutineScope.() -> Unit
): Job {
    current?.cancel()
    return scope.launch(block = block)
}

internal data class MainReadinessSnapshot(
    val prerequisitesReady: Boolean,
    val hasJudgeKey: Boolean,
    val runtimeStartFailed: Boolean = false
)

internal suspend fun executeCurrentReadinessRefresh(
    generation: Long,
    currentGeneration: () -> Long,
    retryStartup: suspend (() -> Boolean) -> CaptureStartupRetryResult,
    hasJudgeKey: () -> Boolean,
    publish: (MainReadinessSnapshot?) -> Unit
) {
    currentCoroutineContext().ensureActive()
    if (generation != currentGeneration()) return
    publish(null)
    val migration = retryStartup { generation == currentGeneration() }
    currentCoroutineContext().ensureActive()
    val snapshot = MainReadinessSnapshot(
        prerequisitesReady = migration.migration !is MigrationResult.Failed,
        hasJudgeKey = hasJudgeKey(),
        runtimeStartFailed = migration.runtimeStartFailed
    )
    if (generation == currentGeneration()) publish(snapshot)
}

/**
 * Home / setup screen. Card-based layout with a live readiness summary, a
 * guided permission checklist (each row reflects its real granted state), a
 * prominent on/off switch, and a link to settings.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var appSettings: AppSettings
    private lateinit var modelSettings: ModelSettingsRuntime
    private lateinit var knowledgeServices: KnowledgeServices
    private lateinit var container: LinearLayout
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var readinessSnapshot: MainReadinessSnapshot? = null
    private var readinessGeneration = 0L
    private var readinessRefresh: Job? = null
    private var toggleBusy = false
    private var toggleGeneration = 0L
    private val a11yComponent =
        "com.jev.probe/com.google.android.accessibility.selecttospeak.SelectToSpeakService"

    private val accent = Color.parseColor("#3A7AFE")
    private val green = Color.parseColor("#16A34A")
    private val red = Color.parseColor("#DC2626")
    private val ink = Color.parseColor("#111827")
    private val sub = Color.parseColor("#6B7280")

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Existing home-screen shortcuts still target MainActivity after an upgrade.
        if (intent.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            startActivity(Intent(this, com.jev.probe.play.PlayActivity::class.java))
            finish()
            return
        }
        appSettings = AppSettings(this)
        modelSettings = ModelSettingsRuntime.get(this)
        knowledgeServices = KnowledgeServices.get(applicationContext)
        window.decorView.setBackgroundColor(Color.parseColor("#F2F3F5"))

        val scroll = ScrollView(this)
        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(28))
        }
        container.padForSystemBars()   // edge-to-edge: keep the title off the status bar
        scroll.addView(container)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing) refreshReadiness()
    }

    private fun refreshReadiness() {
        val generation = ++readinessGeneration
        readinessRefresh = replaceReadinessRefresh(scope, readinessRefresh) {
            executeCurrentReadinessRefresh(
                generation = generation,
                currentGeneration = { readinessGeneration },
                retryStartup = knowledgeServices::retryCaptureStartup,
                hasJudgeKey = modelSettings.provider::hasJudgeKey
            ) { snapshot ->
                readinessSnapshot = snapshot
                if (isUiActive()) build()
            }
        }
    }

    private fun build() {
        container.removeAllViews()

        container.addView(text("皮崽设置", 24f, ink, bold = true))
        container.addView(actionRow("回皮崽小窝", "摸摸头 · 戳肚子 · 抓包偷鱼 · 陪睡") {
            startActivity(Intent(this, com.jev.probe.play.PlayActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
            finish()
        })
        container.addView(text("在聊天 App 旁读对方消息（已支持微信、QQ、X、飞书），给出判断和候选回复。发送始终由你手动点。",
            13f, sub).apply { setPadding(0, dp(6), 0, dp(16)) })

        val a11y = isA11yEnabled()
        val overlay = Settings.canDrawOverlays(this)
        val readiness = readinessSnapshot
        val ready = a11y && overlay &&
            readiness?.prerequisitesReady == true && readiness.hasJudgeKey &&
            !readiness.runtimeStartFailed

        // Readiness card
        container.addView(statusCard(ready, a11y, overlay, readiness))
        container.addView(privacyHint())

        // Permission checklist
        container.addView(sectionLabel("权限设置"))
        container.addView(permCard("无障碍权限", "读取当前聊天窗口的消息文字", a11y) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        container.addView(permCard("悬浮窗权限", "在聊天窗口上方显示分析卡片", overlay) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        container.addView(permCard("自启动 + 省电无限制", "小米/HyperOS 必做，否则服务被冻结、读不到消息", null) {
            runCatching {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }
        })

        // Actions
        container.addView(sectionLabel("其他"))
        container.addView(actionRow("和皮崽说话", "本地识别 · 连续语音聊天 · 随时打断") {
            startActivity(Intent(this, VoiceChatActivity::class.java))
        })
        container.addView(actionRow("呼叫皮崽", "亮屏时听名字 · 最多 30 分钟 · 默认关闭") {
            startActivity(Intent(this, WakeWordActivity::class.java))
        })
        container.addView(actionRow("设置", "密钥 · 模型 · 关系 · 透明度 · 会话白名单") {
            startActivity(Intent(this, SettingsActivity::class.java))
        })

        // Master toggle
        val requestedEnabled = appSettings.enabled
        val toggle = bigToggle(
            requestedEnabled = requestedEnabled,
            runtimeActive = knowledgeServices.captureFence.current != null
        )
        if (toggleBusy) {
            toggle.isEnabled = false
            toggle.alpha = 0.65f
            toggle.text = "正在切换助手状态…"
        }
        toggle.setOnClickListener {
            requestCaptureEnabled(!requestedEnabled)
        }
        container.addView(toggle)
    }

    private fun requestCaptureEnabled(enabled: Boolean) {
        if (toggleBusy) return
        toggleBusy = true
        val generation = ++toggleGeneration
        build()
        scope.launch {
            executeCurrentCaptureToggle(
                generation = generation,
                currentGeneration = { toggleGeneration },
                setEnabled = { knowledgeServices.captureEnablement.setEnabled(enabled) }
            ) { result ->
                toggleBusy = false
                if (isUiActive()) {
                    build()
                    val message = when (result) {
                        is CaptureEnablementResult.Applied -> when {
                            !result.enabled -> "助手已关闭"
                            result.runtimeActive -> "助手已开启"
                            else -> "已保存开启状态，运行条件就绪后会自动启动"
                        }
                        CaptureEnablementResult.Blocked -> "本地数据正在安全恢复，请稍后再试"
                        CaptureEnablementResult.SaveFailed -> "助手开关未保存，请重试"
                        is CaptureEnablementResult.RuntimeFailed -> if (result.enabled) {
                            "已保存开启状态，但助手暂未启动"
                        } else {
                            "已保存关闭状态，但后台尚未完全停止，请重试"
                        }
                    }
                    Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun isUiActive(): Boolean =
        !isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    // ---------------------------------------------------------------- cards

    private fun statusCard(
        ready: Boolean,
        a11y: Boolean,
        overlay: Boolean,
        readiness: MainReadinessSnapshot?
    ): View {
        val c = cardBox()
        val checking = readiness == null
        val statusColor = when {
            ready -> green
            checking -> accent
            else -> red
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(dot(statusColor).apply {
            (layoutParams as LinearLayout.LayoutParams).rightMargin = dp(10)
        })
        val statusText = when {
            ready -> "已就绪，可以用了"
            checking -> "正在检查运行条件…"
            else -> "尚未就绪"
        }
        head.addView(text(statusText, 16f, if (ready) green else ink, bold = true))
        c.addView(head)
        c.addView(checkLine("无障碍", a11y))
        c.addView(checkLine("悬浮窗", overlay))
        c.addView(checkLine(
            "本地数据",
            readiness?.prerequisitesReady,
            okWord = "已就绪",
            noWord = "未就绪"
        ))
        c.addView(checkLine("密钥", readiness?.hasJudgeKey, okWord = "已设", noWord = "未设"))
        if (readiness?.runtimeStartFailed == true) {
            c.addView(checkLine("助手启动", false, noWord = "失败"))
        }
        // History recording is opt-in (off by default). Mention it here, never block on it.
        if (!appSettings.contextEnabled) {
            c.addView(text("关联上下文未开启，可在设置里开启", 12f, sub).apply {
                setPadding(0, dp(8), 0, 0)
            })
        }
        return c
    }

    /** One tappable line under the readiness card, opening the privacy policy page. */
    private fun privacyHint(): View = text("读取的聊天内容只发往你自己配置的接口 · 隐私政策", 11f, sub).apply {
        setPadding(dp(2), dp(8), 0, 0)
        setOnClickListener { openUrl(PRIVACY_URL) }
    }

    /** Opens an external link; swallows the failure with a toast rather than crashing. */
    private fun openUrl(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            Toast.makeText(this, "打不开浏览器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun checkLine(
        label: String,
        ok: Boolean?,
        okWord: String = "已开",
        noWord: String = "未开"
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(5), 0, 0)
        }
        val symbol = when (ok) { true -> "✓"; false -> "✗"; null -> "…" }
        val color = when (ok) { true -> green; false -> red; null -> accent }
        val value = when (ok) { true -> okWord; false -> noWord; null -> "检查中" }
        row.addView(text(symbol, 14f, color, bold = true).apply {
            width = dp(22)
        })
        row.addView(text(label + value, 13f, sub))
        return row
    }

    private fun permCard(title: String, desc: String, granted: Boolean?, onClick: () -> Unit): View {
        val c = cardBox()
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        left.addView(text(title, 15f, ink, bold = true))
        left.addView(text(desc, 12f, sub).apply { setPadding(0, dp(3), 0, 0) })
        if (granted == true) left.addView(text("✓ 已开启", 12f, green, bold = true).apply { setPadding(0, dp(4), 0, 0) })
        row.addView(left)
        row.addView(btn(if (granted == true) "已开启" else "去开启", granted != true, onClick))
        c.addView(row)
        return c
    }

    private fun actionRow(title: String, desc: String, onClick: () -> Unit): View {
        val c = cardBox()
        c.setOnClickListener { onClick() }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        left.addView(text(title, 15f, ink, bold = true))
        left.addView(text(desc, 12f, sub).apply { setPadding(0, dp(3), 0, 0) })
        row.addView(left)
        row.addView(text("›", 22f, sub))
        c.addView(row)
        return c
    }

    private fun bigToggle(requestedEnabled: Boolean, runtimeActive: Boolean): TextView {
        val active = requestedEnabled && runtimeActive
        return TextView(this).apply {
            text = when {
                active -> "助手已开启 · 点击关闭"
                requestedEnabled -> "助手待启动 · 点击关闭"
                else -> "助手已关闭 · 点击开启"
            }
            textSize = 15f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (active) Color.WHITE else accent)
            background = roundBg(dp(14), if (active) accent else Color.WHITE, stroke = !active)
            setPadding(dp(16), dp(15), dp(16), dp(15))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(18) }
        }
    }

    // ---------------------------------------------------------------- atoms

    private fun cardBox(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = roundBg(dp(14), Color.WHITE)
        setPadding(dp(14), dp(13), dp(14), dp(13))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(10) }
    }

    private fun sectionLabel(t: String) = text(t, 12f, sub, bold = true).apply {
        setPadding(dp(2), dp(18), 0, dp(2))
    }

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun dot(color: Int) = View(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(color) }
        layoutParams = LinearLayout.LayoutParams(dp(10), dp(10))
    }

    private fun btn(label: String, enabled: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 13f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD)
        setTextColor(if (enabled) Color.WHITE else sub)
        background = roundBg(dp(10), if (enabled) accent else Color.parseColor("#E5E7EB"))
        setPadding(dp(16), dp(8), dp(16), dp(8))
        if (enabled) setOnClickListener { onClick() }
    }

    private fun roundBg(radius: Int, color: Int, stroke: Boolean = false) = GradientDrawable().apply {
        cornerRadius = radius.toFloat(); setColor(color)
        if (stroke) setStroke(dp(1), accent)
    }

    private fun isA11yEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return enabled.contains(a11yComponent)
    }

    override fun onPause() {
        readinessGeneration++
        readinessRefresh?.cancel()
        readinessRefresh = null
        super.onPause()
    }

    override fun onDestroy() {
        readinessGeneration++
        readinessRefresh?.cancel()
        readinessRefresh = null
        toggleGeneration++
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val PRIVACY_URL = "https://chatjevs.com/privacy.html"
    }
}

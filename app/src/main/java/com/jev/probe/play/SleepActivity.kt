package com.jev.probe.play

import com.jev.probe.R

import android.app.Activity
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.SeekBar
import kotlin.math.cos
import kotlin.math.min

private const val SLEEP_DURATION = 180_000L
private val Night = 0xFF171E27.toInt()
private val Moon = 0xFFF8DFC0.toInt()

private fun breathExpansion(elapsed: Long): Float {
    val position = elapsed.coerceAtLeast(0) % 9_000L
    return if (position < 4_000L) ((1.0 - cos(Math.PI * position / 4_000.0)) / 2).toFloat()
        else ((1.0 + cos(Math.PI * (position - 4_000) / 5_000.0)) / 2).toFloat()
}

class SleepActivity : Activity() {
    private lateinit var scene: SleepScene
    private lateinit var status: TextView
    private lateinit var guide: TextView
    private lateinit var toggle: android.widget.Button
    private val ui = Handler(Looper.getMainLooper())
    private var deadline: Long? = null
    private var previousBrightness: Float? = null
    private var startedAt = 0L
    private var lampBrightness = .18f
    private val tick = object : Runnable {
        override fun run() {
            val end = deadline ?: return
            val remaining = end - SystemClock.elapsedRealtime()
            if (remaining <= 0L) {
                stop("皮崽睡着啦。晚安。", fade = true)
                return
            }
            val seconds = (remaining + 999L) / 1000L
            status.text = "%d:%02d · 跟着舒服的节奏就好".format(seconds / 60, seconds % 60)
            val inhaling = (SystemClock.uptimeMillis() - startedAt) % 9_000L < 4_000L
            guide.text = if (inhaling) "吸气 · 光圈慢慢变亮" else "呼气 · 跟着光圈慢慢放松"
            ui.postDelayed(this, minOf(200L, remaining))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Night)
        }
        fitInsets(root, darkIcons = false)
        val stack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(13), dp(20), dp(16))
        }
        root.addView(stack, LinearLayout.LayoutParams(-1, -1))
        stack.addView(action("‹  回小窝") { finish() })
        stack.addView(text("陪皮崽睡", 26f, Moon, true).apply {
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) })
        status = text("3 分钟 · 静音", 14f, 0xFFC9B69D.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(5), 0, 0)
        }
        stack.addView(status)
        guide = text("灯光变亮时吸气，变暗时呼气", 16f, Moon).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, 0)
        }
        stack.addView(guide)
        scene = SleepScene(this)
        stack.addView(scene, LinearLayout.LayoutParams(-1, 0, 1f))
        stack.addView(text("看它慢慢呼吸，也可以轻轻闭上眼。", 14f, Moon).apply {
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(12))
        })
        val brightnessRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        brightnessRow.addView(text("微光亮度", 12f, Moon))
        brightnessRow.addView(SeekBar(this).apply {
            max = 100
            progress = 50
            contentDescription = "呼吸灯亮度，仅调整当前页面"
            progressTintList = android.content.res.ColorStateList.valueOf(Moon)
            thumbTintList = android.content.res.ColorStateList.valueOf(Moon)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    lampBrightness = .06f + progress * .0024f
                    if (deadline != null) window.attributes = window.attributes.apply { screenBrightness = lampBrightness }
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginStart = dp(12) })
        stack.addView(brightnessRow)
        toggle = action("开始 · 3 分钟") {
            if (deadline != null) stop("已结束，随时可以再来。") else start()
        }
        stack.addView(toggle, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
    }

    private fun start() {
        if (previousBrightness == null) previousBrightness = window.attributes.screenBrightness
        window.addFlags(FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply { screenBrightness = lampBrightness }
        val started = SystemClock.uptimeMillis()
        startedAt = started
        scene.begin(started)
        toggle.text = "结束"
        deadline = SystemClock.elapsedRealtime() + SLEEP_DURATION
        tick.run()
    }

    private fun stop(message: String, fade: Boolean = false) {
        ui.removeCallbacks(tick)
        deadline = null
        window.clearFlags(FLAG_KEEP_SCREEN_ON)
        if (!fade) restoreBrightness()
        scene.end(fade)
        status.text = message
        guide.text = if (fade) "晚安，皮崽陪着你。" else "灯光变亮时吸气，变暗时呼气"
        toggle.text = "开始 · 3 分钟"
    }

    override fun onPause() {
        if (deadline != null) stop("已结束，随时可以再来。")
        else if (::scene.isInitialized) scene.end(false)
        restoreBrightness()
        super.onPause()
    }

    private fun restoreBrightness() {
        previousBrightness?.let { original ->
            window.attributes = window.attributes.apply { screenBrightness = original }
        }
        previousBrightness = null
    }
}

private class SleepScene(context: Context) : View(context) {
    private val sleeping = BitmapFactory.decodeResource(resources, R.drawable.play_sleep)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dst = RectF()
    private var started: Long? = null
    private var fadedAt: Long? = null
    private var finished = false
    private var glow: Shader? = null

    fun begin(now: Long) {
        started = now
        fadedAt = null
        finished = false
        invalidate()
    }

    fun end(fade: Boolean) {
        if (fade) {
            fadedAt = SystemClock.uptimeMillis()
            finished = true
        } else {
            fadedAt = null
        }
        started = null
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        glow = RadialGradient(w / 2f, h * .50f, min(w, h).coerceAtLeast(1) * .58f,
            intArrayOf(0xFFFFD8A7.toInt(), 0xFFC78B55.toInt(), Color.TRANSPARENT),
            floatArrayOf(0f, .50f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val elapsed = started?.let { now - it }
        val fade = fadedAt?.let { (1f - (now - it) / 650f).coerceIn(0f, 1f) }
        val phase = elapsed?.let(::breathExpansion) ?: .20f
        val visibility = fade ?: if (finished) 0f else 1f
        val light = (.28f + .61f * phase) * visibility
        val w = min(width * .68f, height * .85f)
        val h = w * sleeping.height / sleeping.width
        val floor = height * .53f + h / 2
        dst.set((width - w) / 2, floor - h, (width + w) / 2, floor)
        canvas.save()
        val glowScale = .68f + .38f * phase
        canvas.scale(glowScale, glowScale, width / 2f, height * .50f)
        paint.shader = glow
        paint.alpha = (255 * light).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null
        canvas.restore()
        // A distinct moving ring stays readable at low screen brightness.
        val radius = min(width, height) * (.27f + .19f * phase)
        paint.style = Paint.Style.STROKE
        paint.color = Moon
        paint.strokeWidth = context.dp(2).toFloat()
        paint.alpha = ((120 + 120 * phase) * visibility).toInt()
        canvas.drawCircle(width / 2f, height * .50f, radius, paint)
        paint.strokeWidth = context.dp(9).toFloat()
        paint.alpha = ((12 + 29 * phase) * visibility).toInt()
        canvas.drawCircle(width / 2f, height * .50f, radius + context.dp(3), paint)
        paint.style = Paint.Style.FILL
        paint.alpha = if (finished) (125 + 103 * (fade ?: 0f)).toInt() else 218
        canvas.save()
        canvas.scale(1f + phase * .008f, 1f + phase * .022f, width / 2f, floor)
        canvas.drawBitmap(sleeping, null, dst, paint)
        canvas.restore()
        if (elapsed != null || (fade != null && fade > 0f)) postInvalidateDelayed(40)
    }
}

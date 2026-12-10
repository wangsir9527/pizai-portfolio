package com.jev.probe.play

import com.jev.probe.R

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

internal class PetScene(context: Context, private val say: (String) -> Unit,
    private val onTrick: (Trick) -> Unit = {}) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val card = RectF()
    private val cat = RectF()
    private val fish = RectF()
    private val dest = RectF()
    private val fin = Path()
    private val sprites: Map<Pose, Bitmap> = mapOf(
        Pose.IDLE to R.drawable.play_idle,
        Pose.PET to R.drawable.play_pet,
        Pose.POKE to R.drawable.play_poke,
        Pose.SNEAK to R.drawable.play_sneak,
        Pose.CAUGHT to R.drawable.play_caught,
        Pose.INNOCENT to R.drawable.play_innocent
    ).mapValues { BitmapFactory.decodeResource(resources, it.value) }
    private var sky: Shader? = null
    private val variations = IntArray(Trick.entries.size)
    private var startedAt = 0L
    private var story: List<Beat> = emptyList()
    private var shownBeat = -1
    private var down: Trick? = null
    private var startX = 0f
    private var dragX = 0f
    private var dragY = 0f
    private var dragging = false

    var active = false
        set(value) {
            field = value
            if (!value) {
                story = emptyList()
                clearTouch()
            }
            invalidate()
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        isClickable = true
    }

    fun react(trick: Trick) {
        if (!active) return
        story = trick.script(variations[trick.ordinal]++)
        startedAt = SystemClock.uptimeMillis()
        shownBeat = 0
        say(story.first().line)
        onTrick(trick)
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        card.set(0f, 0f, w.toFloat(), h.toFloat())
        sky = LinearGradient(0f, 0f, w * .22f, h.toFloat().coerceAtLeast(1f),
            0xFFF0F5E8.toInt(), 0xFFDCECE5.toInt(), Shader.TileMode.CLAMP)
        val cw = min(w * .99f, h * 1.11f)
        val ch = cw * 407f / 480f
        val y = (h - ch) * .46f
        cat.set((w - cw) / 2f, y, (w + cw) / 2f, y + ch)
        val size = min(context.dp(66).toFloat(), w * .20f)
        fish.set(w * .79f - size / 2f, h * .90f - size * .38f, w * .79f + size / 2f, h * .90f + size * .38f)
    }

    override fun onDraw(canvas: Canvas) {
        val elapsed = SystemClock.uptimeMillis()
        val current = if (active) story.at(elapsed - startedAt) else null
        if (current != null && shownBeat != current.index) {
            shownBeat = current.index
            say(current.beat.line)
        }
        if (current == null) story = emptyList()
        val radius = context.dp(26).toFloat()
        paint.shader = sky
        canvas.drawRoundRect(card, radius, radius, paint)
        paint.shader = null

        paint.color = 0x99FFFFFF.toInt()
        canvas.drawCircle(width * .47f, height * .43f, min(width, height) * .31f, paint)
        paint.color = 0x25446F60
        val ground = cat.bottom - cat.height() * .050f
        canvas.drawOval(width * .26f, ground - height * .035f, width * .73f, ground + height * .035f, paint)
        glint(canvas, width * .19f, height * .20f, context.dp(7).toFloat(), 0xFF9DC6AB.toInt())
        glint(canvas, width * .78f, height * .25f, context.dp(5).toFloat(), 0xFFF3C278.toInt())
        paint.color = 0xFF417164.toInt()
        paint.textSize = context.dp(10).toFloat()
        canvas.drawText("摸摸头 · 戳戳肚子 · 拖小鱼", context.dp(15).toFloat(), context.dp(21).toFloat(), paint)

        val beat = current?.beat
        val swing = if (current != null) sin(current.progress * Math.PI).toFloat() else 0f
        val idleBreath = if (active) sin(elapsed / 570.0).toFloat() * .008f else 0f
        val squash = (beat?.squash ?: 0f) * swing
        canvas.save()
        canvas.rotate((beat?.tilt ?: 0f) * swing, cat.centerX(), ground)
        canvas.scale(1f + squash, 1f - squash + idleBreath, cat.centerX(), ground)
        paint.color = Color.WHITE
        canvas.drawBitmap(sprites.getValue(beat?.pose ?: Pose.IDLE), null, cat, paint)
        canvas.restore()
        if (beat?.pose == Pose.PET) {
            glint(canvas, width * .26f, height * .24f, context.dp(10).toFloat() * (.55f + swing), 0xFFE5A065.toInt())
            glint(canvas, width * .71f, height * .29f, context.dp(6).toFloat() * (.55f + swing), 0xFF6FBC9F.toInt())
        }
        if (beat?.pose == Pose.POKE) {
            glint(canvas, width * .72f, height * .52f, context.dp(8).toFloat() * (.65f + swing), 0xFFEEA86E.toInt())
        }
        if (current == null || dragging || beat?.pose == Pose.IDLE || beat?.pose == Pose.PET) drawFish(canvas)
        if (active) postInvalidateDelayed(if (current == null) 40L else 16L)
    }

    private fun glint(canvas: Canvas, x: Float, y: Float, r: Float, color: Int) {
        paint.color = color
        fin.reset()
        fin.moveTo(x, y - r)
        fin.quadTo(x + r * .18f, y - r * .18f, x + r, y)
        fin.quadTo(x + r * .18f, y + r * .18f, x, y + r)
        fin.quadTo(x - r * .18f, y + r * .18f, x - r, y)
        fin.quadTo(x - r * .18f, y - r * .18f, x, y - r)
        fin.close()
        canvas.drawPath(fin, paint)
    }

    private fun drawFish(canvas: Canvas) {
        dest.set(fish)
        if (dragging) dest.offset(dragX - fish.centerX(), dragY - fish.centerY())
        canvas.save()
        canvas.translate(dest.left, dest.top)
        canvas.scale(dest.width() / 66f, dest.height() / 50f)
        paint.color = 0xFFF9FCF6.toInt()
        canvas.drawRoundRect(0f, 0f, 66f, 50f, 22f, 22f, paint)
        paint.color = 0xFF53B9B4.toInt()
        fin.reset()
        fin.moveTo(44f, 25f)
        fin.quadTo(53f, 13f, 56f, 15f)
        fin.quadTo(53f, 25f, 56f, 35f)
        fin.quadTo(51f, 36f, 44f, 25f)
        canvas.drawPath(fin, paint)
        canvas.drawOval(12f, 15f, 47f, 35f, paint)
        paint.color = 0xFFAEF2DE.toInt()
        canvas.drawOval(23f, 19f, 43f, 30f, paint)
        paint.color = 0xFF204A47.toInt()
        canvas.drawCircle(21f, 23f, 2.7f, paint)
        paint.color = Color.WHITE
        canvas.drawCircle(20.5f, 22f, .9f, paint)
        canvas.restore()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!active) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                down = hit(event.x, event.y)
                startX = event.x
                return down != null
            }
            MotionEvent.ACTION_MOVE -> {
                when (down) {
                    Trick.FISH -> {
                        dragging = true
                        dragX = event.x
                        dragY = event.y
                        invalidate()
                    }
                    Trick.HEAD -> if (abs(event.x - startX) > context.dp(16)) {
                        clearTouch()
                        react(Trick.HEAD)
                    }
                    else -> Unit
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                val trick = down
                clearTouch()
                if (trick != null) {
                    performClick()
                    react(trick)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                clearTouch()
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun hit(x: Float, y: Float): Trick? {
        if (fish.contains(x, y)) return Trick.FISH
        if (x !in (cat.left + cat.width() * .21f)..(cat.left + cat.width() * .74f)) return null
        val relativeY = (y - cat.top) / cat.height().coerceAtLeast(1f)
        return when (relativeY) {
            in .13f..0.58f -> Trick.HEAD
            in .58f..0.95f -> Trick.BELLY
            else -> null
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun clearTouch() {
        down = null
        dragging = false
    }
}

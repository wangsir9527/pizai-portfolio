package com.jev.probe.pet.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.AttributeSet
import android.widget.ImageView
import androidx.appcompat.widget.AppCompatImageView
import androidx.appcompat.content.res.AppCompatResources
import com.jev.probe.pet.core.PetAnimation
import kotlin.math.cos

class PetSpriteView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    AppCompatImageView(context, attrs) {
    private val handler = Handler(Looper.getMainLooper())
    private val scheduler = FrameScheduler { delay, block ->
        val runnable = Runnable(block)
        handler.postDelayed(runnable, delay)
        ScheduledFrame { handler.removeCallbacks(runnable) }
    }
    private val player = FrameSequencePlayer(scheduler)
    private val blinkPlayer = FrameSequencePlayer(scheduler)
    private val dockDrawables = mutableMapOf<Int, Drawable>()
    private var dockDrawable: Drawable? = null
    private var dockSide = DockSide.RIGHT
    private var dockAmount = 0f
    private var dockIdle = false
    private var blinkingSide: DockSide? = null
    private var animation = PetAnimation.IDLE
    private var paused = false
    private var detached = false
    private var presentationGeneration = 0L
    var onAmbientRenderFailure: (() -> Unit)? = null
    private var facing: Int? = null
    private val validatedAmbientResources = mutableSetOf<Int>()
    private var breathing = false
    private var breathStartMs = 0L
    private var breathScale = 1f
    private val breathTick = object : Runnable {
        override fun run() {
            if (!breathing || paused || detached || animation != PetAnimation.IDLE) return
            val phase = ((SystemClock.uptimeMillis() - breathStartMs) % 4000L) / 4000.0
            breathScale = (1.0 + 0.006 * (1.0 - cos(phase * 2.0 * Math.PI))).toFloat()
            invalidate()
            handler.postDelayed(this, 32)
        }
    }
    var ambientPose: AmbientPose? = null
        private set

    fun presentAmbient(pose: AmbientPose?) {
        check(Looper.myLooper() == Looper.getMainLooper())
        if (detached || paused || animation != PetAnimation.IDLE || ambientPose == pose) return
        presentationGeneration++
        player.cancel()
        stopBreathing()
        if (pose == null) {
            ambientPose = null
            facing = null
            if (visibleDockAmount < 1f) playBody()
            return
        }
        val spec = ambientSpec(pose)
        // Validate all real frames before the host starts moving. APK resources are immutable;
        // only successful IDs from this finite catalog are cached, not a second set of bitmaps.
        try {
            spec.frames.forEach { frame ->
                if (frame.drawableRes !in validatedAmbientResources) {
                    requireNotNull(context.resources.getDrawable(frame.drawableRes, context.theme))
                    validatedAmbientResources += frame.drawableRes
                }
            }
        } catch (error: Exception) {
            ambientPose = null
            Log.w("PET_OVERLAY", "stage=ambient_validate result=failed reason=resource_missing")
            throw error
        }
        ambientPose = pose
        when (pose) {
            AmbientPose.TURN_LEFT, AmbientPose.WALK_LEFT -> facing = PetAmbientCatalog.standLeft
            AmbientPose.TURN_RIGHT, AmbientPose.WALK_RIGHT -> facing = PetAmbientCatalog.standRight
            AmbientPose.BLINK, AmbientPose.TAIL -> facing = null
            AmbientPose.STAND -> Unit
        }
        if (visibleDockAmount < 1f) playBody()
    }

    private fun ambientSpec(pose: AmbientPose): AnimationSpec =
        if (pose == AmbientPose.STAND && facing != null)
            AnimationSpec(listOf(AnimationFrame(requireNotNull(facing), 2500)), false,
                com.jev.probe.pet.core.BubbleStyle.NORMAL)
        else PetAmbientCatalog.animation(pose)

    private fun stopBreathing() {
        breathing = false
        handler.removeCallbacks(breathTick)
        breathScale = 1f
        invalidate()
    }

    private fun startBreathing() {
        if (paused || detached || animation != PetAnimation.IDLE || ambientPose == null ||
            visibleDockAmount > 0f || breathing) return
        breathing = true
        breathStartMs = SystemClock.uptimeMillis()
        handler.postDelayed(breathTick, 32)
    }

    // Docking is an idle pose. Approved analysis/interaction actions keep their priority.
    private val visibleDockAmount get() = if (animation == PetAnimation.IDLE) dockAmount else 0f

    init {
        scaleType = ImageView.ScaleType.MATRIX
        adjustViewBounds = false
        contentDescription = "皮崽"
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val transform = SpriteEnvelope.transform(w, h)
        imageMatrix = Matrix().apply { setValues(floatArrayOf(
            transform.scaleX, 0f, transform.translateX,
            0f, transform.scaleY, transform.translateY,
            0f, 0f, 1f)) }
    }

    fun show(animation: PetAnimation) {
        check(Looper.myLooper() == Looper.getMainLooper())
        val unchangedAmbient = this.animation == animation && ambientPose != null
        if (!unchangedAmbient) presentationGeneration++
        this.animation = animation
        if (animation != PetAnimation.IDLE) { ambientPose = null; facing = null; stopBreathing() }
        if (detached || paused) return
        if (visibleDockAmount == 1f) player.cancel() else if (!unchangedAmbient) playBody()
        updateBlink()
        invalidate()
    }

    private fun playBody() {
        val mine = presentationGeneration
        val wasAmbient = animation == PetAnimation.IDLE && ambientPose != null
        val onFailure = onAmbientRenderFailure
        val spec = if (animation == PetAnimation.IDLE && ambientPose != null)
            ambientSpec(requireNotNull(ambientPose)) else PetAnimationCatalog.animation(animation)
        if (spec.frames.size == 1) {
            player.cancel()
            setImageResource(spec.frames.single().drawableRes)
            startBreathing()
        } else {
            player.play(spec, frame@{ resource ->
                try { setImageResource(resource) }
                catch (error: Exception) {
                    if (!wasAmbient) throw error
                    // A decoder may synchronously select a newer action before throwing.
                    // Neither its player nor its owner may be canceled by this old frame.
                    if (mine != presentationGeneration || paused || detached) return@frame
                    player.cancel()
                    stopBreathing()
                    ambientPose = null
                    Log.w("PET_OVERLAY", "stage=ambient_render result=failed reason=resource_render_failed")
                    onFailure?.invoke()
                }
            }, ::startBreathing)
        }
    }

    fun presentDock(side: DockSide, amount: Float, idle: Boolean) {
        check(Looper.myLooper() == Looper.getMainLooper())
        require(amount in 0f..1f)
        if (detached) return
        val wasFullyDocked = visibleDockAmount == 1f
        dockSide = side
        dockAmount = amount
        dockIdle = idle
        if (visibleDockAmount > 0f) stopBreathing()
        if (visibleDockAmount == 1f) player.cancel()
        else if (wasFullyDocked && !paused) playBody()
        updateBlink()
        invalidate()
    }

    fun pauseAnimations(pause: Boolean) {
        if (paused == pause || detached) return
        paused = pause
        if (pause) presentationGeneration++
        if (pause) { player.cancel(); stopBreathing() } else if (visibleDockAmount < 1f) playBody()
        updateBlink()
    }

    private fun updateBlink() {
        val wanted = dockSide.takeIf { visibleDockAmount == 1f && dockIdle && !paused && !detached }
        // Idle/bounds notifications are frequent; an unchanged pose must not starve blinking.
        if (wanted != null && wanted == blinkingSide) return
        blinkPlayer.cancel()
        blinkingSide = wanted
        if (wanted != null) blinkPlayer.play(PetAnimationCatalog.dockBlink(wanted), ::showDockFrame)
        else showDockFrame(PetAnimationCatalog.dockAssets.getValue(dockSide)[0])
    }

    private fun showDockFrame(resource: Int) {
        dockDrawable = dockDrawables.getOrPut(resource) { requireNotNull(AppCompatResources.getDrawable(context, resource)) }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val amount = visibleDockAmount
        if (amount == 0f) {
            val saved = canvas.save()
            // Breathing uses the shared physical foot pivot, never a moving frame crop.
            canvas.scale(1f, breathScale, width / 2f, height.toFloat())
            super.onDraw(canvas)
            canvas.restoreToCount(saved)
        }
        else if (amount < 1f) {
            val saved = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(),
                ((1f - amount) * 255).toInt())
            super.onDraw(canvas)
            canvas.restoreToCount(saved)
        }
        if (amount > 0f) dockDrawable?.let { frame ->
            val saved = canvas.save()
            // Dock art uses a grip anchor, not the standing sprites' shared foot envelope.
            canvas.scale(width / 512f, height / 512f)
            frame.setBounds(0, 0, 512, 512)
            frame.alpha = (amount * 255).toInt()
            frame.draw(canvas)
            canvas.restoreToCount(saved)
        }
    }

    fun detach() {
        check(Looper.myLooper() == Looper.getMainLooper())
        presentationGeneration++
        onAmbientRenderFailure = null
        player.cancel()
        stopBreathing()
        blinkPlayer.cancel()
        blinkingSide = null
        detached = true
        dockDrawable = null
        dockDrawables.clear()
        validatedAmbientResources.clear()
        ambientPose = null
        handler.removeCallbacksAndMessages(null)
        setImageDrawable(null)
        setOnClickListener(null)
        setOnLongClickListener(null)
        setOnTouchListener(null)
    }

    override fun onDetachedFromWindow() {
        detach()
        super.onDetachedFromWindow()
    }
}

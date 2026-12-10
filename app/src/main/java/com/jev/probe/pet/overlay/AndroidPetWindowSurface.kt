package com.jev.probe.pet.overlay

import android.content.Context
import android.graphics.Rect
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.ViewTreeObserver
import com.jev.probe.pet.core.PetAnimation
import kotlin.math.abs

class AndroidPetWindowSurface(private val context: Context, private val spriteSizePx: Int,
    private val dragThresholdPx: Int) : PetWindowSurface {
    private val manager = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var sprite: PetSpriteView? = null
    private var params: WindowManager.LayoutParams? = null
    private var layoutObserver: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var gestureGeneration = 0L
    private var downX = 0f
    private var downY = 0f
    private var startX = 0
    private var startY = 0
    private var dragging = false
    private var longPressed = false
    private var longPress: Runnable? = null
    var onAvailableBoundsChanged: (() -> Unit)? = null
    var onTap: (() -> Unit)? = null
    var onLongPress: (() -> Unit)? = null
    var onDrag: ((Int, Int) -> Unit)? = null
    var onDragEnd: ((Int, Int) -> Unit)? = null
    var onInteractionStart: (() -> Unit)? = null
    var onInteractionEnd: (() -> Unit)? = null
    var onDragCancel: (() -> Unit)? = null
    var onTouchFailure: (() -> Unit)? = null

    // addView registers synchronously; View attachment waits for the first traversal.
    // Ownership must survive that gap, including an early update or remove.
    override val isAttached get() = sprite != null
    override val isVisible get() = isAttached && sprite?.visibility == View.VISIBLE

    fun visibleFrameBottomPx(): Int? {
        val view = sprite?.takeIf { it.isAttachedToWindow } ?: return null
        val frame = Rect()
        view.getWindowVisibleDisplayFrame(frame)
        return frame.bottom.takeIf { it > frame.top }
    }

    override fun attach(placement: WindowPlacement) {
        checkMain()
        if (isAttached) { update(placement); return }
        check(Settings.canDrawOverlays(context)) { "Overlay permission unavailable" }
        val view = PetSpriteView(context)
        val layout = createLayoutParams(spriteSizePx, placement.x, placement.y)
        installTouch(view)
        try {
            manager.addView(view, layout)
            sprite = view
            params = layout
            val observer = ViewTreeObserver.OnGlobalLayoutListener { onAvailableBoundsChanged?.invoke() }
            layoutObserver = observer
            view.viewTreeObserver.addOnGlobalLayoutListener(observer)
            view.setOnApplyWindowInsetsListener { _, insets ->
                onAvailableBoundsChanged?.invoke()
                insets
            }
            view.show(PetAnimation.IDLE)
        } catch (error: Throwable) {
            if (sprite === view) runCatching { remove() }.onFailure(error::addSuppressed)
            else view.detach()
            Log.w(TAG, "stage=attach result=failed reason=${error.javaClass.simpleName}")
            throw error
        }
    }

    override fun update(placement: WindowPlacement) {
        checkMain()
        val view = sprite ?: return
        val layout = params ?: return
        layout.x = placement.x
        layout.y = placement.y
        try { manager.updateViewLayout(view, layout) }
        catch (error: Throwable) {
            Log.w(TAG, "stage=update result=failed reason=${error.javaClass.simpleName}")
            throw error
        }
    }

    override fun play(animation: PetAnimation) { checkMain(); sprite?.show(animation) }

    override fun presentAmbient(pose: AmbientPose?) { checkMain(); sprite?.presentAmbient(pose) }

    override fun setAmbientRenderFailureListener(listener: (() -> Unit)?) {
        checkMain()
        sprite?.onAmbientRenderFailure = listener
    }

    override fun presentDock(side: DockSide, amount: Float, idle: Boolean) {
        checkMain()
        sprite?.presentDock(side, amount, idle)
    }

    override fun pauseAnimations() { checkMain(); sprite?.pauseAnimations(true) }

    override fun setVisible(visible: Boolean) {
        checkMain()
        sprite?.visibility = if (visible) View.VISIBLE else View.GONE
        sprite?.pauseAnimations(!visible)
        if (!visible) cancelTouch(notify = true)
    }

    override fun remove() {
        checkMain()
        cancelTouch(notify = true)
        val view = sprite ?: return
        try { manager.removeViewImmediate(view) }
        catch (error: Throwable) {
            Log.w(TAG, "stage=remove result=failed reason=${error.javaClass.simpleName}")
            // Keep ownership on failure: another attach must not orphan this window.
            throw error
        }
        layoutObserver?.let { observer ->
            if (view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnGlobalLayoutListener(observer)
        }
        layoutObserver = null
        view.setOnApplyWindowInsetsListener(null)
        view.detach()
        sprite = null
        params = null
    }

    private fun installTouch(view: PetSpriteView) {
        view.setOnClickListener { if (isVisible) onTap?.invoke() }
        view.setOnTouchListener { target, event ->
            try {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        cancelTouch(notify = true)
                        if (!isVisible || event.pointerCount != 1) return@setOnTouchListener true
                        activePointerId = event.getPointerId(0)
                        downX = event.rawX; downY = event.rawY
                        startX = params?.x ?: 0; startY = params?.y ?: 0
                        onInteractionStart?.invoke()
                        val mine = gestureGeneration
                        longPress = Runnable {
                            if (mine != gestureGeneration || activePointerId == MotionEvent.INVALID_POINTER_ID ||
                                dragging || !isVisible) return@Runnable
                            longPress = null
                            longPressed = true
                            try { onLongPress?.invoke() }
                            catch (_: Exception) { reportTouchFailure() }
                        }
                        handler.postDelayed(requireNotNull(longPress), 500)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (activePointerId == MotionEvent.INVALID_POINTER_ID) return@setOnTouchListener true
                        val index = event.findPointerIndex(activePointerId)
                        if (event.pointerCount != 1 || index < 0) {
                            cancelTouch(notify = true)
                            return@setOnTouchListener true
                        }
                        if (longPressed) return@setOnTouchListener true
                        val dx = event.getRawX(index) - downX
                        val dy = event.getRawY(index) - downY
                        if (!dragging && (abs(dx) > dragThresholdPx || abs(dy) > dragThresholdPx)) {
                            dragging = true
                            longPress?.let(handler::removeCallbacks)
                            longPress = null
                        }
                        if (dragging) onDrag?.invoke(startX + dx.toInt(), startY + dy.toInt())
                    }
                    MotionEvent.ACTION_UP -> {
                        if (activePointerId == MotionEvent.INVALID_POINTER_ID) return@setOnTouchListener true
                        if (event.pointerCount != 1 || event.getPointerId(event.actionIndex) != activePointerId) {
                            cancelTouch(notify = true)
                            return@setOnTouchListener true
                        }
                        val wasDragging = dragging
                        val wasLongPressed = longPressed
                        val x = params?.x ?: startX
                        val y = params?.y ?: startY
                        cancelTouch(notify = false)
                        try {
                            if (wasDragging) onDragEnd?.invoke(x, y)
                            else if (!wasLongPressed) target.performClick()
                        } finally { onInteractionEnd?.invoke() }
                    }
                    MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN,
                    MotionEvent.ACTION_POINTER_UP -> cancelTouch(notify = true)
                    else -> return@setOnTouchListener false
                }
                true
            } catch (_: Exception) {
                reportTouchFailure()
                true
            }
        }
    }

    private fun reportTouchFailure() {
        runCatching { cancelTouch(notify = true) }
        // A View/Handler callback has no structured caller to receive an exception.
        val notify = onTouchFailure
        if (notify == null) Log.w(TAG, "stage=touch result=failed reason=touch_failed")
        else runCatching(notify).onFailure { Log.w(TAG, "stage=touch result=failed reason=touch_failed") }
    }

    private fun cancelTouch(notify: Boolean) {
        val wasActive = activePointerId != MotionEvent.INVALID_POINTER_ID
        activePointerId = MotionEvent.INVALID_POINTER_ID
        gestureGeneration++
        dragging = false
        longPressed = false
        longPress?.let(handler::removeCallbacks)
        longPress = null
        if (notify && wasActive) onDragCancel?.invoke()
    }

    private fun checkMain() { check(Looper.myLooper() == Looper.getMainLooper()) }

    companion object {
        private const val TAG = "PET_OVERLAY"
        fun createLayoutParams(sizePx: Int, x: Int, y: Int) = WindowManager.LayoutParams(
            sizePx, sizePx, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            // Resolver coordinates already include system/IME insets; no RTL re-origin.
            gravity = Gravity.TOP or Gravity.LEFT
            setFitInsetsTypes(0)
            this.x = x
            this.y = y
        }
    }
}

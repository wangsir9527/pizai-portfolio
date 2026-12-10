package com.jev.probe.pet.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.os.Build
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.jev.probe.pet.core.RuntimeContextKey
import kotlin.math.roundToInt

/** The sole content window: a small pass-through bubble or an interactive panel. */
class AndroidContentWindowSurface(private val context: Context,
    private val bounds: AvailableBoundsProvider,
    private val resolver: OverlayBoundsResolver,
    private val petPlacement: () -> WindowPlacement?,
    private val panelOpacity: () -> Float) : ContentWindowSurface {
    private val manager = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private var root: FrameLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var mode: ContentWindowMode? = null
    private var displayModel: ContentWindowModel? = null
    var onFillCandidate: ((String, RuntimeContextKey) -> Unit)? = null
    var onCopyCandidate: ((String) -> Unit)? = null
    var onReanalyze: (() -> Unit)? = null
    var onClose: (() -> Unit)? = null
    var onMenuAction: ((PetMenuAction) -> Unit)? = null

    // Registered windows are owned even before their first View traversal.
    override val isAttached get() = root != null
    override val isVisible get() = isAttached && root?.visibility == View.VISIBLE

    /** Read-only screen bounds for on-device touch and overlap verification. */
    fun windowBoundsOnScreen(): Rect? {
        val view = root?.takeIf { it.isAttachedToWindow } ?: return null
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
    }

    override fun show(mode: ContentWindowMode, model: ContentWindowModel, initiallyVisible: Boolean) {
        checkMain()
        check(!isAttached) { "Content surface already attached" }
        check(Settings.canDrawOverlays(context)) { "Overlay permission unavailable" }
        val area = bounds.current()
        val desiredWidth = contentWidth(mode, area)
        val safeSize = placement(desiredWidth, heightLimit(mode, desiredWidth, area))
        val width = safeSize.width
        val maxHeight = safeSize.height
        val view = FrameLayout(context)
        view.visibility = if (initiallyVisible) View.VISIBLE else View.GONE
        view.addView(buildContent(mode, model, width), FrameLayout.LayoutParams(width,
            ViewGroup.LayoutParams.WRAP_CONTENT))
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST))
        val height = view.measuredHeight.coerceIn(1, maxHeight)
        val placement = placement(width, height)
        val alpha = if (mode == ContentWindowMode.NON_TOUCHABLE_BUBBLE) bubbleAlpha()
            else panelOpacity().coerceIn(0.6f, 1f)
        val layout = createLayoutParams(width, height, placement.x, placement.y, mode, alpha)
        try {
            manager.addView(view, layout)
            root = view
            params = layout
            this.mode = mode
            displayModel = model
        } catch (error: Throwable) {
            view.removeAllViews()
            Log.w(TAG, "stage=show result=failed reason=${error.javaClass.simpleName}")
            throw error
        }
    }

    override fun update(model: ContentWindowModel) {
        checkMain()
        val view = root ?: return
        val currentMode = mode ?: return
        val width = placement(contentWidth(currentMode, bounds.current()), 1).width
        view.removeAllViews()
        view.addView(buildContent(currentMode, model, width), FrameLayout.LayoutParams(
            width, ViewGroup.LayoutParams.WRAP_CONTENT))
        displayModel = model
        reposition()
    }

    override fun reposition() {
        checkMain()
        val view = root ?: return
        val layout = params ?: return
        val currentMode = mode ?: return
        val area = bounds.current()
        val preferredWidth = contentWidth(currentMode, area)
        val safeSize = placement(preferredWidth, heightLimit(currentMode, preferredWidth, area))
        val width = safeSize.width
        if (currentMode == ContentWindowMode.NON_TOUCHABLE_BUBBLE && layout.width != width) {
            view.removeAllViews()
            view.addView(buildContent(currentMode, requireNotNull(displayModel), width),
                FrameLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val child = view.getChildAt(0)
        if (child.layoutParams.width != width) {
            child.layoutParams = child.layoutParams.apply { this.width = width }
            if (child is ScrollView) child.getChildAt(0).let { column ->
                column.layoutParams = column.layoutParams.apply { this.width = width }
            }
        }
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(safeSize.height, View.MeasureSpec.AT_MOST))
        val next = placement(width, view.measuredHeight.coerceIn(1, safeSize.height))
        layout.width = next.width; layout.height = next.height
        layout.x = next.x; layout.y = next.y
        try { manager.updateViewLayout(view, layout) }
        catch (error: Throwable) {
            Log.w(TAG, "stage=reposition result=failed reason=${error.javaClass.simpleName}")
            throw error
        }
    }

    override fun setVisible(visible: Boolean) {
        checkMain()
        root?.visibility = if (visible) View.VISIBLE else View.GONE
    }

    override fun remove() {
        checkMain()
        val view = root ?: return
        try { manager.removeViewImmediate(view) }
        catch (error: Throwable) {
            Log.w(TAG, "stage=remove result=failed reason=${error.javaClass.simpleName}")
            // Do not release ownership until WindowManager accepts removal.
            throw error
        }
        view.removeAllViews()
        clearRefs()
    }

    private fun clearRefs() { root = null; params = null; mode = null; displayModel = null }

    private fun contentWidth(mode: ContentWindowMode, area: AvailableBounds): Int =
        minOf(dp(if (mode == ContentWindowMode.NON_TOUCHABLE_BUBBLE) 240 else 316),
            area.width - dp(16)).coerceAtLeast(1)

    private fun heightLimit(mode: ContentWindowMode, width: Int, area: AvailableBounds): Int =
        (if (mode == ContentWindowMode.NON_TOUCHABLE_BUBBLE) width / 2
        else (area.height * 0.4f).roundToInt()).coerceAtLeast(1)

    private fun placement(width: Int, height: Int): ContentPlacement {
        val area = bounds.current()
        val pet = petPlacement() ?: WindowPlacement(area.right - dp(64), area.top + area.height / 2,
            dp(64), dp(64), PetAnchor(area.right, area.top + area.height / 2))
        return resolver.placeContent(pet, width, height, area)
    }

    private fun buildContent(mode: ContentWindowMode, model: ContentWindowModel, width: Int): View =
        if (mode == ContentWindowMode.NON_TOUCHABLE_BUBBLE) {
            val bubble = model as ContentWindowModel.Bubble
            PetBubbleView(context, width).apply { render(bubble.text, bubble.style) }
        } else buildPanel(model, width)

    private fun buildPanel(model: ContentWindowModel, width: Int): View {
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
            background = rounded(Color.rgb(246, 251, 255))
        }
        val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        header.addView(label("皮崽分析", 17f, true), LinearLayout.LayoutParams(0,
            ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(label("×", 22f, false).apply {
            contentDescription = "关闭皮崽分析"
            setOnClickListener { onClose?.invoke() }
        })
        column.addView(header)
        when (model) {
            is ContentWindowModel.Panel -> renderPanelBody(column, model.model)
            is ContentWindowModel.Confirmation -> {
                column.addView(label(model.prompt, 14f, false))
                column.addView(label("请在应用中确认后继续", 12f, false))
            }
            is ContentWindowModel.Menu -> model.actions.forEach { action ->
                val title = when (action) {
                    PetMenuAction.ANALYZE -> "分析当前对话"
                    PetMenuAction.VOICE_CHAT -> "和皮崽说话"
                    PetMenuAction.OCR_ONCE -> "截屏识别一次"
                    PetMenuAction.SAVE_CONTACT -> "把当前会话存为联系人"
                    PetMenuAction.SETTINGS -> "打开设置"
                    PetMenuAction.HIDE_ONCE -> "隐藏助手（本次）"
                    PetMenuAction.CANCEL -> "取消"
                }
                column.addView(label(title, 14f, false).apply {
                    setPadding(dp(8), dp(9), dp(8), dp(9))
                    setOnClickListener { onMenuAction?.invoke(action) }
                })
            }
            is ContentWindowModel.Bubble -> error("Bubble requires non-touchable mode")
        }
        return ScrollView(context).apply {
            isFillViewport = false
            background = rounded(Color.rgb(246, 251, 255))
            addView(column, ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun renderPanelBody(column: LinearLayout, model: ReplyPanelUiModel) {
        if (model.loading) column.addView(label("正在分析当前会话…", 13f, false))
        val counts = "知识库 ${model.contextNoteCount} 条 · 历史 ${model.contextHistoryCount} 条"
        column.addView(label(counts, 11f, false))
        model.contextSummary?.takeIf(String::isNotBlank)?.let { column.addView(label(it, 12f, false)) }
        model.captureNote?.takeIf(String::isNotBlank)?.let { column.addView(label(it, 12f, false)) }
        model.dangerText?.takeIf(String::isNotBlank)?.let { column.addView(label("风险：$it", 13f, true)) }
        model.intentText?.takeIf(String::isNotBlank)?.let { column.addView(label("真实意图：$it", 13f, false)) }
        model.errorMessage?.takeIf(String::isNotBlank)?.let { column.addView(label(it, 12f, false)) }
        model.candidates.forEachIndexed { index, text ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = rounded(Color.WHITE)
            }
            card.addView(label("候选 ${index + 1} · ${model.candidatePercents.getOrNull(index) ?: 0}%", 11f, true))
            card.addView(label(text, 13f, false))
            val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            actions.addView(label("复制", 12f, true).apply {
                setOnClickListener { onCopyCandidate?.invoke(text) }
            })
            actions.addView(label("填入输入框", 12f, true).apply {
                setPadding(dp(16), dp(6), 0, dp(6))
                setOnClickListener {
                    model.candidateSource?.let { source -> onFillCandidate?.invoke(text, source) }
                }
            })
            card.addView(actions)
            column.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        }
        column.addView(label(model.analysisActionLabel, 12f, true).apply {
            setOnClickListener { onReanalyze?.invoke() }
        })
    }

    private fun label(text: String, sizeSp: Float, bold: Boolean) = TextView(context).apply {
        this.text = text
        textSize = sizeSp
        setTextColor(Color.rgb(34, 55, 72))
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        maxLines = 6
        ellipsize = TextUtils.TruncateAt.END
        setPadding(0, dp(5), 0, dp(5))
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        cornerRadius = dp(18).toFloat()
        setColor(color)
        setStroke(dp(1), Color.rgb(216, 231, 237))
    }

    private fun bubbleAlpha(): Float {
        val maximum = if (Build.VERSION.SDK_INT >= 31)
            context.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch else 0.8f
        return minOf(0.6f, maximum * 0.75f)
    }

    private fun dp(value: Int) = (value * density).roundToInt()
    private fun checkMain() { check(Looper.myLooper() == Looper.getMainLooper()) }

    companion object {
        private const val TAG = "PET_OVERLAY"
        fun createLayoutParams(width: Int, height: Int, x: Int, y: Int,
            mode: ContentWindowMode, alpha: Float) = WindowManager.LayoutParams(
            width, height, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                if (mode == ContentWindowMode.NON_TOUCHABLE_BUBBLE)
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                else WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply {
            // Same absolute screen origin as the pet; content remains safely clamped.
            gravity = Gravity.TOP or Gravity.LEFT
            setFitInsetsTypes(0)
            this.x = x; this.y = y
            this.alpha = alpha
        }
    }
}

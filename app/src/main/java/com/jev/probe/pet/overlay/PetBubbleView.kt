package com.jev.probe.pet.overlay

import android.content.Context
import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.jev.probe.pet.core.BubbleStyle
import com.jev.probe.pet.core.SafeTextBoundary
import kotlin.math.roundToInt

internal data class PetBubblePresentation(
    val displayText: String,
    val contentDescription: String
)

internal fun petBubblePresentation(raw: String): PetBubblePresentation {
    val displayText = SafeTextBoundary.sanitizeAndTruncate(raw, 90)
    return PetBubblePresentation(displayText, "皮崽：$displayText")
}

/** 512×256 reviewed artwork; the text rectangle uses its manifest's content insets. */
class PetBubbleView(context: Context, widthPx: Int) : FrameLayout(context) {
    private val art = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_XY }
    private val message = TextView(context).apply {
        setTextColor(Color.rgb(35, 53, 70))
        textSize = 12f
        gravity = Gravity.CENTER
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }

    init {
        val height = widthPx / 2
        addView(art, LayoutParams(widthPx, height))
        val left = (widthPx * 62f / 512f).roundToInt()
        val top = (height * 58f / 256f).roundToInt()
        val right = (widthPx * 48f / 512f).roundToInt()
        val bottom = (height * 52f / 256f).roundToInt()
        addView(message, LayoutParams(widthPx - left - right, height - top - bottom).apply {
            leftMargin = left
            topMargin = top
        })
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    fun render(text: String, style: BubbleStyle) {
        art.setImageResource(PetAnimationCatalog.bubbleAsset(style))
        val presentation = petBubblePresentation(text)
        message.text = presentation.displayText
        contentDescription = presentation.contentDescription
    }
}

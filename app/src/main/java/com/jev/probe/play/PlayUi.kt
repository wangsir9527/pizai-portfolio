package com.jev.probe.play

import android.app.Activity
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.Button
import android.widget.TextView

internal val Paper = Color.rgb(248, 246, 240)
internal val Ink = Color.rgb(31, 53, 50)
internal val Muted = Color.rgb(76, 101, 94)
internal val Mint = Color.rgb(220, 239, 225)
internal val Pine = Color.rgb(31, 99, 87)

internal fun Context.dp(value: Int): Int = (resources.displayMetrics.density * value + .5f).toInt()

internal fun Context.rounded(fill: Int, radius: Int) = GradientDrawable().apply {
    setColor(fill)
    cornerRadius = dp(radius).toFloat()
}

internal fun Activity.fitInsets(root: View, darkIcons: Boolean = true, ime: Boolean = false) {
    val decor = window.decorView
    window.setDecorFitsSystemWindows(false)
    val barsAppearance = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
    decor.windowInsetsController?.setSystemBarsAppearance(if (darkIcons) barsAppearance else 0, barsAppearance)
    decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            view.windowInsetsController?.setSystemBarsAppearance(if (darkIcons) barsAppearance else 0, barsAppearance)
            view.removeOnAttachStateChangeListener(this)
        }
        override fun onViewDetachedFromWindow(view: View) = Unit
    })
    root.setOnApplyWindowInsetsListener { view, insets ->
        val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
        val bottom = if (ime) maxOf(bars.bottom, insets.getInsets(WindowInsets.Type.ime()).bottom) else bars.bottom
        view.setPadding(bars.left, bars.top, bars.right, bottom)
        insets
    }
}

internal fun Context.text(label: String, size: Float, color: Int = Ink, bold: Boolean = false) =
    TextView(this).apply {
        text = label
        textSize = size
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

internal fun Context.action(label: String, primary: Boolean = false, onPress: () -> Unit) =
    Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        fontFeatureSettings = "tnum"
        setTextColor(if (primary) Color.WHITE else Ink)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        minimumHeight = dp(48)
        minHeight = dp(48)
        minimumWidth = 0
        minWidth = 0
        setPadding(dp(10), dp(7), dp(10), dp(7))
        stateListAnimator = null
        background = RippleDrawable(
            ColorStateList.valueOf(0x220F6355),
            rounded(if (primary) Pine else Mint, 18),
            null
        )
        setOnClickListener { onPress() }
    }

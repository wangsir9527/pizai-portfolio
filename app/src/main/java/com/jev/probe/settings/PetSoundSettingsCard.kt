package com.jev.probe.settings

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.jev.probe.pet.sound.*
import java.util.UUID
import kotlin.math.roundToInt

/** The settings preview owns a token only while the Activity is resumed. */
internal class PetSoundSettingsCard(
    context: Context,
    saved: PetSoundSettings,
    private val session: PetSoundSession,
    private val gate: SettingsMutationGate
) : LinearLayout(context) {
    var draft = saved
        private set
    private var owner: PetSoundSession.OwnerToken? = null
    private val controls = mutableListOf<View>()
    private val previews = mutableListOf<Button>()
    private val ink = Color.parseColor("#111827")
    private val accent = Color.parseColor("#245BD4")
    private val feedback = label("").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private var busy = false
    private var updatingMute = false

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply { setColor(Color.WHITE); cornerRadius = dp(14).toFloat() }
        setPadding(dp(14), dp(14), dp(14), dp(14))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        addView(label("皮崽的声音").apply { textSize = 16f; setTypeface(typeface, Typeface.BOLD) })
        addView(label("默认安静。互动、主动和音量需保存；静音立刻生效。试听使用当前音量，仅调整皮崽音效，不改变系统音量。"))
        addView(toggle("互动猫叫", saved.interaction) { draft = draft.copy(interaction = it) })
        addView(toggle("偶尔主动叫", saved.proactive) { draft = draft.copy(proactive = it) })
        addView(Switch(context).apply {
            text = "一键静音（立即生效）"
            styleSwitch(this)
            isChecked = saved.muted
            setOnCheckedChangeListener { _, muted ->
                if (updatingMute) return@setOnCheckedChangeListener
                val ticket = gate.begin()
                if (ticket == null) {
                    updatingMute = true; isChecked = draft.muted; updatingMute = false
                    return@setOnCheckedChangeListener
                }
                val result = session.setMuted(muted)
                // A failed unmute must not display an audible state while the process latch is quiet.
                draft = draft.copy(muted = muted || result != AppSettingsSaveResult.Saved)
                updatingMute = true; isChecked = draft.muted; updatingMute = false
                gate.complete(ticket) {
                    feedback.text = if (result != AppSettingsSaveResult.Saved)
                        "静音设置未保存，当前仍保持安静，请重试保存"
                    else if (muted) "已静音" else "已取消静音"
                }
            }
        })
        val volumeLabel = label("音效音量：${saved.volumePercent}%")
        addView(volumeLabel)
        addView(SeekBar(context).apply {
            max = 100; progress = saved.volumePercent
            minimumHeight = dp(48)
            contentDescription = "皮崽音效音量"
            layoutParams = spaced()
            controls += this
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    draft = draft.copy(volumePercent = value)
                    volumeLabel.text = "音效音量：$value%"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        })
        listOf("试听轻招呼" to PetSoundId.GREETING, "试听亲昵" to PetSoundId.AFFECTION,
            "试听轻抗议" to PetSoundId.PROTEST).forEach { (title, sound) ->
            addView(Button(context).apply {
                text = title; textSize = 14f; isAllCaps = false
                minimumHeight = dp(48); minHeight = dp(48)
                minimumWidth = 0; minWidth = 0
                setTextColor(Color.WHITE)
                backgroundTintList = ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                    intArrayOf(Color.parseColor("#9CA3AF"), accent))
                layoutParams = spaced()
                controls += this; previews += this
                setOnClickListener {
                    val result = owner?.let { session.preview(it, UUID.randomUUID().toString(), sound, draft.volumePercent) }
                        ?: PetSoundResult.CLOSED
                    feedback.text = when (result) {
                        PetSoundResult.STARTED -> "正在试听"
                        PetSoundResult.NOT_READY -> "声音正在准备，请稍后再试"
                        PetSoundResult.FAILED -> "暂时无法播放，请稍后再试"
                        PetSoundResult.SUPPRESSED, PetSoundResult.CLOSED -> "当前环境不适合播放，已保持安静"
                        PetSoundResult.DISABLED -> "已保持安静，可取消静音或调整音量后再试"
                        PetSoundResult.COOLDOWN, PetSoundResult.DUPLICATE, PetSoundResult.BUDGET -> "让皮崽休息一下，请稍后再试"
                    }
                }
            })
        }
        addView(feedback)
        setBusy(false)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun spaced() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
    private fun label(value: String) = TextView(context).apply {
        text = value; textSize = 13f; setTextColor(ink); layoutParams = spaced()
    }
    private fun styleSwitch(view: Switch) {
        view.textSize = 14f; view.setTextColor(ink); view.setSingleLine(false)
        view.minimumHeight = dp(48); view.layoutParams = spaced()
        controls += view
    }
    private fun toggle(title: String, initial: Boolean, change: (Boolean) -> Unit) = Switch(context).apply {
        text = title; styleSwitch(this); isChecked = initial
        setOnCheckedChangeListener { _, value -> change(value) }
    }

    fun setBusy(value: Boolean) {
        busy = value
        if (value) feedback.text = ""
        controls.forEach { it.isEnabled = !value; it.alpha = if (value) 0.45f else 1f }
        previews.forEach { it.isEnabled = !value && owner != null }
    }

    fun resume() {
        if (owner == null) owner = session.acquire(PetSoundEnvironment(true, true, true, true, false,
            true, true, true, true, false, false))
        setBusy(busy)
    }

    fun pause() {
        owner?.let(session::release)
        owner = null
        setBusy(busy)
    }
}

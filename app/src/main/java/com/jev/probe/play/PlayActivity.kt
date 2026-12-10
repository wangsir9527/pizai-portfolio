package com.jev.probe.play

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.Switch
import com.jev.probe.MainActivity
import com.jev.probe.settings.AppSettings
import com.jev.probe.settings.AppSettingsSaveResult
import com.jev.probe.pet.sound.*
import java.util.UUID

class PlayActivity : Activity() {
    private lateinit var scene: PetScene
    private lateinit var soundToggle: Switch
    private lateinit var soundNote: android.widget.TextView
    private lateinit var sound: PetSoundSession
    private var soundOwner: PetSoundSession.OwnerToken? = null
    private var renderingSound = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sound = PetSoundSession.get(this)
        volumeControlStream = PetSoundCatalog.attributes.volumeControlStream
        val root = LinearLayout(this).apply {
            setBackgroundColor(Paper)
            orientation = LinearLayout.VERTICAL
        }
        fitInsets(root)
        val stack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        root.addView(stack, LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val titleRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        titleRow.addView(text("皮崽", 31f, bold = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        titleRow.addView(action("设置") { startActivity(Intent(this, MainActivity::class.java)) })
        stack.addView(titleRow)
        stack.addView(text("它刚刚是不是在偷看你？", 14f, Muted), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(3)
            bottomMargin = dp(14)
        })

        val caption = text("哼，今天看起来也挺好摸的。", 15f, Ink, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(6), dp(4), dp(4))
            minLines = 2
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        scene = PetScene(this, { caption.text = it }, ::playSound)
        stack.addView(scene, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        stack.addView(caption, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val gestures = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("摸摸头" to Trick.HEAD, "戳肚子" to Trick.BELLY, "抓包偷鱼" to Trick.FISH).forEachIndexed { index, (label, trick) ->
            gestures.addView(action(label) { scene.react(trick) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                if (index > 0) marginStart = dp(7)
            })
        }
        stack.addView(gestures)
        val tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tools.addView(action("帮我回一句", primary = true) {
            startActivity(Intent(this, ReplyActivity::class.java))
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        tools.addView(action("陪皮崽睡") {
            startActivity(Intent(this, SleepActivity::class.java))
        }.apply { backgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(235, 228, 247)) },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { marginStart = dp(8) })
        stack.addView(tools, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(9) })
        val audioRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        soundToggle = Switch(this).apply {
            text = "音效"
            textSize = 13f
            setTextColor(Ink)
            minHeight = dp(44)
            setOnCheckedChangeListener { _, enabled ->
                if (renderingSound) return@setOnCheckedChangeListener
                soundOwner?.let(sound::stop)
                val saved = AppSettings(this@PlayActivity).writePetSoundInteraction(enabled)
                if (saved == AppSettingsSaveResult.Saved) sound.onSettingsSaved()
                renderSound()
                if (saved != AppSettingsSaveResult.Saved) soundNote.text = "没保存成功，请再试一次。"
            }
        }
        audioRow.addView(soundToggle)
        soundNote = text("", 11f, Muted).apply { gravity = Gravity.END }
        audioRow.addView(soundNote, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        stack.addView(audioRow)
        setContentView(root)
    }

    private fun renderSound() {
        val saved = AppSettings(this).petSound
        renderingSound = true
        soundToggle.isChecked = saved.interaction && !saved.muted && saved.volumePercent > 0
        renderingSound = false
        soundNote.text = if (soundToggle.isChecked) "轻轻喵一声 · 音量键可调" else "打开听皮崽喵喵叫"
    }

    private fun playSound(trick: Trick) {
        val owner = soundOwner ?: return
        val id = when (trick) {
            Trick.HEAD -> PetSoundId.AFFECTION
            Trick.BELLY -> PetSoundId.PROTEST
            Trick.FISH -> PetSoundId.GREETING
        }
        when (sound.request(owner, PetSoundRequest(UUID.randomUUID().toString(), id, PetSoundTrigger.INTERACTION))) {
            PetSoundResult.SUPPRESSED -> soundNote.text = "静音、勿扰、通话或其他声音播放时保持安静"
            PetSoundResult.NOT_READY -> soundNote.text = "猫叫准备中，再摸一下试试"
            PetSoundResult.FAILED -> soundNote.text = "声音没播出来，请关掉音效再打开"
            PetSoundResult.STARTED -> soundNote.text = "喵～ · 音量键可调"
            else -> Unit
        }
    }

    override fun onResume() {
        super.onResume()
        renderSound()
        soundOwner = sound.acquire(PetSoundEnvironment(true, true, true, true, false,
            true, true, true, true, false, false))
        if (::scene.isInitialized) scene.active = true
    }

    override fun onPause() {
        if (::scene.isInitialized) scene.active = false
        soundOwner?.let(sound::release)
        soundOwner = null
        super.onPause()
    }
}

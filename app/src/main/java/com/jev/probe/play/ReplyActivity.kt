package com.jev.probe.play

import android.app.Activity
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.text.Editable
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import com.jev.probe.SettingsActivity
import com.jev.probe.settings.ModelSettingsRuntime
import com.jev.probe.security.SecretMigrationResult
import com.jev.probe.pet.integration.model.ModelRoute
import com.jev.probe.pet.integration.model.MissingModelConfiguration

class ReplyActivity : Activity() {
    private val tasks = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val client = QuickReply()
    private lateinit var modelSettings: ModelSettingsRuntime
    private lateinit var incoming: EditText
    private lateinit var output: EditText
    private lateinit var status: TextView
    private lateinit var generate: Button
    private lateinit var another: Button
    private lateinit var copy: Button
    private var request: Job? = null
    private var previousInput: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        modelSettings = ModelSettingsRuntime.get(this)
        val root = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Paper)
        }
        fitInsets(root, ime = true)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(20))
        }
        root.addView(column)
        val nav = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        nav.addView(action("‹  回小窝") { finish() })
        nav.addView(android.view.View(this), LinearLayout.LayoutParams(0, 1, 1f))
        nav.addView(action("回复设置") { setup() })
        column.addView(nav)
        column.spacing(18)
        column.addView(text("帮我回一句", 27f, bold = true))
        column.spacing(5)
        column.addView(text("一句就好，皮崽帮你接。", 14f, Muted))
        column.spacing(12)
        incoming = edit("把对方刚说的话贴在这里", 240, multiline = true)
        column.addView(incoming)
        column.spacing(9)
        generate = action("给我一句", primary = true) { draft(false) }
        column.addView(generate)
        column.spacing(9)
        status = text("", 13f, Muted).apply {
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        column.addView(status)
        column.spacing(18)

        column.addView(text("皮崽建议", 15f, bold = true))
        column.spacing(7)
        output = edit("生成后可以直接改这句话", 100, multiline = true)
        output.isEnabled = false
        column.addView(output)
        column.spacing(8)
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        another = action("换一句") { draft(true) }
        copy = action("复制", primary = true) {
            val value = output.text.toString().trim()
            if (value.isNotEmpty()) {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("皮崽回复", value))
                status.text = "已复制，回微信就能粘贴。"
            }
        }
        actions.addView(another, LinearLayout.LayoutParams(0, -2, 1f))
        actions.addView(copy, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        column.addView(actions)
        incoming.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                if (previousInput != null && s.toString().trim() != previousInput) {
                    previousInput = null
                    output.text.clear()
                    status.text = ""
                    renderActions()
                }
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
        renderActions()
        column.spacing(12)
        column.addView(text("沿用原来的回复模型。点生成时，这句话会发给你配置的回复服务。", 12f, Muted))
        column.isFocusableInTouchMode = true
        column.requestFocus()
        setContentView(root)
    }

    private fun edit(label: String, limit: Int, multiline: Boolean = false, type: Int = InputType.TYPE_CLASS_TEXT) =
        EditText(this).apply {
            hint = label
            contentDescription = label
            inputType = type or (if (multiline) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
            setTextColor(Ink)
            setHintTextColor(Muted)
            textSize = 15f
            filters = arrayOf(InputFilter.LengthFilter(limit))
            background = rounded(Color.WHITE, 15)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            minLines = if (multiline) 2 else 1
            maxLines = if (multiline) 4 else 1
            gravity = Gravity.TOP or Gravity.START
        }

    private fun LinearLayout.spacing(height: Int) {
        addView(android.view.View(this@ReplyActivity), LinearLayout.LayoutParams(1, dp(height)))
    }

    private fun draft(again: Boolean) {
        if (request?.isActive == true) return
        val text = incoming.text.toString().trim()
        if (text.isEmpty()) {
            status.text = "先贴一句对方说的话。"
            return
        }
        val last = if (again && previousInput == text) output.text.toString() else null
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(incoming.windowToken, 0)
        status.text = "皮崽想一句……"
        incoming.isEnabled = false
        output.isEnabled = false
        generate.isEnabled = false
        copy.isEnabled = false
        another.isEnabled = false
        request = tasks.launch {
            try {
                val cfg = withContext(Dispatchers.IO) {
                    if (modelSettings.prepare() !is SecretMigrationResult.Ready) throw MissingModelConfiguration()
                    val endpoint = modelSettings.provider.endpoint(ModelRoute.REPLY)
                    ReplyConfig(endpoint.url, endpoint.model, endpoint.key, endpoint.headers)
                }
                val answer = withTimeout(25_000) { client.draft(cfg, text, last) }
                output.setText(answer)
                previousInput = text
                status.text = "想发之前，也可以自己改一改。"
            } catch (_: TimeoutCancellationException) {
                status.text = "等太久啦，稍后再试一次。"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: MissingModelConfiguration) {
                status.text = "回复设置还没准备好，点右上角“回复设置”检查并保存。"
            } catch (_: Exception) {
                status.text = "这次没回出来。检查网络和回复设置后再试。"
            } finally {
                incoming.isEnabled = true
                generate.isEnabled = true
                renderActions()
            }
        }
    }

    private fun renderActions() {
        val hasReply = output.text.isNotBlank()
        output.isEnabled = hasReply
        another.isEnabled = hasReply
        copy.isEnabled = hasReply
        for (button in listOf(another, copy)) button.alpha = if (hasReply) 1f else .48f
    }

    private fun setup() {
        if (request?.isActive == true) return
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    override fun onDestroy() {
        tasks.cancel()
        super.onDestroy()
    }

    override fun onStop() {
        if (request?.isActive == true) {
            request?.cancel()
            status.text = "已暂停生成。"
        }
        super.onStop()
    }
}

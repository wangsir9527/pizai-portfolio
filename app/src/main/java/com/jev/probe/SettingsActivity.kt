package com.jev.probe

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import com.jev.probe.pet.core.PresenceMode
import com.jev.probe.pet.memory.KnowledgeAvailability
import com.jev.probe.pet.memory.KnowledgeServices
import com.jev.probe.jev.JudgeClient
import com.jev.probe.jev.ReplyClient
import com.jev.probe.security.SecretId
import com.jev.probe.settings.AppSettingsDraft
import com.jev.probe.settings.AppSettings
import com.jev.probe.settings.PetSoundSettingsCard
import com.jev.probe.settings.AppSettingsSaveResult
import com.jev.probe.settings.SettingsSaveResult
import com.jev.probe.pet.sound.PetSoundSession
import com.jev.probe.settings.DraftModelEndpointProvider
import com.jev.probe.settings.EndpointSettings
import com.jev.probe.settings.ModelSettingsRuntime
import com.jev.probe.settings.ModelSettingsDefaults
import com.jev.probe.settings.SettingsConnectionFeedback
import com.jev.probe.settings.SettingsDraft
import com.jev.probe.settings.SettingsMutationGate
import com.jev.probe.settings.SettingsTestRoute
import com.jev.probe.settings.runSettingsTask
import com.jev.probe.settings.updateVisibleModelSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.roundToInt

class SettingsActivity : AppCompatActivity() {

    private lateinit var appSettings: AppSettings
    private lateinit var modelSettings: ModelSettingsRuntime
    private lateinit var knowledgeServices: KnowledgeServices
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutationButtons = mutableListOf<View>()
    private var mutationProgress: TextView? = null
    private var clearedMode = false
    private val mutationGate = SettingsMutationGate(::renderMutationBusy)
    private val soundSession by lazy { PetSoundSession.get(this) }
    private var soundCard: PetSoundSettingsCard? = null
    private var soundResumed = false

    private val accent = Color.parseColor("#3A7AFE")
    private val ink = Color.parseColor("#111827")
    private val sub = Color.parseColor("#6B7280")
    private val pillOff = Color.parseColor("#EEF1F5")

    /** Selected provider index per card, held so Save can read it back. */
    private var judgeProviderIdx = 0

    private fun dp(v: Int) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).roundToInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appSettings = AppSettings(this)
        modelSettings = ModelSettingsRuntime.get(this)
        knowledgeServices = KnowledgeServices.get(applicationContext)
        window.decorView.setBackgroundColor(Color.parseColor("#F2F3F5"))
        showModelSettingsLoading()
    }

    private fun showModelSettingsLoading() {
        setContentView(text("正在安全读取模型设置…", 14f, sub).apply {
            setPadding(dp(24), dp(32), dp(24), dp(24))
        })
        runTask {
            orchestrateSettingsStartup(
                resumePending = knowledgeServices.wipeCoordinator::resumePending,
                prepareModel = modelSettings::prepare,
                currentModel = modelSettings::currentDraft,
                currentApp = ::currentAppDraft,
                onLoaded = { model, app, isCleared, feedback ->
                    postUi { buildSettings(model, app, isCleared, feedback) }
                },
                onUnavailable = { message -> postUi { showModelSettingsFailure(message) } }
            )
        }
    }

    private fun showModelSettingsFailure(
        message: String = "模型设置暂时无法安全读取，现有设置保持原样，未启用不完整配置。"
    ) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(32), dp(24), dp(24))
        }
        box.addView(text(message, 14f, ink))
        box.addView(primaryBtn("重试") { showModelSettingsLoading() })
        setContentView(box)
    }

    private fun buildSettings(
        savedModel: SettingsDraft,
        savedApp: AppSettingsDraft,
        isCleared: Boolean,
        initialFeedback: String? = null
    ) {
        mutationButtons.clear()
        mutationProgress = null
        clearedMode = isCleared
        soundCard?.pause()

        val scroll = ScrollView(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(22), dp(18), dp(28))
        }
        root.padForSystemBars()   // edge-to-edge: keep the title off the status bar
        scroll.addView(root)

        root.addView(header("设置"))

        // =================== 接口 ===================
        root.addView(section("接口"))

        // --- 判断接口（Jev） ---
        val judgeCard = card()
        judgeCard.addView(cardTitle("判断接口（Jev）"))
        judgeCard.addView(text("读对方消息、给意图判断和候选排序。必须配置。", 12f, sub))

        val judgeBaseEdit = edit(savedModel.judge.baseUrl, ModelSettingsDefaults.JUDGE_BASE_OPENROUTER)
        val judgeModelEdit = edit(savedModel.judge.model, ModelSettingsDefaults.JUDGE_MODEL_OPENROUTER)
        judgeProviderIdx = when (savedModel.judge.provider) {
            ModelSettingsDefaults.PROVIDER_TYPESAFE -> 1
            ModelSettingsDefaults.PROVIDER_CUSTOM -> 2
            else -> 0
        }
        judgeCard.addView(pills(
            listOf("OpenRouter", "TypeSafe 直连", "自定义"), judgeProviderIdx) { idx ->
            judgeProviderIdx = idx
            when (idx) {
                0 -> {
                    judgeBaseEdit.setText(ModelSettingsDefaults.JUDGE_BASE_OPENROUTER)
                    judgeModelEdit.setText(ModelSettingsDefaults.JUDGE_MODEL_OPENROUTER)
                }
                1 -> {
                    judgeBaseEdit.setText(ModelSettingsDefaults.JUDGE_BASE_TYPESAFE)
                    judgeModelEdit.setText(ModelSettingsDefaults.JUDGE_MODEL_TYPESAFE)
                }
                // Custom POSTs the box verbatim, so a preset HOST left in the box
                // would hit the API root. Expand it into the full endpoint the
                // preset would have used; anything hand-typed is left alone.
                2 -> judgeBaseEdit.setText(expandJudgeUrl(judgeBaseEdit.text.toString()))
            }
        })
        judgeCard.addView(label("Base URL"))
        judgeCard.addView(judgeBaseEdit)
        judgeCard.addView(text("OpenRouter 拼 /alpha/decisions；TypeSafe 拼 /v1/systemone；自定义按原样 POST。",
            11f, sub))
        judgeCard.addView(label("密钥"))
        judgeCard.addView(edit(savedModel.keys.getValue(SecretId.JUDGE_API_KEY), "sk-...", password = true).also { judgeKeyEdit = it })
        judgeCard.addView(label("模型"))
        judgeCard.addView(judgeModelEdit)
        val judgeResult = resultText()
        judgeCard.addView(cardBtn("测试判断") {
            val base = judgeBaseEdit.text.toString().trim()
            val key = judgeKeyEdit.text.toString().trim()
            val model = judgeModelEdit.text.toString().trim()
            if (key.isBlank()) { judgeResult.text = "请先填密钥"; return@cardBtn }
            judgeResult.text = "测试中…"
            // Provider follows the address when it is still a known preset host,
            // so a stale pill selection cannot send a TypeSafe path to OpenRouter.
            val provider = resolveJudgeProvider(judgeProviderIdx, base)
            if (provider == ModelSettingsDefaults.PROVIDER_CUSTOM && base.isBlank()) {
                judgeResult.text = "自定义档要填完整 URL（带路径）"; return@cardBtn
            }
            // Custom means we know nothing about the endpoint — guessing a model
            // name here would test something the user never asked for.
            if (provider == ModelSettingsDefaults.PROVIDER_CUSTOM && model.isBlank()) {
                judgeResult.text = "请填写模型名"; return@cardBtn
            }
            val probe = DraftModelEndpointProvider(savedModel.copy(
                judge = EndpointSettings(provider, base.ifBlank { defaultJudgeBase(provider) },
                    model.ifBlank { defaultJudgeModel(provider) }),
                keys = savedModel.keys + (SecretId.JUDGE_API_KEY to key)))
            runTask {
                val t0 = System.currentTimeMillis()
                val demo = ChatSnapshot("连通测试", listOf(
                    Msg("other", "在吗？"), Msg("me", "在")))
                runSettingsTask(
                    task = { JudgeClient(probe).judge(demo, appSettings.relationship) },
                    onComplete = { outcome ->
                        val a = outcome.getOrNull()
                        val ms = System.currentTimeMillis() - t0
                        judgeResult.text = if (a == null || a.error != null)
                            SettingsConnectionFeedback.failureStatus(SettingsTestRoute.JUDGE, null)
                        else "成功 ${ms}ms · 意图=${a.trueIntent?.choice ?: "?"}" +
                            "（置信 ${pct(a.trueIntent?.confidence)}）"
                    }
                )
            }
        })
        judgeCard.addView(judgeResult)
        root.addView(judgeCard)

        // --- 回复接口 ---
        val replyCard = card()
        replyCard.addView(cardTitle("回复接口"))
        replyCard.addView(text("生成 3 条候选回复。任何 OpenAI 兼容地址，填到 /v1 为止。", 12f, sub))

        val replyBaseEdit = edit(savedModel.reply.baseUrl, ModelSettingsDefaults.REPLY_BASE)
        val replyModelEdit = edit(savedModel.reply.model, ModelSettingsDefaults.REPLY_MODEL)
        val replyIdx = when (savedModel.reply.baseUrl.trim().trimEnd('/')) {
            ModelSettingsDefaults.REPLY_BASE -> 0
            ModelSettingsDefaults.DEEPSEEK_BASE -> 1
            ModelSettingsDefaults.DASHSCOPE_BASE -> 2
            else -> 3
        }
        replyCard.addView(pills(
            listOf("OpenRouter", "DeepSeek 官方", "通义兼容", "自定义"), replyIdx) { idx ->
            when (idx) {
                0 -> { replyBaseEdit.setText(ModelSettingsDefaults.REPLY_BASE); replyModelEdit.setText(ModelSettingsDefaults.REPLY_MODEL) }
                1 -> { replyBaseEdit.setText(ModelSettingsDefaults.DEEPSEEK_BASE); replyModelEdit.setText(ModelSettingsDefaults.DEEPSEEK_MODEL) }
                2 -> { replyBaseEdit.setText(ModelSettingsDefaults.DASHSCOPE_BASE); replyModelEdit.setText(ModelSettingsDefaults.DASHSCOPE_MODEL) }
            }
        })
        replyCard.addView(label("Base URL"))
        replyCard.addView(replyBaseEdit)
        replyCard.addView(label("密钥"))
        replyCard.addView(edit(savedModel.keys.getValue(SecretId.REPLY_API_KEY), "留空则用判断接口密钥", password = true).also { replyKeyEdit = it })
        replyCard.addView(label("模型"))
        replyCard.addView(replyModelEdit)
        val replyResult = resultText()
        replyCard.addView(cardBtn("测试回复") {
            val base = replyBaseEdit.text.toString().trim()
            val model = replyModelEdit.text.toString().trim()
            val draft = savedModel.copy(
                reply = EndpointSettings(ModelSettingsDefaults.PROVIDER_OPENAI,
                    base.ifBlank { ModelSettingsDefaults.REPLY_BASE },
                    model.ifBlank { ModelSettingsDefaults.REPLY_MODEL }),
                keys = savedModel.keys + mapOf(
                    SecretId.JUDGE_API_KEY to judgeKeyEdit.text.toString().trim(),
                    SecretId.REPLY_API_KEY to replyKeyEdit.text.toString().trim()))
            val probe = DraftModelEndpointProvider(draft)
            if (probe.endpoint(com.jev.probe.pet.integration.model.ModelRoute.REPLY).key.isBlank()) { replyResult.text = "请先填密钥（或填判断接口密钥）"; return@cardBtn }
            replyResult.text = "测试中…"
            runTask {
                val t0 = System.currentTimeMillis()
                runSettingsTask(
                    task = { ReplyClient(probe).ping() },
                    onComplete = { outcome ->
                        val ms = System.currentTimeMillis() - t0
                        replyResult.text = outcome.fold(
                            onSuccess = { SettingsConnectionFeedback.success(SettingsTestRoute.REPLY, ms) },
                            onFailure = { SettingsConnectionFeedback.failure(SettingsTestRoute.REPLY, it) }
                        )
                    }
                )
            }
        })
        replyCard.addView(replyResult)
        root.addView(replyCard)

        // =================== 分析 ===================
        root.addView(section("分析"))
        val card2 = card()
        card2.addView(label("关系描述（给 Jev 判断用）"))
        val relEdit = edit(savedApp.relationship, AppSettings.DEFAULT_RELATIONSHIP)
        card2.addView(relEdit)
        card2.addView(label("会话白名单（每行一个关键词，空=所有会话）"))
        val wlEdit = edit(savedApp.whitelist.joinToString("\n"), "留空则对所有会话生效").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE; minLines = 2
        }
        card2.addView(wlEdit)
        val autoRow = toggleRow("对方发消息时自动分析", savedApp.autoAnalyze)
        card2.addView(autoRow)

        // --- OCR 兜底（B 阶段）---
        val ocrFallbackRow = toggleRow("树读不到正文时用 OCR 兜底", savedApp.ocrFallback)
        card2.addView(ocrFallbackRow)
        card2.addView(text("飞书正文是画上去的、微信伪装失效时也读不到，这时截一次屏本地识别（不上传）。", 11f, sub))
        val ocrAutoRow = toggleRow("OCR 模式自动分析", savedApp.ocrAutoAnalyze)
        card2.addView(ocrAutoRow)
        card2.addView(text("关闭时 OCR 认完只亮悬浮球，点一下再分析。", 11f, sub))

        // --- 知识库 / 关联上下文（D 阶段） ---
        val ctxRow = toggleRow("记录聊天历史（只存本机，用于关联上下文）", savedApp.contextEnabled)
        card2.addView(ctxRow)
        card2.addView(text("关闭时不写任何聊天内容到磁盘；笔记与联系人匹配仍然照常工作。", 11f, sub))
        card2.addView(label("注入最近历史条数（0–100）"))
        val ctxCountEdit = edit(savedApp.contextHistoryCount.toString(), "30").apply {
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        card2.addView(ctxCountEdit)
        card2.addView(cardBtn("知识库与联系人") {
            startActivity(android.content.Intent(this, KnowledgeActivity::class.java))
        })
        val kbResult = resultText()
        card2.addView(registerMutationButton(cardBtn("重试知识库升级") {
            runTask {
                executeSettingsActivityMigration(
                    gate = mutationGate,
                    migrate = { knowledgeServices.retryCaptureStartup() },
                    onComplete = { outcome ->
                        kbResult.text = outcome.fold(
                            onSuccess = { result ->
                                knowledgeRetryFeedback(
                                    result,
                                    recoverableMigrationFailure =
                                        knowledgeServices.router.availability.value is
                                            KnowledgeAvailability.RecoverableFailure
                                )
                            },
                            onFailure = { "本地知识库升级失败，原数据保持不变，可以稍后重试" }
                        )
                    }
                )
            }
        }))
        card2.addView(kbResult)
        root.addView(card2)

        // =================== 外观 ===================
        root.addView(section("外观"))
        val card3 = card()
        val opacityLabel = label("悬浮窗不透明度：${savedApp.overlayOpacity}%")
        card3.addView(opacityLabel)
        card3.addView(text("越低越透，越能看清下面的聊天", 12f, sub))
        val seek = SeekBar(this).apply {
            max = 40; progress = savedApp.overlayOpacity - 60  // 60..100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, u: Boolean) {
                    opacityLabel.text = "悬浮窗不透明度：${p + 60}%"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        card3.addView(seek)
        val presenceRow = toggleRow("活跃陪伴（完整显示并增加主动互动）",
            savedApp.petPresenceMode == PresenceMode.ACTIVE)
        card3.addView(presenceRow)
        card3.addView(text("低打扰：边缘缩进、场景触发、随叫随到", 12f, sub))
        val fixedPositionRow = toggleRow("固定皮崽位置", savedApp.petFixedPosition)
        card3.addView(fixedPositionRow)
        card3.addView(text("禁止自动走动，仍可手动拖动和使用分析", 12f, sub))
        root.addView(card3)

        root.addView(section("声音"))
        val sounds = PetSoundSettingsCard(this, savedApp.petSound, soundSession, mutationGate)
        soundCard = sounds
        root.addView(sounds)
        if (soundResumed) sounds.resume()

        // =================== 本机数据 ===================
        root.addView(section("本机数据"))
        val localDataCard = card()
        localDataCard.addView(cardTitle("清除本机数据"))
        localDataCard.addView(text(
            "两个入口范围不同。清除前会再次展示影响范围，处理中不会同时保存设置。",
            12f,
            sub
        ))
        SettingsWipeTarget.entries.forEach { target ->
            val button = if (target.dangerous) {
                dangerBtn(target.buttonLabel) { requestWipe(target) }
            } else {
                cardBtn(target.buttonLabel) { requestWipe(target) }
            }
            localDataCard.addView(registerMutationButton(button))
        }
        mutationProgress = resultText().also { status ->
            status.text = initialFeedback.orEmpty()
            localDataCard.addView(status)
        }
        root.addView(localDataCard)

        // =================== 关于与隐私 ===================
        root.addView(section("关于与隐私"))
        val aboutCard = card()
        aboutCard.addView(text(
            "这个 App 会读取你当前聊天窗口的文字，发给你自己配置的模型接口做判断和起草回复。作者不运营服务器，收不到你的数据。",
            12f, sub))
        aboutCard.addView(cardBtn("隐私政策") { openUrl(PRIVACY_URL) })
        aboutCard.addView(cardBtn("开源仓库") { openUrl(REPO_URL) })
        aboutCard.addView(text(versionLabel(), 11f, sub).apply { setPadding(0, dp(10), 0, dp(2)) })
        root.addView(aboutCard)

        // =================== 保存 ===================
        val saveButton = primaryBtn("保存全部设置") {
            val judgeBaseTyped = judgeBaseEdit.text.toString().trim()
            val judgeProv = resolveJudgeProvider(judgeProviderIdx, judgeBaseTyped)
            val judgeModelTyped = judgeModelEdit.text.toString().trim()
            val modelDraft = updateVisibleModelSettings(
                saved = savedModel,
                judge = EndpointSettings(judgeProv,
                    when {
                        judgeBaseTyped.isNotBlank() -> judgeBaseTyped
                        judgeProv == ModelSettingsDefaults.PROVIDER_CUSTOM -> ""
                        else -> defaultJudgeBase(judgeProv)
                    },
                    when {
                        judgeModelTyped.isNotBlank() -> judgeModelTyped
                        judgeProv == ModelSettingsDefaults.PROVIDER_CUSTOM -> ""
                        else -> defaultJudgeModel(judgeProv)
                    }),
                reply = EndpointSettings(ModelSettingsDefaults.PROVIDER_OPENAI,
                    replyBaseEdit.text.toString().trim().ifBlank { ModelSettingsDefaults.REPLY_BASE },
                    replyModelEdit.text.toString().trim().ifBlank { ModelSettingsDefaults.REPLY_MODEL }),
                judgeKey = judgeKeyEdit.text.toString().trim(),
                replyKey = replyKeyEdit.text.toString().trim()
            )
            val appDraft = AppSettingsDraft(
                relationship = relEdit.text.toString(),
                whitelist = wlEdit.text.toString().split("\n")
                    .map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
                autoAnalyze = (autoRow.tag as? Boolean) ?: true,
                ocrFallback = (ocrFallbackRow.tag as? Boolean) ?: true,
                ocrAutoAnalyze = (ocrAutoRow.tag as? Boolean) ?: false,
                contextEnabled = (ctxRow.tag as? Boolean) ?: false,
                contextHistoryCount = ctxCountEdit.text.toString().trim()
                    .toIntOrNull()?.coerceIn(0, 100) ?: 30,
                overlayOpacity = seek.progress + 60,
                petPresenceMode = if ((presenceRow.tag as? Boolean) == true)
                    PresenceMode.ACTIVE else PresenceMode.LOW_DISTURBANCE,
                petFixedPosition = (fixedPositionRow.tag as? Boolean) ?: false,
                petSound = sounds.draft)
            val wasCleared = clearedMode
            runTask {
                executeSettingsActivitySave(
                    gate = mutationGate,
                    cleared = wasCleared,
                    normalSave = {
                        modelSettings.save(modelDraft, appDraft).also {
                            if (it.app == AppSettingsSaveResult.Saved) soundSession.onSettingsSaved()
                        }
                    },
                    dedicatedSave = {
                        modelSettings.replaceClearedWithValidatedSettings(
                            modelDraft,
                            appDraft,
                            knowledgeServices.captureFence::onModelConfigured
                        ).also { if (it is SettingsSaveResult.Saved) soundSession.onSettingsSaved() }
                    },
                    onComplete = { result ->
                        result.fold(
                            onSuccess = { outcome ->
                                if (outcome.reconfigured) clearedMode = false
                                Toast.makeText(this, outcome.message, Toast.LENGTH_SHORT).show()
                            },
                            onFailure = {
                                Toast.makeText(this, "设置未保存，请检查后重试", Toast.LENGTH_SHORT).show()
                            }
                        )
                    }
                )
            }
        }
        root.addView(registerMutationButton(saveButton))

        setContentView(scroll)
    }

    private fun currentAppDraft() = appSettings.currentDraft()

    private fun requestWipe(target: SettingsWipeTarget) {
        runTask {
            executeSettingsActivityWipe(
                gate = mutationGate,
                target = target,
                preview = knowledgeServices.wipeCoordinator::preview,
                confirm = ::showWipeConfirmation,
                resumePending = knowledgeServices.wipeCoordinator::resumePending,
                clearKnowledge = knowledgeServices.wipeCoordinator::clearKnowledgeAndHistory,
                clearAll = knowledgeServices.wipeCoordinator::clearAllLocalData,
                onComplete = { outcome ->
                    outcome.fold(
                        onSuccess = { result ->
                            if (result != null) {
                                publishSettingsWipeResult(
                                    result = result,
                                    showBlank = { model, app, feedback ->
                                        buildSettings(model, app, true, feedback)
                                    },
                                    showFeedback = { feedback -> mutationProgress?.text = feedback }
                                )
                            }
                        },
                        onFailure = {
                            mutationProgress?.text =
                                "清除尚未完成，已暂停相关功能，可重试"
                        }
                    )
                }
            )
        }
    }

    private suspend fun showWipeConfirmation(
        confirmation: SettingsWipeConfirmation
    ): Boolean = suspendCancellableCoroutine { continuation ->
        val dialog = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(confirmation.title)
            .setMessage(confirmation.message)
            .setPositiveButton(confirmation.positiveLabel) { _, _ ->
                if (continuation.isActive) continuation.resume(true)
            }
            .setNegativeButton("取消") { _, _ ->
                if (continuation.isActive) continuation.resume(false)
            }
            .create()
        dialog.setOnCancelListener {
            if (continuation.isActive) continuation.resume(false)
        }
        continuation.invokeOnCancellation {
            dialog.dismiss()
        }
        dialog.show()
    }

    private fun registerMutationButton(button: TextView): TextView = button.also {
        mutationButtons += it
        it.isEnabled = !mutationGate.isBusy
        it.alpha = if (mutationGate.isBusy) 0.45f else 1f
    }

    private fun renderMutationBusy(busy: Boolean) {
        soundCard?.setBusy(busy)
        mutationButtons.forEach { button ->
            button.isEnabled = !busy
            button.alpha = if (busy) 0.45f else 1f
        }
        mutationProgress?.text = if (busy) "正在处理，请稍候…" else ""
    }

    // Held as fields because reply testing and save read the judge key fallback.
    private lateinit var judgeKeyEdit: EditText
    private lateinit var replyKeyEdit: EditText

    private fun providerOf(idx: Int) = when (idx) {
        1 -> ModelSettingsDefaults.PROVIDER_TYPESAFE
        2 -> ModelSettingsDefaults.PROVIDER_CUSTOM
        else -> ModelSettingsDefaults.PROVIDER_OPENROUTER
    }

    /**
     * The provider actually implied by what is in the address box. A preset host
     * carries its own path (`/alpha/decisions`, `/v1/systemone`), so leaving that
     * host in the box while the pill says something else would POST the wrong
     * path — or, for custom, the bare API root.
     */
    private fun resolveJudgeProvider(idx: Int, base: String): String =
        when (base.trim().trimEnd('/')) {
            ModelSettingsDefaults.JUDGE_BASE_OPENROUTER -> ModelSettingsDefaults.PROVIDER_OPENROUTER
            ModelSettingsDefaults.JUDGE_BASE_TYPESAFE -> ModelSettingsDefaults.PROVIDER_TYPESAFE
            else -> providerOf(idx)
        }

    /** The full endpoint a preset host would have been expanded to. */
    private fun expandJudgeUrl(base: String): String = when (base.trim().trimEnd('/')) {
        ModelSettingsDefaults.JUDGE_BASE_OPENROUTER -> ModelSettingsDefaults.JUDGE_BASE_OPENROUTER + "/alpha/decisions"
        ModelSettingsDefaults.JUDGE_BASE_TYPESAFE -> ModelSettingsDefaults.JUDGE_BASE_TYPESAFE + "/v1/systemone"
        else -> base.trim()
    }

    private fun defaultJudgeBase(provider: String): String =
        if (provider == ModelSettingsDefaults.PROVIDER_TYPESAFE) ModelSettingsDefaults.JUDGE_BASE_TYPESAFE
        else ModelSettingsDefaults.JUDGE_BASE_OPENROUTER

    private fun defaultJudgeModel(provider: String): String =
        if (provider == ModelSettingsDefaults.PROVIDER_TYPESAFE) ModelSettingsDefaults.JUDGE_MODEL_TYPESAFE
        else ModelSettingsDefaults.JUDGE_MODEL_OPENROUTER

    /** Opens an external link; swallows the failure with a toast rather than crashing. */
    private fun openUrl(url: String) {
        runCatching {
            startActivity(
                android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure {
            Toast.makeText(this, "打不开浏览器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun versionLabel(): String = try {
        val pi = packageManager.getPackageInfo(packageName, 0)
        "版本 v${pi.versionName}（${pi.longVersionCode}）"
    } catch (e: Exception) {
        "版本 —"
    }

    private fun pct(d: Double?): String =
        if (d == null) "?" else "${(d * 100).roundToInt()}%"

    /** Horizontal selectable pills; calls [onPick] with the chosen index. */
    private fun pills(options: List<String>, initial: Int, onPick: (Int) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val views = ArrayList<TextView>()
        options.forEachIndexed { i, opt ->
            val pill = TextView(this).apply {
                text = opt; textSize = 12.5f; gravity = Gravity.CENTER
                setPadding(dp(13), dp(7), dp(13), dp(7))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(7) }
            }
            views.add(pill)
            pill.setOnClickListener {
                views.forEachIndexed { j, v -> paintPill(v, j == i) }
                onPick(i)
            }
            row.addView(pill)
        }
        views.forEachIndexed { j, v -> paintPill(v, j == initial) }
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        return scroller
    }

    private fun paintPill(v: TextView, on: Boolean) {
        v.setTextColor(if (on) Color.WHITE else sub)
        v.setTypeface(v.typeface, if (on) Typeface.BOLD else Typeface.NORMAL)
        v.background = round(dp(9), if (on) accent else pillOff)
    }

    private fun toggleRow(labelText: String, initial: Boolean): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(2)); tag = initial
        }
        val lab = text(labelText, 14f, ink).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sw = TextView(this).apply {
            text = if (initial) "开" else "关"; textSize = 13f; gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (initial) Color.WHITE else sub)
            background = round(dp(10), if (initial) accent else Color.parseColor("#E5E7EB"))
            setPadding(dp(18), dp(6), dp(18), dp(6))
        }
        sw.setOnClickListener {
            val now = !((row.tag as? Boolean) ?: true); row.tag = now
            sw.text = if (now) "开" else "关"
            sw.setTextColor(if (now) Color.WHITE else sub)
            sw.background = round(dp(10), if (now) accent else Color.parseColor("#E5E7EB"))
        }
        row.addView(lab); row.addView(sw)
        return row
    }

    // atoms
    private fun header(t: String) = text(t, 24f, ink, bold = true).apply { setPadding(0, 0, 0, dp(4)) }
    private fun section(t: String) = text(t, 12f, sub, bold = true).apply { setPadding(dp(2), dp(16), 0, dp(6)) }
    private fun label(t: String) = text(t, 13f, ink, bold = true).apply { setPadding(0, dp(12), 0, dp(4)) }
    private fun cardTitle(t: String) = text(t, 16f, ink, bold = true).apply { setPadding(0, dp(10), 0, dp(4)) }
    private fun resultText() = text("", 12.5f, sub).apply { setPadding(0, dp(10), 0, dp(2)) }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = round(dp(14), Color.WHITE)
        setPadding(dp(14), dp(4), dp(14), dp(14))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(10) }
    }

    private fun edit(value: String, hint: String, password: Boolean = false) = EditText(this).apply {
        setText(value); this.hint = hint; textSize = 14f; setTextColor(ink)
        setHintTextColor(Color.parseColor("#9CA3AF"))
        background = round(dp(8), Color.parseColor("#F3F4F6"))
        setPadding(dp(10), dp(10), dp(10), dp(10))
        // Masked, not VISIBLE_PASSWORD: an API key should not sit in plain sight.
        if (password) inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(2) }
    }

    private fun text(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = t; textSize = size; setTextColor(color); if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun primaryBtn(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 15f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE); background = round(dp(12), accent)
        setPadding(dp(16), dp(13), dp(16), dp(13))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(18) }
        setOnClickListener { onClick() }
    }

    /** Outlined button sized for inside a card. */
    private fun cardBtn(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 14f; gravity = Gravity.CENTER; setTypeface(typeface, Typeface.BOLD)
        setTextColor(accent); background = round(dp(10), Color.WHITE, stroke = true)
        setPadding(dp(14), dp(10), dp(14), dp(10))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) }
        setOnClickListener { onClick() }
    }

    private fun dangerBtn(label: String, onClick: () -> Unit) = cardBtn(label, onClick).apply {
        setTextColor(Color.parseColor("#C2413B"))
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(Color.WHITE)
            setStroke(dp(1), Color.parseColor("#E7AAA6"))
        }
    }

    private fun round(radius: Int, color: Int, stroke: Boolean = false) = GradientDrawable().apply {
        cornerRadius = radius.toFloat(); setColor(color); if (stroke) setStroke(dp(1), accent)
    }

    private fun runTask(block: suspend () -> Unit) {
        if (!scope.isActive) return
        scope.launch { block() }
    }

    private fun postUi(block: () -> Unit) {
        if (scope.isActive) block()
    }

    override fun onResume() {
        super.onResume()
        soundResumed = true
        soundCard?.resume()
    }

    override fun onPause() {
        soundResumed = false
        soundCard?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        soundCard?.pause()
        destroySettingsActivity(mutationGate) { scope.cancel() }
        super.onDestroy()
    }

    companion object {
        private const val PRIVACY_URL = "https://chatjevs.com/privacy.html"
        private const val REPO_URL = "https://github.com/jev-chat/jev-chat-jarvis"
    }
}

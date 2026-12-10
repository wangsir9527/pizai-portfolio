# Pizai Local Meow Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让皮崽拥有可试听、可静音、默认安静的本地自然短猫叫，且不影响通话、音乐、微信分析或现有密钥保存。

**Architecture:** 纯音频准入策略＋单流短音效执行器，音效只接受白名单 ID；使用平台 SoundPool，不申请麦克风、不接语音系统或声音 SDK。配置和独立主动预算纳入已有 AppSettings 的清除/锁边界，不升级数据库，不复用主动文字预算。

**Tech Stack:** Kotlin、SoundPool、AudioManager、NotificationManager、现有 Handler/JUnit/Robolectric；minSdk 30、targetSdk 35、JVM 17，无新增运行时依赖。

**Spec:** [已确认设计](D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1/docs/superpowers/specs/2026-10-09-pizai-motion-and-meow-design.md)，本批覆盖 §6 及相关 §7–9；与 [B 批计划](D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1/docs/superpowers/plans/2026-10-09-pizai-natural-motion.md) 共用已确认场景元数据和唯一 host。

## Global Constraints

- 初始提供打招呼、撒娇、轻抗议三种，单段约 0.3–1.2 秒；软萌、自然短猫叫，不用尖锐长叫或人声模拟“喵”。
- “互动猫叫”默认关闭；“偶尔主动叫”独立开关，默认关闭。
- 主动叫仅在活跃陪伴、桌面可见且没有其他打扰条件时允许；初始每日最多 3 次，两次至少间隔 30 分钟。
- 互动猫叫至少间隔 5 秒；重复事件和连点合并，任意时刻最多播放一段，不叠音、不循环。
- 提供音效音量、一键静音和明确的试听按钮；试听同样服从静音、勿扰与通话限制，不暗中提升系统音量。
- 静音/振动、勿扰、通话/通信模式、已有媒体播放、锁屏、隐藏、权限失效或状态未知时保持无声。播放中失去允许条件则立即停止。
- 不修改系统音量、铃声模式、勿扰设置或获取电话/录音权限；资源加载未完成时不积压请求。
- 每个音效必须记录来源、许可证和再分发依据，并实际试听；没有合法素材或试听验收时，不将猫叫标为完成。
- 配置和必要预算可恢复；正在播放的音效与瞬时路径不持久化，服务重建后从安静停靠开始。
- 测试集中在 `app/src/test/java/com/jev/probe/pet/sound/`；设置回归放原统一 `settings/` 子目录；不运行清除手机生产配置的测试。
- 不改模型密钥、无障碍身份或微信设置；不卸载、不清数据、不推送、不安装；手机带走，设备听感和 OEM 音频状态验证待用户回来。

## Review Focus

1. 声音尚未加载或回调迟到，不能在后来突然响；Task 2 的代次/close/加载失败测试。
2. 重启、午夜、时钟回拨及偏好写失败不能重置预算而超额叫；Task 1/3 的持久预算测试。
3. 把自身短音效误判为外部音乐，或未知系统状态被当作允许；Task 2/4 检查拒绝与播放中停止，真机检验保留。
4. 设置试听页面与宠物服务各建播放器不能叠音；Task 2/4 使用应用内共享单流所有者，离开试听页/服务关闭各自撤销。
5. “清空所有本地数据”漏清新配置/预算，或声音保存覆盖模型配置；Task 3 的严格 reconfigure/wipe/failed-save 回归。

---

## 现状、来源与执行约定

起点同 B 批 `2c65845`，现无产品音频播放器与 raw 音效资源。用户已确认声音默认值；具体素材未试听，不提前宣称音效完成。

官方 API 已核对：[SoundPool](https://developer.android.com/reference/android/media/SoundPool) 提供短音效与加载回调；[AudioManager](https://developer.android.com/reference/android/media/AudioManager) 可查询铃声、模式与音乐活动；[NotificationManager](https://developer.android.com/reference/android/app/NotificationManager) 可查询当前勿扰过滤状态。仅查询，不申请修改系统策略的权限。

候选合法来源（尚未下载/试听，不能计为可交付资源）：

- [tuberatanka / cat meow](https://freesound.org/people/tuberatanka/sounds/110011/)：来源页标记 CC0，原1.544s，需合法取得、裁掉静默且试听后才判断是否可满足时长。
- [skymary / cat meow short](https://freesound.org/people/skymary/sounds/412017/)：CC0，原1.750s，同上。
- [steprock / cat-meow-annoyed](https://beta.freesound.org/people/steprock/sounds/845517/)：CC0，原2.227s，可评估短轻抗议片段。平台如需登录则不绕过登录或替用户注册。
- [Dan Crosby / Meow.ogg](https://commons.wikimedia.org/wiki/File:Meow.ogg)：0.8s，CC BY-SA 3.0，若采用需署名、附许可证并以相同许可证分发声音/改编版本；不能把有许可的原录音说成自制。

优先取得不同 CC0 自然录音；三种角色语气须各自试听，不把一个录音改速度三次算作三种已验收声线。不得从无许可视频抓取或用合成电子音冒充真猫叫。

逐项写测试 → 实际 RED → 实现 → 同命令 GREEN → 相邻回归 → 中文提交。Gradle 使用 B 计划中的 `Invoke-PizaiGradle` 函数；异常环境不是 RED。执行授权沿用本轮异步确认卡的实际回复，无回复时停在计划。

## 文件与固定接口

| 文件（相对仓库） | 单一责任 |
|---|---|
| `app/src/main/java/com/jev/probe/pet/sound/PetSoundPolicy.kt` | 声音白名单、系统准入、冷却与主动预算纯函数 |
| `app/src/main/java/com/jev/probe/pet/sound/PetSoundPlayer.kt` | 单流/去重/资源就绪/结果/取消，不读 Android 设置 |
| `app/src/main/java/com/jev/probe/pet/sound/AndroidPetSoundEngine.kt` | SoundPool 封装、真实加载、play/stop/release |
| `app/src/main/java/com/jev/probe/pet/sound/AndroidPetAudioState.kt` | 系统状态查询与播放中变化监测，未知保守拒绝 |
| `app/src/main/java/com/jev/probe/pet/sound/PetSoundCatalog.kt` | 仅合法已审核 raw 音效 ID 与时长映射 |
| `app/src/main/java/com/jev/probe/pet/sound/PetSoundSession.kt` | 应用内唯一播放所有者；服务/试听 token 互斥，释放不复活 |
| `app/src/main/java/com/jev/probe/settings/SettingsDraft.kt`、`AppSettings.kt` | 普通设置与声音预算在同一 wipe/lock 边界内持久化 |
| `app/src/main/java/com/jev/probe/SettingsActivity.kt`、`capture/ChatCaptureComposition.kt` | 开关/音量/试听、一键静音与触摸/自主触发接入 |
| `app/src/main/res/raw/pet_meow_*.ogg`、`art/pizai-meow-v1/` | 三份采用资源、来源许可、源文件hash、裁剪参数、试听说明 |
| `app/src/test/java/com/jev/probe/pet/sound/` | 纯策略、fake 引擎、真实 Android 属性及生命周期回归 |
| `app/src/test/java/com/jev/probe/settings/` | 保存/重进/失败/清空/重配兼容回归 |
| `docs/pizai-local-meow-acceptance.md`、`apk/pizai-local-meow/` | 本地门禁、听感/设备待验、最终包及回滚证据 |

```kotlin
enum class PetSoundId { GREETING, AFFECTION, PROTEST }
enum class PetSoundTrigger { INTERACTION, PROACTIVE, PREVIEW }
data class PetSoundSettings(val interaction: Boolean = false,
    val proactive: Boolean = false, val muted: Boolean = false, val volumePercent: Int = 20)
data class PetSoundEnvironment(val known: Boolean, val ringerNormal: Boolean,
    val dndAllowsAll: Boolean, val audioModeNormal: Boolean, val externalMediaActive: Boolean,
    val streamAudible: Boolean, val unlocked: Boolean, val visible: Boolean,
    val permitted: Boolean, val activeMode: Boolean, val home: Boolean)
data class PetSoundBudget(val day: String = "", val proactiveCount: Int = 0,
    val lastProactiveEpochMs: Long = 0, val lastInteractionEpochMs: Long = 0)
data class PetSoundRequest(val id: String, val sound: PetSoundId, val trigger: PetSoundTrigger)
enum class PetSoundResult { STARTED, DISABLED, SUPPRESSED, COOLDOWN, BUDGET,
    DUPLICATE, NOT_READY, FAILED, CLOSED }
interface PetSoundEngine {
    fun ready(sound: PetSoundId): Boolean
    fun play(sound: PetSoundId, volume: Float): Boolean
    fun stop()
    fun close()
}
interface PetSoundBudgetStore {
    fun load(): PetSoundBudget
    fun save(value: PetSoundBudget): Boolean
}
```

`PetSoundPolicy.decide(settings, environment, budget, request, epochMs, day)` 返回 `PetSoundResult`（准入为 STARTED，非实际播放证据）；`reserve(budget, request, epochMs, day)` 返回下一预算。`PetSoundPlayer(engine, store, nowEpochMs, localDay, environment)` 提供 `request(request, settings): PetSoundResult`、`onEnvironmentChanged()`、`stop()`、`close()`，执行器的 STARTED 只表示引擎接受播放请求，不能说用户已听到。

## Task 1：默认、静音、冷却及独立预算

**Files:** `PetSoundPolicy.kt`，测试 `PetSoundPolicyTest.kt`。

**Interfaces:** 消费上表 settings/environment/budget/request；返回确定性拒绝或准入及预算新值，不依赖 Android。

- [ ] 写 RED：默认互动/主动关闭；PREVIEW 仅绕过两种触发开关，不绕过 muted/音量0/系统状态；UNKNOWN/静音/振动/勿扰/媒体/通信/锁屏/隐藏/撤权全部拒绝。

```kotlin
@Test fun previewDoesNotBypassUnknownSystemState() {
    val environment = PetSoundEnvironment(false, true, true, true, false,
        true, true, true, true, true, true)
    assertEquals(PetSoundResult.SUPPRESSED, PetSoundPolicy.decide(
        PetSoundSettings(), environment, PetSoundBudget(),
        PetSoundRequest("preview-1", PetSoundId.GREETING, PetSoundTrigger.PREVIEW),
        100_000L, "2026-10-10"))
}
```

- [ ] `Invoke-PizaiGradle :app:testDebugUnitTest --tests '*PetSoundPolicyTest'` 得到实际 RED。
- [ ] 实现5秒互动冷却、主动仅ACTIVE+HOME+安全可见、同日最多3次和30分钟间隔。采用Asia/Shanghai日界，与原文字预算分开；时钟回拨/未来时间戳保守拒绝，不重置预算获取额外次数。试听也使用5秒连点保护，不扣主动每日预算。
- [ ] 边界测试4999/5000ms、29m59s/30m、3次上限、跨午夜、回拨、格式损坏和volume负值/大值；GREEN 后提交 `实现皮崽猫叫准入与独立冷却预算`。

## Task 2：单流播放器、真实素材与音频状态

**Files:** `PetSoundPlayer.kt`、`AndroidPetSoundEngine.kt`、`AndroidPetAudioState.kt`、`PetSoundCatalog.kt`、raw/art；测试 `PetSoundPlayerTest.kt`、`PetSoundAssetTest.kt`、`AndroidPetAudioStateTest.kt`。

**Interfaces:** 消费白名单engine/store，按上表player API执行；engine用 `SoundPool.Builder().setMaxStreams(1)`，AudioAttributes为SONIFICATION，不请求音频焦点压低其他媒体、不修改系统音量。

- [ ] 写 RED：not-ready 不缓存请求；预加载完成后不会自己响；重复ID拒绝；连点不叠音；save预算失败不播放；close后强投load/monitor回调不会重启。

```kotlin
@Test fun loadingDoesNotQueueSurprisePlayback() {
    var ready = false
    var plays = 0
    val engine = object : PetSoundEngine {
        override fun ready(sound: PetSoundId) = ready
        override fun play(sound: PetSoundId, volume: Float): Boolean { plays++; return true }
        override fun stop() = Unit
        override fun close() = Unit
    }
    val store = object : PetSoundBudgetStore {
        private var value = PetSoundBudget()
        override fun load() = value
        override fun save(value: PetSoundBudget): Boolean { this.value = value; return true }
    }
    val safe = PetSoundEnvironment(true, true, true, true, false,
        true, true, true, true, true, true)
    val player = PetSoundPlayer(engine, store, { 100_000L }, { "2026-10-10" }, { safe })
    assertEquals(PetSoundResult.NOT_READY, player.request(
        PetSoundRequest("click-1", PetSoundId.GREETING, PetSoundTrigger.INTERACTION),
        PetSoundSettings(interaction = true)))
    ready = true
    player.onEnvironmentChanged()
    assertEquals(0, plays)
    player.close()
}
```

- [ ] 执行定向测试 RED；取得合法录音且逐条试听后才加入raw；校验实际decode、0.3–1.2s、无削波/长静默、来源/许可/源hash。记录裁剪与轻微淡入淡出，不合成声线冒充真猫。
- [ ] 实现引擎代次与single stream，stop不autoResume；资源未完成/失败不积压；加载监听在release后不能发布READY。请求先检查所有条件和resource，再持久预约预算，写失败不响；引擎拒绝仅记录失败，不做可能超预算的异步补偿。
- [ ] 系统查询ringer、interruptionFilter、audio.mode、isMusicActive、实际控制stream音量、PowerManager/Keyguard，任一异常或UNKNOWN拒绝；监听铃声/勿扰/屏幕/模式变化，播放中有限周期复核，最长不超过采用素材时长，不留下常驻轮询。
- [ ] 验证本播放器SONIFICATION不会被当成外部music；如果目标系统无法可靠区分，保守抑制并在真机清单注明，不能放宽媒体限制。记录结构化固定原因，不写密钥/聊天/录音。
- [ ] 资源/状态/失败/去重/单流/关闭 GREEN，提交 `接入皮崽本地自然猫叫与安全单流播放`。

## Task 3：设置、预算持久化与清空闭环

**Files:** `SettingsDraft.kt`、`AppSettings.kt`、`PetSoundSession.kt`，原 settings 回归目录。

**Interfaces:** draft尾部 `petSound: PetSoundSettings = PetSoundSettings()`；AppSettings暴露同名读取值及 `soundBudgetStore: PetSoundBudgetStore`（读写在已有ModelSettingsLock下）。预算键只放现有 `jev_assistant` preferences，`clearAllLocalData` 仍能统一清除；不新增遗漏清理的pref文件或数据库版本。

- [ ] 写 RED：互动/主动/静音/音量保存重进保留，旧无字段默认安静；预算重建player不清零；wipeBlocked拒绝save；严格 `matchesReconfiguredMap` 必须包括新配置且不接受预算残留。

```kotlin
@Test fun soundSettingsSurviveAppSettingsSave() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val settings = AppSettings(context)
    val expected = PetSoundSettings(interaction = true, volumePercent = 15)
    assertEquals(AppSettingsSaveResult.Saved,
        settings.replace(AppSettingsDraft.Default.copy(petSound = expected)))
    assertEquals(expected, AppSettings(context).petSound)
}
```

- [ ] 执行 settings/persistence 定向 RED，然后同步Default、currentDraft、putDraft、strict reconfigure map 和clear验证；预算commit失败不视为成功；合法范围volume0–100规范化。
- [ ] session只管理应用内一个player及所有者token；设置页试听与服务互斥，离开页面停止试听；旧owner退出不能关闭新owner的播放器，最后owner退出release，不把播放跨服务重建恢复。
- [ ] 清空/重配、声音settings失败不覆盖原密钥/端点、跨午夜/回拨/进程重建预算测试GREEN，提交 `完善皮崽音效设置与预算持久化边界`。

## Task 4：实际触发、试听、一键静音与主动调度

**Files:** `SettingsActivity.kt`、`ChatCaptureComposition.kt`、`PetSoundSession.kt`，sound/settings回归目录。

**Interfaces:** 使用已有合法点击/拖动完成回调，不绕过用户触摸取消；环境从B场景观察器与host可见状态构造，不用聊天正文决定猫叫。

- [ ] 写 RED：开关关时触摸不响、开后合法tap/dragEnd可发请求且连点保护；菜单/多点取消不触发；一键静音立即停止当前声音；试听三个按钮分别映射白名单，隐藏/锁屏/截图马上停止。
- [ ] 定向测试 RED。UI增加独立“声音”卡：互动猫叫、偶尔主动叫、一键静音、音量、三种试听按钮，解释默认安静；采用原圆角与层级，禁用态反馈明确，不保留无实际调用的按钮。
- [ ] UI通过原设置保存与mutationGate；即时静音只在安全锁下更新声音字段，不覆盖正在编辑的端点和密钥草稿。试听被系统条件抑制提示“当前环境不适合播放，已保持安静”，不展示内部原因/工具名。
- [ ] 主动调度复用主scene活动时机/一个独立可取消任务，不每20秒试放；最少30分钟后再检查且每天上限3，LOW禁止；重新进入HOME/服务重启不重置预算。互动声音只跟已确认触摸，语义情绪仍由现有模型负责。
- [ ] 活动/声音shutdown、owner替换、设置立即生效、互斥/单猫、原微信分析与密钥回归GREEN，提交 `加入皮崽猫叫试听静音与受限互动触发`。

## Task 5：门禁、试听证据、APK与设备待验

- [ ] fresh执行 `Invoke-PizaiGradle :app:test :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin --continue --rerun-tasks`；解析XML，`git diff --check`；独立审查代码/资源许可/安全配置并修复。
- [ ] 整理每个声音原文件和采用文件hash、许可证原链接、裁剪参数、时长/峰值/静默检测及实际试听结论。没有试听或合法三种音效，不标本批完成，不用空raw/电子波形占位。
- [ ] APK保存为 `apk/pizai-local-meow/JevAssistant-1.3-natural-motion-meow.apk`，核对包名、签名、权限未扩张；保留已验收扒边APK和B包，不安装手机。
- [ ] 设备待验明确列出扬声器/耳机、系统静音/振动/勿扰、媒体/通信、播放中状态变化、锁屏/截图、冷却与试听听感，以及B批运动/微信回归和至少30分钟稳定/耗电；未运行不能记通过。
- [ ] 清理本批一次性实验产物，保留长期回归测试、合法源素材和回滚包；只提交本批文件/增量，中文提交 `记录皮崽本地猫叫验收与设备听感待验`。

## 计划自审

- 默认值、三种短声线、试听、静音/音量、独立预算、去重单流、加载/关闭/系统变化取消、清空和回滚均有责任文件及测试。
- 不读取通话内容、不录音、无新权限、不改系统音量/勿扰；自然声线不等于语音唤醒或大脑。
- 音频资源尚未下载与试听，不能把候选来源视为已取得资源；手机听感待验不作虚假验收。
- 与B共享场景和唯一host，不建立第二宠物或重写聊天流程；两个计划可各自产出可测试软件。

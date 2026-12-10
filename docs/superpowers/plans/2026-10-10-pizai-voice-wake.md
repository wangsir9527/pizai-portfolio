# 皮崽 R7：亮屏语音呼叫 Implementation Plan

> 执行方式：当前会话，TDD，小步实施；用户已授权不逐批等待确认。禁止 USB、实际录音、公开发布和清用户数据。

**Goal:** 用户显式开启后能在亮屏后台喊「皮崽」，安全交接到已有连续语音聊天。

**Architecture:** 内存一次性许可/票据、独立 microphone FGS、独立轻量 KWS、前台 Activity 消费票据；默认关闭，不静默恢复。

**Tech Stack:** Kotlin、Android 30–35、coroutines、Robolectric、现有 Sherpa 1.13.8。设计见 `docs/superpowers/specs/2026-10-10-pizai-voice-wake-design.md`。

## Task 1：状态与权限票据

- Test: `app/src/test/java/com/jev/probe/pet/voice/wake/WakeSessionTest.kt`
- Create: `app/src/main/java/com/jev/probe/pet/voice/wake/WakeSession.kt`, `WakeDetector.kt`
- 先写默认关闭、许可单次/30 秒过期、错票据、迟到命中、60 秒过期、单次消费、旧服务不得覆盖新会话测试；运行定向 RED，再最小实现，GREEN。
- API：`issueStart(): String?`, `claimStart(owner): Boolean`, `listening(owner): Boolean`, `hit(owner): String?`, `consumeWake(ticket): Boolean`, `discardWake(ticket): Boolean`, `end(owner, message)`, `fail(owner, message)`, `expire(owner): Boolean`；`state: StateFlow<WakeState>`。所有变更 owner 隔离，时钟可注入；中断页面只撤销自己的未消费票据。
- `WakeDetector`：suspend `prepare()`、`awaitWake(onListening: () -> Unit)`，同步 `stop()/close()/captureReleased()`；awaitWake 成功返回前已释放捕获资源，join 后还要校验 release 证据。`WakeException(WakeProblem)` 仅固定类型。

## Task 2：本地 KWS（可并行，单写者）

- Create: `pet/voice/wake/SherpaWakeDetector.kt`, `WakeModelAssets.kt`；tests 同功能目录；无录音原生能力测试在 `androidTest/.../voice/wake/`。
- Download: 官方中文 3.3M KWS，完整归档 SHA256 已确认；只提取 epoch-12 的三份 int8 ONNX 与 tokens 到 `app/src/main/assets/voice/kws/`。单关键词 UTF-8 `p í z ǎi @皮崽`。
- TDD：逐次 decode 即取结果、配置/哈希/词表拒绝坏资产、缺权限不进 JNI、stop/close 幂等。主助手调度 Gradle，避免并行共享构建。
- 复用 PCM / 串行 worker；待命不用独占音频焦点；设置 privacySensitive(false)，全局录音配置启动检查/回调与自身 clientSilenced 检查共同停止争用。全局配置不覆盖系统专属来源，启动检查存在瞬时竞争，不能保证绝对不影响所有 OEM 私有录音。
- 新增共享 `VoiceCaptureGate` 覆盖 KWS 与原有 ASR 双向交接，锁持有到 worker finally 结束。调用取消先 stop 解阻 blocking read；音频/stream release 失败停止后续录音并保留未知 native 指针到进程退出，不重试删除。
- Update: `THIRD_PARTY_VOICE_NOTICES.md`（精确来源、哈希、体积和许可证据）。不更改 ASR/朗读/模型请求。

## Task 3：microphone 前台服务（可并行，单写者）

- Create: `com/jev/probe/WakeWordService.kt`, service tests；Modify manifest（仅新服务/权限）。
- TDD：没有许可/重放/空 Intent 不录音、单实例、录音就绪状态、命中释放后才交接、关闭取消迟到命中、准备超时/30 分钟上限、通知停止/权限/锁屏/通话、消费票据后退出。
- 使用 Task 1 API；startForeground 先于异步 prepare，`START_NOT_STICKY`，独立低重要级通知。按 owner 取消并释放，当前 Activity 消费 ticket 是唯一交接证据。
- 系统允许时直接打开语音页；无实际消费则通知入口，60 秒过期关闭。无 fullscreen、开屏或绕过权限。

## Task 4：唤醒控制页与入口

- Create: `com/jev/probe/WakeWordActivity.kt`, activity tests；Modify MainActivity（仅新入口）。
- TDD：进入不录音、授权后不自动录音、只在可见/解锁/麦克风可用/通知允许时显式开启、停止状态更新。
- 与现有语音页蓝白圆角和宠物视觉一致，真实阶段反馈、清楚隐私/上限说明。

## Task 5：聊天交接与回执

- Modify: `VoiceConversation.kt`, `VoiceChatActivity.kt`；tests `VoiceConversationTest`/`VoiceChatActivityTest` 或 wake 功能子目录。
- TDD：可选 greeting 在 LISTENING 前朗读且不写历史/模型请求；默认 start 无改变；取消回执不开始录音。
- Ticket 只在 top-resumed 且亮屏、解锁、allowed 时消费；普通打开、旧 Intent、旋转、过期、权限缺失不自动聊天。onNewIntent 幂等。手动聊天必须先结束待命并等待释放；独立 begin generation 防止等待期间发生关闭/失去焦点后迟到开始录音。
- 新入口去待命控制页，结束聊天不重新监听。

## Task 6：独立审查与全门禁

- 主助手阅读所有新代码；独立 reviewer 对照设计、diff、测试与安全边界提出 Critical/Important，修复重跑。
- 全门禁：`:app:test :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin :app:assembleDebugAndroidTest`，离线 SDK 测试运行配置；`git diff --check`。统计 XML 实际结果，不把 UP-TO-DATE 当新执行。
- 静态 APK 验证模型数量/哈希、manifest、ABI、签名、16 KB zipalign；私有候选包放 `apk/pizai-voice/`，保留旧基线。

## Task 7：交付与清理

- Update: `docs/pizai-voice-chat.md`, `docs/pizai-voice-validation-20261010.md` 或新 wake 验证文档；明日步骤用小白能操作的语言。
- 清理本轮一次性脚本与已无用途临时文件；若工具策略拒绝清理，明确记录，不用其他 API 绕过。
- 报告已实现、本地证据、未做真机验收、未安装/未推送与回滚路径；不承诺后台继续执行。

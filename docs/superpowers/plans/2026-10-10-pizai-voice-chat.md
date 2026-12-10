# 皮崽连续语音对话实施计划

Goal: 提供可取消、可打断、连续半双工中文语音对话，并保留原有皮崽功能。
Architecture: 本地 ASR、现有回复接口、系统 TTS，由小型串行会话编排连接到前台 Activity。
Tech: Kotlin coroutines / AudioRecord / sherpa-onnx 1.13.8 / TextToSpeech / Android views。
Spec: `docs/superpowers/specs/2026-10-10-pizai-voice-chat-design.md`。
Constraints: 不读用户聊天/密钥，不后台录音，不改现有脏文件，不清数据，不擅自安装。
Review focus: 轮次隔离、JNI 释放顺序、录音停止、音频焦点、模型上下文和用户可见反馈。

## Task 1 — 会话与模型（TDD）

新增 `pet/voice/VoiceConversation.kt`、`VoicePorts.kt`、`OpenAiVoiceDialogue.kt`。
测试集中在 `app/src/test/java/com/jev/probe/pet/voice/`。
先写 `VoiceConversationTest` 验证第一轮识别→回复→播报→第二轮识别、停止取消三阶段、静默不请求、失败不入历史、六轮上限、重复开始及旧 partial；写 `OpenAiVoiceDialogueTest` 验证 system/user/assistant 顺序、回复路由、缺配置、不合法响应、取消。
运行 `:app:testDebugUnitTest --tests com.jev.probe.pet.voice.*`，确认新增类型缺失导致 RED；实现三端口与状态机、上限及错误类别，重跑 GREEN。本机运行参数与门禁证据见 `docs/pizai-voice-validation-20261010.md`；一次性环境脚本完成后删除。

## Task 2 — 本地识别与中文播报（TDD）

新增 `SherpaVoiceRecognizer.kt` / `AndroidVoiceSpeaker.kt`，固定 arm64 AAR 和仅 int8 模型。写 PCM 转换、endpoint/silence、准备失败、取消及 TTS 事件绑定的行为测试，观察 RED，再接入真实 Android 音频/native。
所有 native 调用单线程；录音短 read + 原子停止；finally 释放 stream/AudioRecord，准备与关闭序列化。TTS 明确中文支持、只用非联网 voice、焦点丢失停止，异步回调不得穿透代次。
校验二进制哈希/license/ELF，运行定向 GREEN、编译 Android 适配器。

## Task 3 — 页面与入口（TDD）

新增 `VoiceChatActivity.kt`，权限前不录音，显式开始，状态/识别字幕/对话列表/继续与打断/停止，复用 `PetSpriteView`。新增首页入口、菜单 VOICE_CHAT、Manifest 麦克风与 TTS queries；现有点击分析不变。
先写 Robolectric 页面/菜单入口、权限和 onStop 测试；观察 RED；实现接线及精致但简洁的圆角页面，重跑 GREEN。测试退出停止，返回不自动录音。

## Task 4 — 集成验收与独立审查

运行全量 `:app:test :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin`，`git diff --check`。
独立 reviewer 读取目标、实现、diff 和证据，修复重要问题并补 RED→GREEN 测试，复验。整理来源、使用步骤、验收未完成项；生成带唯一名字的 APK，不覆盖旧回滚包。
候选通过本地门禁后请用户同意 USB 覆盖安装并读专用测试句，观察退出麦克风、打断、连续三轮、音色和既有扒边/微信分析。

## Git 与清理

原有未提交修改单独保留。每批只处理语音文件；中文提交可在验证后按明确路径完成。临时下载、解压和运行脚本在任务自己 workspace；无价值中间物完成后删除，保留发布包、回滚包和回归测试。

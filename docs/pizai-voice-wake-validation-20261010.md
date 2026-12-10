# 皮崽 R7 亮屏呼叫：本地验证完成与手机验收（2026-10-11）

## 本轮范围

在现有连续语音对话上增加“显式开启亮屏待命 → 本机检测皮崽 → 回执 → 前台连续聊天”。默认关闭，最长 30 分钟，结束后不自动恢复。设置、微信分析、扒边、走动、猫叫及旧语音入口不删减；不修改无障碍服务配置，不扩大聊天数据读取范围。

方案见 `docs/superpowers/specs/2026-10-10-pizai-voice-wake-design.md`，使用步骤见 `docs/pizai-voice-chat.md`。使用现有固定 Sherpa AAR；新增单关键词 KWS 推理资产 5,025,623 字节（模型与词表 5,025,604 + keywords 19），仅测试 APK 带官方公开夹具，未加入额外聊天/语音服务密钥。

手机已由用户带走，本轮没有连接或操控 USB，没有实际录音、上传音频、安装或清除手机数据。没有推送、合并、正式发布，也没有将候选称为真机验收完成。

当前状态：开发、本地回归、独立复审与私人候选打包完成。此包也包含上一轮 `chn` 离线中文声音标签和公开 ASR 样本尾静音修正，两者仍需设备复验。当前手机版本未因本轮操作而改变。

## 门禁记录

- TDD：先观察真实行为断言 RED，编译失败或脚本错误不计为 RED；回归代码集中于 `app/src/test/java/com/jev/probe/pet/voice/wake/`。
- `tasks-1-2-5-red-valid.log`：37 项 / 21 失败。
- `tasks-3-4-5-safety-red.log`：75 项 / 42 失败。
- `cleanup-identity-red-valid.log`：57 项 / 23 失败；KWS 资产、共享门已绿，其余新增安全路径 RED。
- `handoff-red-core-green-valid.log`：105 项 / 12 失败；state 12、gate 3、ASR entry 1、KWS 15、assets 5、conversation 13 通过。UI 新边界仍 RED，服务一项测试清理兼容错误已修待重跑。
- `asr-lifecycle-red-ui-green-valid.log`：110 项 / 6 失败；四项真实 ASR 生命周期测试 RED，服务 21、控制页 8 通过。熄屏测试补齐实际硬件状态与异步广播交付，保留零录音断言，并增加独立释放后亮屏状态检查。
- `wake-final-targeted-green.log`：99 项通过。独立复审随后发现解码末帧可能接受已观察的录音争用，不以这次 GREEN 掩盖问题。
- `final-decode-contention-red.log`：16 项 / 1 失败，真实复现；最小修改为命中返回前再查取消、代次与 ACTIVE，仍完整释放资源。
- `wake-final-fixed-green.log`：修后整个语音模块 18 个套件、136 项，0 失败/错误/跳过，`BUILD SUCCESSFUL in 2m 24s`，包含旧语音 UI/config。
- `wake-full-gate.log`：修后未过滤六变体全门禁 `BUILD SUCCESSFUL in 10m 28s`，242 tasks（76 executed / 166 up-to-date）。Debug/Release 各 152 个套件、1,141 项；Probe A/B/C/D 各 161 个套件、1,183 项，共 **948 个套件、7,014 次测试执行，0 失败/错误/跳过**。每个变体的语音模块均为 18 个套件、136 项。`lintDebug` 0 errors / 24 既有 warnings；不是六变体 Lint 通过的声明。AndroidTest 编译与打包通过，未在设备执行。
- `git diff --check` 通过。没有替换/覆盖原有脏工作区修改，没有提交、合并或推送。
- 独立审查提出双向释放屏障、可见录音争用及迟到开麦三个 Important 设计问题；实现及软件回归均闭环。最终 reviewer 亲读 log/XML、重算 APK/副本/回滚 SHA256 后 Approved，无剩余确定的 Critical/Important；不代替硬件验收。

原始证据保存在本轮 `.superpowers/sdd/2026-10-10-pizai-voice-wake/`；只统计 XML 实际测试结果，构建 up-to-date 不算新执行。

已完成应用包静态检查：只含 arm64-v8a；恰好四份 ASR 与五份 KWS 推理资产，包内 SHA256 与生产源逐份相同；没有公开测试 WAV。五份 native ELF 的全部 LOAD 对齐均为 `0x4000`，APK `zipalign -c -P 16 4` 通过。私有服务仅 `microphone` 类型，控制/聊天 Activity 与服务均 `exported=false`，无新增 fullscreen/secure-window 设置；现有无障碍配置未修改。签名证书与回滚包一致（SHA256 `7b02aa0b29ec35f77de52c48bb0d3e75722a8c32bc9dde2a57fbd6666c501a46`）。

## 构建产物

- 私人候选 `apk/pizai-voice/JevAssistant-1.3-voice-wake-20261011.apk`：119,888,563 bytes，SHA256 `ec9e131db80c92506087c77e299aef2db21ad21ac0a010f83e50ab446deb7c4f`。
- 非录音测试组件 `apk/pizai-voice/JevAssistant-1.3-voice-wake-20261011-androidTest.apk`：2,563,483 bytes，SHA256 `3a0c422185502298c568e43b625e7e7a8e71e55419d80f77b0fa11f79e6d9b75`。公开 ASR/KWS WAV 哈希已核对，仅在此组件，不在应用包。
- 两份产物与构建输出逐字节相同，签名与 16 KB zipalign 均通过；**未安装、未做设备验收**。系统版本仍为 1.3 / versionCode 4，候选以文件日期及 SHA256 区分，不覆盖此前候选/回滚包。

本机复现：JDK `D:/Codex/android-toolchain/jdk-extracted/jdk-17.0.20.1+1`，SDK `D:/Codex/android-toolchain/sdk`，Gradle home `D:/Codex/android-toolchain/gradle-home`。任务为 `:app:test :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin :app:assembleDebugAndroidTest --continue --console=plain --no-daemon --offline --no-build-cache -Pkotlin.compiler.execution.strategy=in-process`。短临时目录 `.superpowers/sdd/2026-10-10-pizai-voice-wake/tmp` 用于 `TEMP`/`TMP` 与 `-Djava.io.tmpdir`，`-Djdk.net.unixdomain.tmpdir` 为 worktree 绝对根，`-Duser.home=C:/Users/Administrator`；`JEV_KEYSTORE_PROPS` 指向确认不存在的该临时目录 `no-signing.properties`，不读正式签名配置。临时 init 对所有 Test 设置 `robolectric.offline=true`、`robolectric.dependency.dir=D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1/.superpowers/sdd/2026-10-09-pizai-local-meow/task-2-fix1-java-tmp/robolectric-sdk`。运行环境参数不进入 APK。

## 清理与保留

本轮一次性 runner/init 和无效编译日志删除；长期回归测试、有效 RED/GREEN/全门禁证据、候选及旧回滚包保留。不删除未提交的实现与工作树，因为下一次仍需手机验收。

本轮测试临时目录 `D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1/.superpowers/sdd/2026-10-10-pizai-voice-wake/tmp` 的原生 PowerShell 清理被工具策略拒绝，命令未执行。拒绝后只读统计为 249,151,501 bytes 普通文件、21 个测试符号链接；未改用其它接口绕过，也不声称已经清理。旧语音轮次被拒绝的临时目标保持原状，详见上一轮验证报告。

## 明天一起验收

1. 覆盖安装候选，不卸载、不清数据；准备好已有回复接口，手机已安装离线中文朗读声音。先从普通“开始聊天”测一句、多轮和打断。
2. 首页“呼叫皮崽” → 允许麦克风和通知 → 再亲自点“开启亮屏待命”。只有显示“亮屏待命中”并有常驻通知才算实际开始。
3. 返回桌面，喊“皮崽”。等“我在，耳朵竖好啦，你说”后说“我今天有点累”，再聊两句。若页面未自动打开，点通知继续；这不是已经证实所有手机都能自动拉起。
4. 点结束、返回或失去当前活动窗格后确认麦克风指示消失，不自动恢复待命。普通打开、旋转、旧通知、授权回调不应自动开麦。
5. 开启待命后分别测试锁屏、熄屏、通话、麦克风静音、关闭通知、通知停止和 30 分钟上限，确认停止后亮屏也不偷偷恢复。
6. 使用无隐私的录音应用测试争用及快速“待命 → 聊天 → 待命”切换，不能出现重叠录音或关闭后迟到开始。资源释放异常应停止后续捕获，不继续伪装成“正在听”。
7. 试近距离、约一米、轻噪声、普通闲聊/相似发音、不喊名字的安静环境；记录漏唤醒、误唤醒、耗电和延迟，不把单元测试或公开夹具当真实准确率。
8. 用专用微信测试聊天回归分析、扒边、走动、猫叫、面板持续显示及截屏；不采集私密聊天。

## 已知边界与回滚

- 不支持熄屏/锁屏后台聊天、语音打断，或“一口气喊名字并说完需求”的跟随语音保留；先等回执再说需求。
- Android 后台启动受限制，没有使用 fullscreen、开屏或规避系统权限；通知是明确备用入口。
- 全局录音配置有系统专属/OEM 私有来源盲区，启动检查与回调非原子，不能承诺零瞬时争用。音质、识别率、功耗需要手机证据。
- ASR/TTS、KWS 原生夹具与“皮崽”实际喊话不相同；当前新增 instrumentation 仅安排编译，未在设备运行。
- 正式发布仍受现有全功能 AAR 的传递许可边界约束，详见 `THIRD_PARTY_VOICE_NOTICES.md`；本轮仅私人候选。
- 保留上一轮语音候选 `apk/pizai-voice/JevAssistant-1.3-voice-chat-20261010-oplus.apk` 和扒边基线 `JevAssistant-before-voice-20261010.apk`；不要通过卸载/清数据来回退。

# 皮崽语音对话验证记录（2026-10-10）

## 范围与状态

前台页面内连续半双工聊天：本地中文识别 → 已配置回复模型 → 系统离线中文声音 → 下一轮。未经用户点开始不录音；离开、锁屏、失去前台或结束时停止。保留原有聊天分析、扒边、走动及猫叫代码。

当前状态：兼容修正后的本地全量门禁、独立复审和 APK 签名/对齐检查已通过，修正候选已打包。初始候选和非录音测试组件曾获授权覆盖安装，真机暴露中文声音标签与公开样本句尾问题。用户下班拔走手机后已停止 USB 操作，修正包安装和真机复验待下一次连接；**尚未通过真实麦克风/听感验收**。手机当前仍是初始候选，不含 `chn` 兼容修正。

## 本地证据

- 基线 `ec6458b`，工作分支 `feature/pizai-v1`；原有未提交改动未覆盖，没有推送或合入主分支。
- 使用 JDK 17、SDK/target 35、Gradle 8.9、arm64 构建。运行 `:app:test :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin :app:assembleDebugAndroidTest --continue`，附加 `--console=plain --no-daemon --offline --no-build-cache -Pkotlin.compiler.execution.strategy=in-process`。本机临时 init 配置只读复用已缓存 Robolectric API 30/35 SDK；短临时目录配置避免 Windows 测试套接字路径过长。一次性运行脚本已删除，环境参数留在下方以便复现。
- `engine-green-3.log`：9 个语音测试套件、46 项通过。此前真实失败覆盖重复 TTS 初始化、未安装声音数据、分屏失去前台和一个端口关闭失败；修正后保留回归测试。独立审查未发现语音范围内未解决的重要问题。
- `full-gate-fixed.log`：`BUILD SUCCESSFUL in 1m 58s`；Debug/Release 各 1,051 项，Probe A/B/C/D 各 1,093 项，共 6,474 次执行，0 失败/错误/跳过。首轮仅旧菜单精确集合未包括新语音入口，补入第七项而保留全部旧动作断言。Lint 为 0 errors / 24 既有 warnings。
- 初始 APK、修正 APK、回滚包和测试组件签名一致，证书 SHA256 `7b02aa0b29ec35f77de52c48bb0d3e75722a8c32bc9dde2a57fbd6666c501a46`。最终修正 APK 和最终测试组件均再次通过 `apksigner verify --print-certs` 与 `zipalign -c -P 16 4`。新增 arm64 ELF 所有 LOAD 对齐为 16 KB，模型和依赖哈希见 `THIRD_PARTY_VOICE_NOTICES.md`。
- `oplus-locale-red.log`：真实 `Voice(Locale("chn"))` 被拒绝的回归测试先 RED。兼容修正只允许已观察的 Oplus `chn` 与标准 `zh`，联网/数据未安装限制仍保持，直接使用原始 Voice。
- `oplus-locale-full-green.log`：`BUILD SUCCESSFUL in 10m 10s`，242 tasks（65 executed / 177 up-to-date）。Debug/Release 各 1,052 项，Probe A/B/C/D 各 1,094 项，合计 **6,480 次执行、894 个套件，0 失败/错误/跳过**；每个 variant 的语音模块为 9 个套件、47 项测试。Lint 为 0 errors / 24 既有 warnings。独立复审确认没有新增的重要代码问题，但不代替设备验收。
- 删除一次性声音元数据探针后，`final-clean-gate.log` 再次执行同一全量任务，`BUILD SUCCESSFUL in 55s`（10 executed / 232 up-to-date）；重建 AndroidTest 包。包内保留两项非录音验收测试，DEX 中已无临时 `VoiceSpeakerDiagnosticTest`。最终 XML 汇总和 APK 哈希已由主 agent 再核对。

本机复现参数：`JAVA_HOME=D:/Codex/android-toolchain/jdk-extracted/jdk-17.0.20.1+1`，`ANDROID_HOME=D:/Codex/android-toolchain/sdk`，`GRADLE_USER_HOME=D:/Codex/android-toolchain/gradle-home`。`JAVA_TOOL_OPTIONS` 为 `-Djdk.net.unixdomain.tmpdir=D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1 -Djava.io.tmpdir=D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1/.superpowers/sdd/2026-10-10-pizai-voice-chat/tmp -Duser.home=C:/Users/Administrator`；`TEMP`/`TMP` 同此任务的 `tmp`，`JEV_KEYSTORE_PROPS` 指向该目录下确认不存在的 `no-signing.properties`，不读正式签名配置。临时 Gradle init 对所有 `Test` 任务设置 `robolectric.offline=true` 与 `robolectric.dependency.dir=D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1/.superpowers/sdd/2026-10-09-pizai-local-meow/task-2-fix1-java-tmp/robolectric-sdk`。这些路径仅是本机测试环境，不进入 APK。

## 真机证据与根因

手机 PKX110，Android SDK 36。`adb install -r` 安装应用和测试组件均返回 `Success`；没有卸载、清数据、读取密钥/微信文字、录制或播放用户音频。

仅指定运行两个无录音测试：

```text
adb shell am instrument -w -r -e class com.jev.probe.pet.voice.SherpaBundledModelTest,com.jev.probe.pet.voice.AndroidVoiceSpeakerCapabilityTest com.jev.probe.test/androidx.test.runner.AndroidJUnitRunner
```

初次两个测试均 RED；ADB 退出码 0 不等于 JUnit 通过，已检查 runner 的失败明细。

1. 本机 native 模型可运行，但公开 WAV 末尾只得到 `是星`，严格 `星期三` 断言失败。测试尾静音原为 0.5 s；[固定版本官方 CLI](https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/v1.13.8/sherpa-onnx/csrc/sherpa-onnx.cc) 使用 0.8 s，且[解码就绪条件](https://raw.githubusercontent.com/k2-fsa/sherpa-onnx/v1.13.8/sherpa-onnx/csrc/online-recognizer-transducer-impl.h)仍需完整输入块。单变量调整尾静音到 12,800 个样本，原有两项严格文字断言保留；未为过测试更换模型或放宽断言。是否确实解决截尾以最终设备复验为准。
2. 元数据探针发现 TTS 初始化 SUCCESS、5 个离线声音，其中三个中文 Voice 使用 `chn`、两个英文使用 `usa`。旧筛选只接受 `zh`，因此 selected=null。探针不发声、不录音、不请求焦点。新增兼容由独立审查确认保留离线边界；实际 prepare 仍需修后复验。

修正后的 native fixture / 系统中文 prepare：**尚未复测**，不是通过状态。真实录音、连续三轮、打断、实际听感、结束后的麦克风指示，以及微信分析/扒边/走动/猫叫仍待用户手动验收，不能由单元测试代替。

## 安装包与回滚

以下是上一轮当时的产物记录；后续 R7 构建已更新 `app/build/outputs/`，不可再把当前输出目录当作此轮旧包。固定候选文件仍保留；R7 信息见 `docs/pizai-voice-wake-validation-20261010.md`。

- 修正后的私人测试候选：`apk/pizai-voice/JevAssistant-1.3-voice-chat-20261010-oplus.apk`，115,677,431 bytes，SHA256 `7776cdc6c1d2e5dca7931648e25f8e3d76e73ead602f1752ae96a7f5d4d455b4`，与最终 `app/build/outputs/apk/debug/app-debug.apk` 相同。**已构建，未安装、未通过修后真机验收**。
- 最终非录音测试组件：`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`，2,048,965 bytes，SHA256 `bdbe511db73c5578445489a3acef0722e05785a36053aaad878da1ed70dbe9f0`；未安装。
- 初始故障候选 `apk/pizai-voice/JevAssistant-1.3-voice-chat-20261010.apk`，115,677,431 bytes，SHA256 `76c055832a53306b0be5810e506df7ae45ca30c3f758f0f161c41d30f28913d3`；不作为已验收包。
- 安装前只读备份 `apk/pizai-voice/JevAssistant-before-voice-20261010.apk`，40,335,438 bytes，SHA256 `90b919a20b1edafc6503a4e082665ea362d449cb540b7a5e72034c0b9ea34405`；与保留的 `apk/pizai-local-meow/JevAssistant-1.3-active-edge-peek.apk` 相同。需要回滚时确认后使用 `adb install -r`，不先卸载或清数据。
- 全功能 AAR 的静态 TTS 传递许可已如实记录，此包仅用于私人本地测试；公开发行前仍需 ASR-only 构建或完成许可义务，不宣称整个组合可直接按 MIT 发布。

## 清理

有回归价值的测试集中在 `pet/voice/` 测试目录。一次性元数据测试、`run-gradle.ps1` 与 `runtime-tests.gradle` 已删除；最终验证证据、来源声明、故障候选与回滚包保留。没有删除原有测试或用户文件。

公共依赖下载/解压的四个已核实临时目标位于 `D:/Codex/jev-chat-jarvis/_reports/voice-engine-inspect-20261010`：`aar/`、`model/`、`sherpa-onnx-1.13.8.aar`、`small-bilingual-zh-en.tar.bz2`（合计 686,270,281 bytes）。原生 PowerShell 删除被工具策略拦截；未使用其他方式绕过，也未声称已清理。该目录的 `inspection-summary.json` 记录绝对路径和仍存在状态，生产资产在 worktree 的 `app/libs/` 与 `app/src/main/assets/`，不能误删生产副本。

本轮测试临时目录 `.superpowers/sdd/2026-10-10-pizai-voice-chat/tmp` 仍有 251,840,319 bytes 普通文件和 39 个安全回归测试用符号链接。先核实链接及目标均在此目录内，随后仅删除链接本身、再次检查边界再删除目录的原生 PowerShell 清理命令也被策略拦截，命令未执行。未跟随链接删除目标、未改用其他方式绕过；当前仍存在，不能声称全部临时文件已清理。

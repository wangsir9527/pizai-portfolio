# 皮崽本地猫叫验收候选

**实际听感与真机全部待验，未安装。** 三段真实录音已进入本地资源，但尚未听到声音；不能称软萌、自然、无截断、C 批完成或整分支终审通过。互动猫叫和主动猫叫默认关闭，音效音量默认 20%。AndroidTest 编译只证明测试代码能编译，不代表真机测试。

## 现场验收顺序

以下项目全部未运行，须手机到场并取得现场授权后执行。原微信分析、B 自然运动与至少 30 分钟稳定/耗电也需一起回归。

- [ ] 三段逐条试听：轻招呼、亲昵、轻抗议是否符合角色；检查尖锐感、突兀、首尾截断、尾部空白与不同音量舒适度。名称只是用途，不能预判情绪。
- [ ] 扬声器、有线/蓝牙耳机及路由切换；确认 OEM 对 sonification 音量流的映射与 0–100% 音效音量，不更改系统音量。
- [ ] 系统静音、振动、勿扰各模式、映射音量流静音/0、音乐/视频、电话和通信模式：触发与试听保持安静。
- [ ] 播放中切换上述系统状态、媒体/通信、拔耳机或蓝牙断开：及时停声，恢复后不补播。
- [ ] 锁屏/熄屏、隐藏、撤销悬浮/无障碍权限、截图 lease、异常退场、关闭与服务重建：声音停止且迟到回调不复活，不出现第二宠物/播放器。
- [ ] 互动 5 秒冷却与连续点击去重；试听同用互动预算，不绕过已保存静音。ACTIVE/HOME 连续等待 30 分钟才主动叫，按 Asia/Shanghai 每日最多 3 次；切换默认时区不重置次数，跨上海午夜仍保留 30 分钟冷却。
- [ ] 主动声音等待/播放期间开始拖动、打开面板、优先动作或输入变为编辑/未知：取消等待并及时停声，恢复后重新等待 30 分钟。触摸与试听保持可用，仍服从全局声音安全条件；固定位置不禁用声音。
- [ ] 草稿音量试听、普通设置保存、立即静音及失败保持安静；退出设置后旧按钮/owner 无效。加载未完成/失败不排队、不在以后补响。
- [ ] B 桌面短走、左右四相、固定位置/拖动、聊天原侧边带、输入焦点/IME、面板/分析抢占、旋转/insets/窄屏、厂商 HOME 与单猫单窗口。
- [ ] 微信聊天识别/分析/回复面板/截图恢复的既有流程；至少 30 分钟前后台稳定、耗电、默认低打扰；实际覆盖安装和回滚兼容。

若听感不符合要求，记录具体音段、路由和音量，再决定替换合法来源。机械波形检查不能降低听感要求。

## 本轮机器门禁与复现

2026-10-10 11:49:14 开始，最终审查两项 Important 修复后重跑全命令 exit 0，10m47s，224 actionable tasks 全部 executed。实际 fresh 任务包含 `:app:test :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin --continue --rerun-tasks --console=plain`，另加 `--offline`；没有复用旧 up-to-date 测试结果。

| JUnit 变体 | 新 XML | tests | failures / errors / skipped |
|---|---:|---:|---|
| testDebugUnitTest | 134 | 1002 | 0 / 0 / 0 |
| testProbeAUnitTest | 143 | 1044 | 0 / 0 / 0 |
| testProbeBUnitTest | 143 | 1044 | 0 / 0 / 0 |
| testProbeCUnitTest | 143 | 1044 | 0 / 0 / 0 |
| testProbeDUnitTest | 143 | 1044 | 0 / 0 / 0 |
| testReleaseUnitTest | 134 | 1002 | 0 / 0 / 0 |
| 合计 | 840 | 6180 | 0 / 0 / 0 |

Lint Debug 为 0 errors / 24 warnings，不是 pristine。分组：ChromeOsAbiSupport1、ClickableViewAccessibility1、IconDuplicates5、KaptUsageInsteadOfKsp1、ObsoleteSdkInt4、RtlHardcoded2、SetTextI18n5、UnusedAttribute1、UseCompatLoadingForDrawables1、UseSwitchCompatOrMaterialCode1、ViewConstructor2。相对 B 新增声音卡的 Switch 建议、工具构造器和百分比文案各 1 条；不将它们隐藏或擅自扩改原生控件协议。构建还有 SDK XML 3/4 版本提示、KAPT 选项未识别/本地化前缀乱码、未使用 eventPackage、测试 deprecated API、OCR so 未 strip 和 Gradle9 弃用提示。

完整原命令、输出、新 XML 和 Lint XML 保留在本 worktree ignored `final-review-fix-runtime/full.log`、`full-summary.log`、`full-xml/`、`lint-results-debug.xml`；此前 Task5 证据仍保留于 `task-5-runtime/`。旧 17 tracked dirty SHA 全部等于 B baseline，两 probe SHA 未变；整工作区 `git diff --check` exit0，仅既有 LF→CRLF 提示。

本次先获得 17 项中的 10 项有效行为 RED（上海日期/午夜、主动等待和播放打断），再完成最小生产修复；定向及相邻 GREEN 为 163/163。生产会话测试使用真实 `PetSoundSession.get()`，只控制时钟与平台 I/O，没有注入人工日期；真实 composition 覆盖输入、host 交互、触摸/试听、owner、lease 和异常终态。完整证据见 ignored `final-review-fix-report.md`。

在当前 worktree 重跑需要本计划已有 D 盘 private runtime-cache 和 `task-2-fix1-java-tmp/robolectric-sdk` 的同版 API30/35 SDK。入口脚本仅进程设置 JAVA_HOME/ANDROID_HOME/GRADLE_USER_HOME/JAVA_TOOL_OPTIONS/TEMP/TMP/JEV_KEYSTORE_PROPS，并 finally 恢复；`-Duser.home=C:/Users/Administrator` 保持原 debug 签名，Java tmp/cache 均走 D 盘，不修改系统 HOME 或依赖版本。历史 C Free=0 失败证据保留，不能将磁盘问题计为行为 RED 或通过。

```powershell
Set-Location -LiteralPath 'D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1'
./.superpowers/sdd/2026-10-09-pizai-local-meow/final-review-fix-runtime/run-gradle.ps1 -Label acceptance-rerun -Full
if ($LASTEXITCODE -ne 0) { throw 'Gradle gate failed' }
./art/pizai-meow-v1/validate.ps1
./.superpowers/sdd/2026-10-09-pizai-local-meow/final-review-fix-runtime/inspect-apk.ps1
python art/pizai-natural-motion-v1/validate.py --apk apk/pizai-local-meow/JevAssistant-1.3-natural-motion-meow.apk --edge apk/pizai-edge-peek/JevAssistant-1.3-edge-peek.apk
git diff --check
Get-FileHash -LiteralPath 'apk/pizai-local-meow/JevAssistant-1.3-natural-motion-meow.apk'
```

Evidence → Finding → Path：本轮实际 XML/Lint/构建与资源/签名检查 → 本地机器门禁通过的听感待验候选 → 现场授权后逐项验收；代码功能、资源在包中存在和测试编译均不能越过实际听感/真机未验边界。

## 当前代码可用功能

声音页提供互动/主动开关、音量、三种试听和立即静音。普通开关/音量随原保存入口保存，试听使用未保存的音量而不写入其他草稿；已保存静音与系统环境门禁仍生效。立即静音先停声，再写配置，写入失败仍保持安静，只有成功声音设置保存才能解除保护。

本地 SoundPool 单流、无等待加载队列；请求先校验真实环境并持久化预算，再播放。互动与试听共享 5 秒冷却，主动独立 30 分钟冷却/Asia/Shanghai 每日 3 次预算；播放失败仍保留已消耗的预约。主动仅在 ACTIVE、HOME、确认非编辑输入、没有交互且安全可见时等待；相同窗口事件不推迟等待，拖动/面板/优先动作或 BLOCKED/UNKNOWN 输入会撤销等待和主动播放，恢复后重新等待。触摸/试听不受主动专用许可限制，固定位置不禁用声音。

复用原唯一 host、场景 observer 和原设置/聊天流程。截图、隐藏、终态、系统变化会停声；退出试听 owner 和迟到回调不能伤新 owner。不录音、不读取通话内容、不新增音频焦点抢占、不修改系统音量或勿扰。实际音频输出和 OEM 路由仍以上方现场验收为准。

## 合法素材与机械边界

采用 [steprock / Millie](https://freesound.org/people/steprock/sounds/845517/) 和 [skymary](https://freesound.org/people/skymary/sounds/412017/) 的公开 HQ 预览，2026-10-10 原页面复核均标明 [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)。保留两个原文件、三个独立裁剪段与原处理脚本。本轮未重新剪辑、变速或调整声线。

| 用途 | 容器时长 | peak / mean dBFS | 静默检测（-40dB / 连续≥20ms） |
|---|---:|---|---|
| greeting | 0.38s | -9.3 / -22.6 | 未检出满足阈值区间 |
| affection | 1.01s | -7.9 / -24.7 | 开头 20.907ms，尾部另 3 段 23.492–32.381ms |
| protest | 0.68s | -8.3 / -16.9 | 未检出满足阈值区间 |

三段均为 Vorbis / 44.1kHz / mono，完整解码 exit 0，clip 与 runtime SHA-256 一致且三个 hash 互异。Vorbis 实际解码样本与容器时长略有不同：16630 / 44541 / 30528，端部表现列入试听项。没有因峰值低于 0dBFS 或静默检测而宣称听感通过。

逐文件 source/clip/runtime SHA、裁剪参数、许可原链接与机械原结果见 [音频校验](../art/pizai-meow-v1/validation_report.txt)，[来源说明](../art/pizai-meow-v1/README.md) 和 [长期校验脚本](../art/pizai-meow-v1/validate.ps1)。

## APK 身份、兼容证据与回滚

候选 [JevAssistant-1.3-natural-motion-meow.apk](../apk/pizai-local-meow/JevAssistant-1.3-natural-motion-meow.apk) 复制自本轮 `app/build/outputs/apk/debug/app-debug.apk`（2026-10-10 11:52:10）。构建源码 HEAD `34c4da6ced29e8ea183a598ef73377bfa87c020b`，含上海日界和主动声音门禁修复，另含既有 17 个 tracked dirty 修复及 2 个 untracked probe tests，**不是 cleancommit 构建**。包大小仍为 40,335,438 bytes，但字节已改变，旧候选 SHA `2C9C75543CFF5D2996BD1C6B2EF58ECD1E4EB90F958BC816DF820FE6396273EB` 已由下列新 SHA 取代。

| 项目 | 本轮实际核对 |
|---|---|
| APK SHA-256 / bytes | `D023E045C26E250F488241B149CCAF0A8E5F62308AEBD9FF0565E34A14AE44F6` / 40,335,438 |
| package / version | `com.jev.probe` / code 4 / name 1.3 |
| minSdk / targetSdk | 30 / 35 |
| signer certificate SHA-256 | `7b02aa0b29ec35f77de52c48bb0d3e75722a8c32bc9dde2a57fbd6666c501a46`；1 signer，v2 验证通过，与 A/B 一致 |
| 权限 | 与 A 差集空；无录音、系统音量修改或勿扰管理新权限 |
| service | 原全部 6 个声明语义一致，无新/第二悬浮 service |
| 无障碍身份 | 原 `com.google.android.accessibility.selecttospeak.SelectToSpeakService` / BIND_ACCESSIBILITY_SERVICE / `xml/config_disguised` |
| 数据库 | version 1，无升级；identityHash `c420e2f67524e99e0176161f9fe82513` |
| 音频 / PNG | APK 三 raw SHA 等于采用 clip/runtime；72/72 PNG bytes/解码 RGBA 字段与 B 逐文件证据相同 |

权限为 INTERNET、SYSTEM_ALERT_WINDOW、FOREGROUND_SERVICE、FOREGROUND_SERVICE_SPECIAL_USE、POST_NOTIFICATIONS、ACCESS_NETWORK_STATE 和原包内 DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION。数据库 schema JSON SHA-256 `92654D7161BBA7D98EF09FF28116071D44DB9BC88706457F04CB238A7AAEA283`；源码与 A 已验基线无差异。

本轮编译后无障碍 config bytes SHA 为 `46BB81AF6581F0D2C1DDD80FAE8E6862307913B1BB1E9833B88E8F2E0BC8994A`，A/B 为 `DC9BBF05FB12B6554F07790D7ECB25EFC8404DE03DBC2637AAB1E6939A8B49D5`。不能声称 bytes 不变：新增 raw 资源类型后，description 引用从 `0x7f0f0000` 迁移到 `0x7f100000`，两资源表均解析为同名 `string/a11y_desc_disguised` 和相同描述文字。其余解码配置属性相同；manifest 的 config 引用也解析为同一 `xml/config_disguised`。本地检查证明配置语义不变，实际覆盖安装仍需现场验证。

保留 A [扒边回滚包](../apk/pizai-edge-peek/JevAssistant-1.3-edge-peek.apk)，SHA `EFC55AE0C058E752FB432C2752C1E22250A6590B4E1FDBE736DBEADCD7F15713`；保留 B [自然运动候选](../apk/pizai-natural-motion/JevAssistant-1.3-natural-motion.apk)，SHA `5D982C1D0561C4B2737BFF688B760A97F11A05394D273E37529C7E37BD362594`。两包本轮 hash 未变。同签名/包名/version/schema 是本地兼容证据，不等于已做覆盖安装。现场授权后用已验 A 包回滚，不清数据；源码回滚只撤销明确任务提交，不整工作区 reset，先核对旧 dirty 修复。

本次本地核验日志位于 `.superpowers/sdd/2026-10-09-pizai-local-meow/final-review-fix-runtime/`：`candidate-copy.log`、`apk-inspection.log`、`config-{A,B,C}.txt`、`manifest-{A,B,C}.txt`、`services-{A,B,C}.txt`、`audio-mechanical.log`、`png-validation.log`、`png-vs-b.log` 和 `final-integrity.log`。此前首次按 config bytes 判定失败的历史日志仍保留于 `task-5-runtime/apk-inspection-initial.log`；本次再次以实际解码/资源表核对语义，没有修改生产配置。

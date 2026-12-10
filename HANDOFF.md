# 皮崽项目交接与继续开发指南

更新日期：2026-12-01。面向从私有 GitHub 仓库下载源码后继续工作的开发者或 AI 助手。本文随仓库保存，不依赖原电脑的聊天记录、Obsidian 或本地工具链。

**这是可以构建、已有手机体验的开发阶段项目，尚未完成产品验收和正式发行。** 先读下面的状态与边界，再按“新电脑开始工作”恢复环境。不要将历史测试通过理解为产品已经全部做好。

## 1. 产品要做成什么

皮崽是一只贱萌、可爱、搞笑、俏皮的白猫电子宠物。主用户是年轻人，包括情侣。优先目标是有趣、随手能玩，再提供轻量的聊天辅助和睡前放松。

已经明确的方向：

- 一个人可以完整使用。双方都安装时也可以各玩各的，不要求情侣绑定、共享房间或共同养宠。
- 先做 2D。当前重点是摸头、戳肚子、偷鱼被抓后装无辜的反应与反转。
- 聊天入口保持简单：贴一句话，让皮崽“帮我回一句”，用户自己修改、复制和发送。
- 陪睡先做简单呼吸光圈。3D 是以后可比较的小样，当前没有实现，也没有确认用 3D 替换 2D。
- 不为扩功能把产品做重。原有悬浮辅助和语音能力保留，但不能让玩宠物本身先要求配模型、开启无障碍或授予麦克风。

视觉上保持白猫、蓝围巾、青色爪形徽章等现有识别元素。表情要丰富，文字小而俏皮，可以无字、英文或中英混搭；不是每张都必须配字。素材入口见 [assets/README.md](assets/README.md)。

## 2. 哪个版本是接续起点

| 项目 | 接续基线 |
|---|---|
| 当前 Android 应用 | `com.jev.probe`，名称“皮崽”，`versionName = 1.4`、`versionCode = 5` |
| 主入口 | `PlayActivity` 小窝；右上角“设置”进入原有权限与功能入口 |
| 仓库结构 | 只有 `:app` Android 模块，根目录就是 Android 工程根目录 |
| 私有整理快照 | `061653d`，随后 `7f128a9` 仅补充临时清理限制；本文在这两个提交之后补入 |
| 原代码来源 | Jev 二次开发工作区，基线 `ec6458b`，导入时含未提交功能；源码已纳入新快照，不能只去原仓库检出这个旧 HEAD |
| 当前远端情况 | 2026-12-01 本机核对时仍没有远端；不代表用户之后没有自行上传。新电脑以实际 `git remote -v` 为准 |

不要把旧独立体验包 `com.pizai.play` 当作继续开发的主应用。它之前导致旧设置入口和配置分开，1.4 已改为接回原包。旧应用的桌面快捷入口也会转到小窝。

接续开发以这个上传仓库为主，原电脑工作区保留作来源与回溯。避免在两份代码中独立修改同一功能却不同步。

## 3. 实现、验证和缺口

| 功能 | 当前实际实现 | 仍需完成或确认 |
|---|---|---|
| 摸头、戳肚、抓包偷鱼 | 触摸分区、拖鱼、固定分镜台词、姿态切换、缩放/旋转、触感反馈 | 当前主要是脚本反应，动作连续性、重复触摸趣味、触摸判定和用户主观观感还要打磨 |
| 小窝与悬浮宠物 | 都有代码，运行在同一包内，共用模型和声音配置 | 小窝的 `story`/`variations` 是页面内存状态；尚未与旧 `PetRuntime` 的长期状态打通成统一养成系统 |
| 猫叫 | 复用原 `PetSoundSession`，三种动作对应三段本地猫叫；开关保存到原普通设置 | 真机曾确认播放提交成功，仍需扬声器/耳机听感、不同系统声音状态验收；不是完整角色配音 |
| 帮我回一句 | 粘贴、生成一条、编辑、换一句、复制；复用原回复配置 | 2026-11-18 原服务测试返回 HTTP 401；之后未验证真实服务已恢复。没有多段上下文理解或自动读取当前聊天 |
| 陪睡 | 三分钟静音光圈、4 秒吸气/5 秒呼气提示、当前窗口亮度调节；离开停止并恢复亮度 | 光圈已在一部手机观察；更多屏幕亮度、长时间使用、横屏/小屏及主观体验待验收。没有背景音、后台整夜运行或疗效验证 |
| 悬浮聊天辅助 | 原有采集、判断、候选、OCR、悬浮动作代码保留 | 1.4 改版后需要重新跑目标手机/目标聊天 App 全流程，旧适配结果不保证新版本平台仍相同 |
| 语音聊天/亮屏唤醒 | 本地 ASR、显式启动的 KWS、系统中文 TTS、停止与互斥逻辑保留 | 真正麦克风识别、误唤醒、耗电、音色和 OEM 后台行为待验收；没有定制皮崽声线或永久后台监听 |
| 存储与迁移 | Room、旧数据迁移、Keystore 模型凭据、两级清除代码及测试存在 | OEM 备份/恢复、进程死亡、旧用户升级等真机缺口以原验收表为准 |
| 微信表情素材 | 当前静态 24+16、动态 24 的独立素材和资料都在仓库里 | 文件齐全不等于投稿/过审。用户有历史上架与使用反馈，但当前各包审核、收费、赞赏状态不能从源码确认 |
| 3D/长期养成/新小游戏 | 3D 后续小样曾讨论；小窝未实现持续养成 | 不是本轮已经批准的完整功能清单，做之前先与用户确认取舍 |
| 发行与工程交付 | 有私人测试包、构建方法和本地检查 | 没有正式发行流程或 GitHub Actions；当前语音全功能 AAR 的发行问题仍未解决 |

证据边界：2026-11-26 在整理目录实际执行 debug 单元测试 **1151 项、0 失败/错误/跳过**，Lint **0 错误、32 警告**，构建成功。见 [验证记录](docs/PREPARATION.md) 和 [测试汇总](docs/inventory/verification.json)。本文编写日核对源码与仓库完整性，没有重跑手机、联网模型和全套构建。

## 4. 新电脑开始工作

### 4.1 获取正确目录

从用户自己的私有仓库 clone 后，打开含 `settings.gradle.kts`、`app/`、`gradlew` 的根目录。推荐 Git clone；下载 ZIP 则需自行建立工作分支与版本记录。不要再套入一个新建 Android 工程。

```powershell
git status --short
git branch --show-current
git log -3 --oneline
git remote -v
```

确认来源后建立自己的开发分支，例如 `git switch -c feature/pet-interaction-polish`。不要修改上游 Jev 的远端来上传本产品。

### 4.2 恢复开发环境

版本依据仓库配置固定，先按以下组合跑通，再单独评估升级，不要首次同步就批量升级依赖。

| 项目 | 仓库当前配置 | 如何恢复 |
|---|---|---|
| JDK | 17 | Android Studio 的 Gradle JDK 选 17，或为当前终端设置 `JAVA_HOME` |
| Android SDK | compile/target 35，min 30 | SDK Manager 安装 Platform 35、构建所需 Build Tools 和 Platform Tools，接受本机 SDK 许可 |
| Gradle | Wrapper 8.9 | 用仓库 `gradlew.bat` / `./gradlew`，不必装全局 Gradle |
| Android Gradle Plugin | 8.7.3 | 根 `build.gradle.kts`；由 Gradle 下载 |
| Kotlin | 1.9.24，View UI | 同上；当前没有使用 Compose |
| 本地语音 | sherpa-onnx 1.13.8 AAR、ASR/KWS 模型 | 已入库；不要漏掉 `app/libs/` 和 `app/src/main/assets/voice/` |
| 测试 | JUnit、Robolectric 4.14.1 | 首次需要下载 Maven 依赖与 Robolectric SDK，不需要原电脑缓存 |
| Python | 检查器仅需标准库；媒体检查需 Pillow | 只构建 Android 不需要媒体制作环境；原整理机使用 Python 3.13 |

Windows 工程路径建议用纯英文短路径。通过 Android Studio 选择本机 SDK，或在被忽略的 `local.properties` 设置自己的 `sdk.dir`，不要照抄原电脑磁盘位置。临时环境变量只影响本终端，不修改系统 PATH。

```powershell
java -version
.\gradlew.bat --version
python tools/repo_audit.py
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --no-daemon --console=plain
```

macOS/Linux 用 `./gradlew` 替代 `gradlew.bat`。源库只打包 `arm64-v8a`，真机优先使用 Android 11+ 的 arm64 设备；不要将普通 x86 模拟器的 native 加载失败当成玩法逻辑问题。

APK 在 `app/build/outputs/apk/debug/app-debug.apk`，JUnit 和 Lint 报告在 `app/build/` 下。首次不要加 `--offline`；历史文档中的离线 Robolectric 路径是旧电脑验证参数，不是项目必需配置。若 Windows 报临时 socket 路径太长，使用本机可写的短临时目录，并只为该次进程设置临时参数。

媒体检查可以在本机虚拟环境安装 Pillow 后运行 `python tools/repo_audit.py --media`。完整重做表情脚本才需要 [媒体依赖记录](tools/requirements-media.txt)、OpenCV 和相应字体；最新动态脚本虽已改相对输入路径，字体仍查找 `C:\Windows\Fonts`，macOS/Linux 重做前需要指定合法可用的替代字体并人工比对效果。不要运行脚本覆盖现有成品来“验证下载”。

### 4.3 模型、权限和声音

源码没有 API Key。设备新装后，到小窝右上角“设置”配置自己的服务，在原设置中测试并保存；单句回复页的“回复设置”也进入这里。默认模型名只是当前源码预设，服务商是否仍支持需用自己的账号实际确认。

- 单句回复只用 `ModelRoute.REPLY`；原悬浮分析另用判断接口。回复密钥留空时会按原逻辑继承判断密钥。
- OpenAI 兼容回复地址在原设置填到 API base，例如包含 `/v1` 的基础地址；provider 统一追加 `/chat/completions`。不要在该字段再填完整聊天路径，造成重复拼接。
- 401 先检查服务的密钥、权限和所选模型，不用改成假回复或清空旧数据来绕过。
- 玩三招、陪睡不需要无障碍、悬浮、麦克风或模型。悬浮辅助和语音功能各自按需授权。
- 新装的互动猫叫默认关闭，原手机显示开启来自保留设置。声音还受静音、勿扰、通话、其他媒体播放、音量和冷却限制；没有猫叫先检查状态提示与原声音设置。

HTTP 校验与运行时策略仍有历史差异，当前使用 HTTPS。URL/模型/密钥及 Prompt、请求参数、响应解析的变更要一起核对，不能只换模型名字。

### 4.4 先确认签名再覆盖旧手机

Git 不含原签名私钥。新电脑生成的默认 debug keystore 通常与原安装包不同，**重新编译成功不等于能直接覆盖旧 App**。不要遇到签名错误就卸载或清数据。

需要覆盖现有测试手机时，由用户在仓库之外安全提供原签名材料；debug 签名常位于原构建用户的 `.android/debug.keystore`，实际位置与有效性需核对。Release 使用 `JEV_KEYSTORE_PROPS` 指向本机配置，详见 [BUILD.md](docs/BUILD.md)。原脚本存在旧 `H:/android/keys/jev-release.properties` 默认路径，它不是必须复制的目录。

用 SDK 的 `apksigner verify --print-certs` 比较 APK 证书。已交付 1.4 私人测试包的证书 SHA-256 为 `7b02aa0b29ec35f77de52c48bb0d3e75722a8c32bc9dde2a57fbd6666c501a46`。证书摘要不能用来恢复私钥。签名一致、版本允许且用户授权安装后，才使用 `adb install -r` 覆盖。

新手机上的 API Key 和业务数据需要重新配置，不能把旧手机的 `no_backup/pet-model-settings-v1` 密文复制过去当作迁移：其解密依赖旧设备的 Android Keystore。仓库也不含联系人、知识库和聊天数据库。跨设备业务数据导出/导入不能视为已完成能力。

## 5. 修改什么，先找哪里

以下路径以本仓库为根，Kotlin 主包目录为 `app/src/main/java/com/jev/probe/`。

| 要处理的内容 | 首先阅读的实现 |
|---|---|
| 小窝导航、按钮、音效开关 | [PlayActivity.kt](app/src/main/java/com/jev/probe/play/PlayActivity.kt) |
| 触摸/拖动命中、Canvas 绘制、节拍切换 | [PetScene.kt](app/src/main/java/com/jev/probe/play/PetScene.kt) |
| 三招的动作分镜、时长、台词、反转 | [PetStory.kt](app/src/main/java/com/jev/probe/play/PetStory.kt) |
| 颜色、按钮、边衬与窗口 Insets | [PlayUi.kt](app/src/main/java/com/jev/probe/play/PlayUi.kt) |
| 呼吸光圈、计时、亮度、退出恢复 | [SleepActivity.kt](app/src/main/java/com/jev/probe/play/SleepActivity.kt) |
| 单句回复页面生命周期、编辑、复制 | [ReplyActivity.kt](app/src/main/java/com/jev/probe/play/ReplyActivity.kt) |
| 回复 Prompt、请求、返回长度/文本校验 | [QuickReply.kt](app/src/main/java/com/jev/probe/play/QuickReply.kt) |
| 原权限与设置入口 | [MainActivity.kt](app/src/main/java/com/jev/probe/MainActivity.kt)、[SettingsActivity.kt](app/src/main/java/com/jev/probe/SettingsActivity.kt) |
| 模型配置/凭据的准备、迁移、保存 | [ModelSettingsRuntime.kt](app/src/main/java/com/jev/probe/settings/ModelSettingsRuntime.kt)、[ModelSettingsStore.kt](app/src/main/java/com/jev/probe/settings/ModelSettingsStore.kt) |
| HTTP 取消、状态分类、限长、重试 | [HttpJson.kt](app/src/main/java/com/jev/probe/jev/HttpJson.kt) |
| 声音所有权、静音与生命周期 | [PetSoundSession.kt](app/src/main/java/com/jev/probe/pet/sound/PetSoundSession.kt)、[PetSoundPolicy.kt](app/src/main/java/com/jev/probe/pet/sound/PetSoundPolicy.kt) |
| 悬浮采集与各能力组合入口 | [ChatCaptureComposition.kt](app/src/main/java/com/jev/probe/capture/ChatCaptureComposition.kt)、`capture/`、`pet/overlay/` |
| 旧宠物事件/状态、持久化接入 | [PetRuntime.kt](app/src/main/java/com/jev/probe/pet/runtime/PetRuntime.kt)、[KnowledgeServices.kt](app/src/main/java/com/jev/probe/pet/memory/KnowledgeServices.kt) |
| 本地数据、迁移与清除 | `pet/memory/`、`security/`、[存储说明](docs/pizai-storage-migration.md) |
| 语音/唤醒入口和模型对话 | `VoiceChatActivity.kt`、`WakeWordActivity.kt`、`WakeWordService.kt`、`pet/voice/`，见 [语音说明](docs/pizai-voice-chat.md) |

小窝和旧悬浮宠物是两套场景代码，共用同包配置与部分基础能力。不要为了统一外观直接删掉旧运行时、迁移或停止逻辑。是否打通持续状态是后续架构决策，需要先定义用户行为和恢复语义。

`QuickReply` 当前仅接受不超过 240 字符的输入，模型输出要非空、不超过 80 字符、不含控制字符和代码块开头；页面超时与后台取消另有处理。真实模型超长、带换行或格式不符可能走失败提示，后续模型兼容测试要覆盖这些边界。

## 6. 素材和仓库之外的东西

| 内容 | 位置/恢复方式 |
|---|---|
| App 的实际图片与音效 | `app/src/main/res/drawable-nodpi/`、`app/src/main/res/raw/`，随 Git 下载 |
| 小窝六姿态生成母图 | `assets/character/play-source-sheet.png` |
| 原动作母版、猫叫源和脚本 | `art/`；有测试按相对路径和 hash 读取，不能随意移动或省略 |
| 最新微信成品 | `assets/stickers/current/static-main-24`、`static-extra-16`、`animated-24` |
| 角色/艺术家资料、样稿、旧版 | `assets/stickers/brand`、`drafts`、`archive`；艺术家生成头像按私有资料保存 |
| 1408 个导入文件的来源与校验 | `docs/inventory/imported-files.csv`；72 张重复查看图映射另有清单 |
| 原 1.4 APK、微信投稿 ZIP | 原交付目录外层 `releases/`，**不在 Git 中，也尚未由本助手上传到 GitHub Release**。需要原包时另行安全传递；源码继续开发不依赖这些文件 |
| 签名私钥、API Key、手机业务数据 | 仓库没有。分别安全交接签名、在设备配置自己的接口，业务数据另行确定迁移方案 |

源码本身约 404 MiB，必要 AAR 约 47.8 MiB，目前普通 Git 收录，没有 LFS 指针。首次下载还需要网络获取 Gradle、Maven、Robolectric 依赖。不要为了缩小 clone 删除语音模型或把原始素材当作可随意清理的缓存。

**导入 hash 清单是 2026-11-26 的快照证据，不是禁止以后改代码。** 运行 `repo_audit.py` 后出现 `imported-file-missing-or-changed`，先核对是不是自己的预期修改，而不是立即回滚功能或关闭检查。后续应明确区分“原始快照核对”和“日常开发门禁”，需要更新校验基线时保留来源 hash、修改原因及 Git 记录；不要无条件重算全表来掩盖缺文件。

## 7. 下一轮建议工作顺序

这是给接手者的建议顺序，不等于这些功能都已获批准或已经完成。先完成当前体验和验证，不先扩建社交后台。

| 优先级 | 建议任务 | 完成判据 |
|---|---|---|
| P0 | 新电脑恢复与签名交接 | 在新路径构建通过；能解释手机包签名关系；保留旧数据、不靠卸载重装解决 |
| P0 | 用有效配置验证单句回复 | 设置测试和页面实际生成都成功；拒绝/过期密钥、断网、超时、超长或异常输出提示清楚；复制/编辑和切后台取消正常 |
| P0 | 复验三招、猫叫、呼吸灯 | 用户实际认可趣味与声音；触摸区、快速重复操作、退后台、锁屏、窗口亮度恢复没有明显问题 |
| P1 | 统一新旧界面体验 | 先给用户可评审的入口与状态方案；权限说明按功能出现；旧配置、语音和悬浮能力可访问 |
| P1 | 打磨三招的动作节奏与变化 | 先在现有 2D 分镜上改；每招有清楚的反馈与反转，连续玩不只是机械重复；用户验收后再扩招 |
| P1 | 语音/唤醒与 OEM 验收 | 固定设备/系统/条件记录识别、停止、误唤醒和耗电；不后台偷开麦，不复活已停录音 |
| P1 | 明确长期状态是否要打通 | 先定义哪些状态值得保存、跨小窝/悬浮如何同步、退出/进程重建如何恢复，再决定实现 |
| P2 | 3D 小样、更多消遣点子 | 用户选择后做独立对比与体验评审；未决定前不替换主线、不先建共享养宠 |
| 发行前 | 依赖许可、签名、隐私、升级、自动化流程 | 处理当前完整语音 AAR 的声明问题，确定正式签名与升级策略，完成发布前真机验收 |

当前 full AAR 的 TTS/eSpeak NG 相关范围已在 [THIRD_PARTY_VOICE_NOTICES.md](THIRD_PARTY_VOICE_NOTICES.md) 记录。先读现有声明，不把整个组合一概标作 MIT，也不要仅因为应用没调用某 API 就宣称依赖问题已经解决。

## 8. 每次接续和交付怎么验证

先看 [AGENTS.md](AGENTS.md)、本文件、当前分支和 `git diff`，再读自己要修改的模块。原历史计划、Probe 报告和 `NOT_RUN_DEVICE_REQUIRED` 是回溯证据，不覆盖新一次真实验证，也不是要求每次从旧计划第一步全部重做。

定向验证小窝可以运行：

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests 'com.jev.probe.play.*' --no-daemon --console=plain
```

涉及声音、模型存储、采集或语音时，同时运行对应模块的回归；交付前按影响范围跑完整 debug 门禁。`app/src/androidTest/` 的设备测试可能操作 App 数据或设备能力，先读测试和选择安全用例，不要在装着真实资料的手机上盲跑 `connectedAndroidTest`。Probe A/B/C/D 是历史采集兼容实验变体，不是日常安装主包。

最少真机记录：

- 手机型号、Android/系统版本、包版本、安装是否保留原设置。
- 新装不配模型、不授额外权限时，三招和陪睡可使用。
- 三招、拖鱼、连续点击、切后台和返回的实际效果；音效开/关、静音/通话/耳机等状态。
- 呼吸光圈能看见明暗和大小变化，三分钟结束允许熄屏，退出恢复进入前窗口亮度。
- 单句回复使用合成测试句，编辑/换一句/复制成功；不发送消息、不记录密钥。
- 需要悬浮/语音时单独测试，不能只因小窝跑通就写“全功能验收完成”。

每轮结束更新本文“实现、验证和缺口”，记录日期、提交、运行命令、真实结果和未完成项。向用户说明本地提交、推送、发布与手机安装分别是否做过。不要把“APK 构建成功”“模型返回了文字”或“图片文件存在”当成全部产品完成。

## 9. 交给另一台电脑的 AI 助手

可复制下面这段作为继续开发的开场，再补上本轮具体任务：

> 这是皮崽 Android 私有开发项目，还未完成产品验收。请先读取仓库根目录 AGENTS.md、HANDOFF.md、README.md，再检查当前 Git 分支、未提交内容和实际代码。保持“个人也能完整使用、好玩优先、2D 先行、单句聊天辅助”的方向。不要默认做双人绑定或共同养宠，不要另建一个丢失原配置的独立 App。按本轮任务理解代码、实现并验证，保留原数据和签名升级边界。密钥不进 Git，不自动发消息，不擅自推送或发布。上一轮的历史测试仅作基线，报告本轮真正做过和没做过的验证。

推荐阅读顺序：本文件 → [构建](docs/BUILD.md) → [使用](docs/pizai-play.md) → 要修改模块的源代码/测试 → 按需读 [存储迁移](docs/pizai-storage-migration.md)、[语音](docs/pizai-voice-chat.md) 和 [素材说明](assets/README.md)。

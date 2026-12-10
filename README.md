<img src="app/src/main/res/drawable-nodpi/play_icon.png" width="96" alt="皮崽" />

# 皮崽 Pizai

一只贱萌、嘴硬心软的白猫。主打随手逗着玩，也能帮年轻情侣接一句话，睡前陪着慢慢呼吸。

这是基于 [Jev 聊天助手](https://github.com/jev-chat/jev-chat-jarvis) 二次开发的 **Android 私有开发仓库**。当前版本 **1.4 / versionCode 5**，包名沿用 `com.jev.probe`。本仓库不是上游官方发布。

**项目仍在开发中。换电脑继续开发请先读 [HANDOFF.md](HANDOFF.md)**，其中包含已实现与未完成清单、新电脑恢复步骤、代码入口、签名/数据交接边界，以及下一轮建议与验收方法。

## 现在能玩什么

| 入口 | 行为 | 配置需求 |
|---|---|---|
| 摸摸头 | 摸头、贴手、眯眼和猫叫 | 本地运行，可开关音效 |
| 戳肚子 | 弹起、抗议、装无辜 | 本地运行 |
| 抓包偷鱼 | 拖小鱼、偷吃被抓、装乖 | 本地运行 |
| 帮我回一句 | 粘贴一句话，生成、编辑、换一句、复制 | 使用自行配置的回复模型 |
| 陪皮崽睡 | 三分钟暖色呼吸光圈、吸气/呼气提示、页面亮度调节 | 本地静音运行 |
| 设置 | 原有悬浮辅助、权限、模型、知识库和语音入口 | 按各功能授权 |

每个人都可以独立使用。当前没有情侣绑定、共享房间或共同养宠功能。画面采用 2D，3D 尚未实现。操作详见[使用说明](docs/pizai-play.md)。

## 结构说明

```text
app/                  Android 工程、测试和运行时资源
art/                  工程依赖的动作母版、音源、处理脚本
assets/character/     新小窝的生成母图与资源索引
assets/stickers/      表情包成品、角色/艺术家资料、样稿与旧版
docs/                 使用、构建、来源、历史设计与验收记录
tools/                仓库检查与原有模型调试工具
```

- 表情包成品目录（静态 24 + 16 张、动态 24 张，约 274 MB）未随本仓库发布，构建和测试都不依赖它。
- 已经编入 App 的图片在 `app/src/main/res/drawable-nodpi/`。没有再把“皮崽图片”的 72 张查看副本重复放进仓库。
- 原始音源与动作帧保留在 `art/`，部分单元测试直接校验这些文件，因此不要随意移动。
- APK 和微信投稿 ZIP 在本地交付目录旁的 `releases/`，不进入源码 Git 历史。下载后的源码不会包含旧版 APK。

## 构建

需要 JDK 17、Android SDK Platform 35，以及能运行 Gradle Wrapper 的网络环境。应用最低 Android 11，目标设备为 arm64。

用 Android Studio 打开本仓库根目录，配置本机 SDK 后运行，或在终端中执行：

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --no-daemon --console=plain
```

macOS / Linux 使用 `./gradlew`。输出默认在 `app/build/outputs/apk/debug/app-debug.apk`。离线语音依赖和模型已经随源码快照收录，不需要从旧电脑复制。详见[构建说明](docs/BUILD.md)。

## 当前状态

- 2026-11-18 的 1.4 私人测试 APK 已覆盖安装到原 Jev，模型和普通设置保留；不需要先卸载。
- 当次 debug 单元测试 1151 项通过，Lint 0 错误、32 警告；呼吸灯在真机观察过光圈、明暗和提示变化。声音播放提交已确认，听感仍由实际使用评价。
- 当次模型连通测试返回 HTTP 401，需要设备上的使用者更新自己的鉴权信息。密钥不会随仓库或 APK 分享。
- 语音聊天、亮屏唤醒的代码保留，不能把历史自动化结果当作真实识别率、耗电和音色验收。
- 本次整理验证与文件清单见[仓库整理记录](docs/PREPARATION.md)。

## 来源、隐私与许可

保留上游的 [LICENSE](LICENSE)、[NOTICE](NOTICE) 和 [CONTRIBUTORS](CONTRIBUTORS.md)。代码来源、素材归属和语音依赖分别见[来源说明](docs/PROVENANCE.md)、[素材说明](assets/README.md)、[语音依赖声明](THIRD_PARTY_VOICE_NOTICES.md)。

上游 MIT 文件不代表皮崽形象、艺术家头像或所有第三方模型都在本次整理中被授予同一许可。当前完整语音 AAR 的发行限制沿用原声明。

模型外发、麦克风与本地数据边界见[隐私说明](PRIVACY.md)。发送消息始终由用户自行操作。

## 历史基线与验收边界

旧 v1.3 APK 只提供旧界面。旧文档中的“不含本分支尚未发布的皮崽”用于识别该历史基线；本快照没有附带旧 APK。当前可从当前源码构建未发布候选，配套保留的 1.4 APK 属于私人测试包，尚未公开发行。

历史 V1 资源记录为 56 张 PNG，其中 11 张是预留资源，不能按文件数量推断都已进入显示流程。当前资源另含后续动作和小窝姿态，以文件清单与实际调用为准。[存储迁移说明](docs/pizai-storage-migration.md)和各验收记录中标为 `NOT_RUN_DEVICE_REQUIRED` 的 OEM、云备份或设备迁移项目，仍不能用本次构建替代。

## 应聘材料

`portfolio/` 下是这次投递附的说明材料，和工程代码分开存放，不影响构建。

[<img src="portfolio/screenshots/1_小窝主页.jpg" width="220">](portfolio/screenshots/1_小窝主页.jpg)

小窝主页真机截图。其余界面见[截图目录](portfolio/screenshots/)，逐张说明见 [portfolio/README.md](portfolio/README.md)。

| 目录 | 内容 |
|---|---|
| [portfolio/01-challenge/](portfolio/01-challenge/) | 原创题目、Prompt 与配套素材 |
| [portfolio/02-rubric/](portfolio/02-rubric/) | 作品评分标准 |
| [portfolio/03-evaluation/](portfolio/03-evaluation/) | 模型效果评测 |
| [portfolio/04-interview/](portfolio/04-interview/) | 创作背景与协作过程 |
| [portfolio/evidence/](portfolio/evidence/) | 协作规则、验证记录 |
| [portfolio/screenshots/](portfolio/screenshots/) | 5 张真机界面截图 |
| [portfolio/FEATURES.md](portfolio/FEATURES.md) | 功能地图与代码入口 |
| [portfolio/index.html](portfolio/index.html) | 一页式概览 |

# 代码产物证据

皮崽 1.4 的交互功能落在 `app/src/main/java/com/jev/probe/play/`，和其他模块分开。本仓库就是完整工程，下面这些文件可以直接打开，也可以按根目录 README 的说明构建。

## 新增功能的文件

| 文件 | 承担什么 | 可被检查的痕迹 |
|---|---|---|
| `PlayActivity.kt` | 小窝入口、按钮、音效开关 | 右上角设置入口接回原 `com.jev.probe` 配置，没有另建独立包 |
| `PetScene.kt` | 触摸分区、拖动命中、Canvas 绘制、节拍切换 | 三招的命中区互不重叠；缩放和旋转按姿态切换 |
| `PetStory.kt` | 动作分镜、时长、台词、反转 | 偷鱼被抓后装无辜是独立分支，不是同一段动画复用 |
| `PlayUi.kt` | 颜色、按钮、边衬、窗口 Insets | 和原设置页的视觉规格保持一致 |
| `SleepActivity.kt` | 呼吸光圈、计时、亮度、退出恢复 | 3 分钟结束允许熄屏，退出恢复进入前亮度 |
| `ReplyActivity.kt` | 单句回复页生命周期、编辑、复制 | 只复制，不发送；不读取当前聊天 |
| `QuickReply.kt` | Prompt、请求、返回长度与文本校验 | 输入上限 240 字符，输出非空、不超过 80 字符 |

## 其他本人实现的模块

以下模块都是本人实现，源码同样在 `app/src/main/java/com/jev/probe/` 下，列在这里是为了说明 App 的完整范围和边界：

- `capture/`（45 个文件）：无障碍采集、OCR 兜底、微信/QQ/飞书/X 适配器、悬浮菜单。
- `pet/overlay/`（22 个文件）：悬浮宠物窗口、动画目录、气泡视图；同时承载聊天辅助的悬浮展示。
- `pet/memory/`：Room 存储、旧数据迁移、两级本地清除。
- `pet/sound/`：声音所有权、静音策略、生命周期。
- `jev/`：模型请求、HTTP 取消与状态分类。
- `settings/`、`security/`：模型配置、Keystore 凭据。
- `VoiceChatActivity.kt`、`WakeWordActivity.kt`、`WakeWordService.kt`：语音与唤醒。

## 怎么复核

在源项目里执行：

```bash
git log --oneline
git diff --name-only
./gradlew :app:testDebugUnitTest --tests 'com.jev.probe.play.*'
```

第一、二条看提交和改动范围；第三条只跑玩法模块的测试，确认皮崽 1.4 新增功能的代码没有拉低原有基线。完整门禁是：

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
python tools/repo_audit.py
```

## 素材校验

动作母版、猫叫源音和处理脚本在 `art/`，有单元测试按相对路径和 hash 读取。`portfolio/01-challenge/assets/` 里的图片和音频是其中挑出的演示副本，只供题目使用。

App 实际打包的图片在 `app/src/main/res/drawable-nodpi/`，没有把 72 张查看副本重复放进仓库。表情包成品在 `assets/stickers/`，和运行时资源分开管理。

## 提交历史能说明什么、不能说明什么

源项目只有三个提交：源码与素材整理快照、清理限制记录、交接指南。它们证明交付范围和文档状态，**不能**证明逐行的 AI 生成过程。逐行过程靠规则文档、验证记录和你自己重跑后保存的对话来补，不要用这三笔提交去声称完整的编辑历史。

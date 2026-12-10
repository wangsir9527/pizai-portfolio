# 皮崽 Pet Runtime 第一阶段 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在不破坏 Jev 现有聊天分析、候选回复和“只填入不发送”能力的前提下，交付可扩展、低打扰、具有贱萌人格的皮崽宠物核心闭环。

**Architecture:** 先用四组真机探针确定微信无障碍兼容方案，再把聊天捕获、OCR、分析协调和输入填写从 `ChatCaptureService` 拆开；以纯 Kotlin 的 `PetEvent → PetRuntime → PetAction` 为核心，通过手工组合根连接双窗口 UI、结构化模型决策和 Room 存储。所有外部动作经过策略校验并返回执行回执，正式包不包含探针服务、调试数据或未实现的语音空壳。

**Tech Stack:** Kotlin 1.9.24、Android Gradle Plugin 8.7.3、Android SDK 35、Java 17、Kotlin Coroutines 1.8.1、JUnit 4.13.2、AndroidX Test、Room 2.6.1、Android Keystore、ML Kit Chinese OCR 16.0.1、经典 Android Views/WindowManager。

**Spec:** `docs/superpowers/specs/2026-09-23-pizai-pet-runtime-design.md`

> **执行状态（2026-10-08）：** `[x]` 表示实现和自动门禁已有证据；`[ ]` 只保留给真机、人工报告或用户/发布授权。产品代码基线为 `b1663f4`；自动门禁为 634 suites / 4268 tests，0 failure/error/skipped，共 307 tasks，Lint 18 issues / 0 errors，并生成 7 个 APK。

## Global Constraints

- 所有产品代码修改必须遵循 TDD：先写失败测试并确认失败原因，再写最小实现，再重构。
- 所有测试集中在 `app/src/test/` 与 `app/src/androidTest/`，不在产品包旁散落临时测试类。
- `pet/core`、`pet/personality` 和核心策略保持纯 Kotlin，不依赖 Android、网络、数据库或 WindowManager。
- 不引入 Hilt、Koin、Compose、动态插件平台或通用“工具箱”；由 `PetCompositionRoot` 显式组装依赖。
- 不自动发送消息，不点击聊天 App 的发送键，不触碰转账、红包或收款页面。
- 不记录聊天原文、截图、API Key 或通知正文到日志；日志只使用结构化 ID、计数、耗时和结果。
- 探针代码、四服务 Manifest 和脱敏报告生成器只存在于 `probe` 构建变体；正式 `debug`/`release` 只声明最终选定的一个服务。
- 旧路径仅在替代路径通过回归和必要真机验证后删除；迁移失败时必须可回退到旧 JSON 数据。
- 每个批次结束必须运行定向测试、相关回归、`lintDebug`、构建和 `git diff --check`；缺少 JDK/SDK 或真机时如实标记为未验证，不得以静态检查冒充通过。
- 不提交临时脚本、私密 dump、截图、真实聊天文本、构建产物或本机路径配置。
- 每个提交只包含一个可回滚主题，提交信息使用中文；不推送远端、不发布 APK，除非用户审核后明确要求。

## Review Focus

- 四组无障碍实验是否只改变“服务类名”和 `isAccessibilityTool`，其余代码与 flags 完全一致。
- `conversationId`、`generationId`、`requestId` 是否在提交 UI 前再次校验，旧结果能否被可靠丢弃。
- 新会话是否在事件入队前更新活动会话门禁；`PetRuntime` 的顺序 reducer 是否避免等待网络，防止旧 Brain 在新会话事件排队时抢先执行。
- 主线程是否只处理 Accessibility 回调快照复制和 View/WindowManager 更新；网络、OCR、数据库不得阻塞它。
- 同一事件序列能否得到相同 `PetState`；时间和随机性是否可注入。
- 权限、预算、冷却、用户反馈和敏感场景是否由程序规则强制，模型不能绕过；勿扰/睡眠时段为后续未实现能力，V1 不得宣称已强制。
- 宠物触摸区域是否紧贴角色，回复面板关闭后是否彻底释放大窗口。
- 56 个 PNG 是否逐项映射、透明、尺寸正确且脚底锚点一致；动画不得一次性常驻解码全部位图。
- Room 导入是否先备份、在事务中校验数量、失败继续读旧数据；密钥是否完成 Keystore 迁移。
- `JevClient`、`VisionClient`、`KeepAliveService` 和旧窗口只按真实调用与证据决定保留或删除。

---

## 计划拆分与依赖

| 顺序 | 计划 | 产出 | 开始条件 |
|---|---|---|---|
| 0 | 本总计划 | 工具链、依赖顺序、整体验收与回滚 | 用户确认设计 |
| 1 | [兼容探针与测试基线](2026-09-24-pizai-01-compatibility-baseline.md) | 可复现四组实验、基础回归测试 | 工具链可用 |
| 2 | [聊天链路拆分](2026-09-24-pizai-02-chat-pipeline.md) | 无竞态的捕获/OCR/分析/填入链路 | JVM 基线通过；兼容结论可并行等待真机 |
| 3 | [纯 Kotlin Pet Runtime](2026-09-24-pizai-03-pet-core.md) | 确定性状态机、策略、回执和人格规则 | JVM 基线通过 |
| 4 | [宠物悬浮窗与素材](2026-09-24-pizai-04-pet-overlay-assets.md) | 56 个资源、动作播放器、双窗口 | Pet core 公共接口冻结 |
| 5 | [聊天与人格集成](2026-09-24-pizai-05-pet-chat-integration.md) | 聊天事件到结构化宠物行为闭环 | 计划 2、3、4 通过 |
| 6 | [存储、安全与清理](2026-09-24-pizai-06-persistence-security-cleanup.md) | Room 迁移、Keystore、死代码清理 | 核心运行链路稳定 |

允许并行的工作只有：计划 2 与计划 3；计划 4 的素材导入/校验可与计划 3 后半段并行，但 `PetAction` 和 `PetState` 公共接口必须先由主 Agent 冻结。计划 5、6 顺序集成，避免多个 Agent 同时修改 `ChatCaptureService.kt`、`SettingsActivity.kt`、`Prefs.kt` 和 Manifest。

## Task 0：建立可验证的本地工具链

**Files:**
- Verify: `gradlew.bat`
- Verify: `gradle/wrapper/gradle-wrapper.properties`
- Verify: `app/build.gradle.kts`
- Create locally only: `local.properties`（已被 `.gitignore` 忽略，不提交）

- [x] **Step 1: 记录基线状态**

Run:

```powershell
git status --short --branch
git rev-parse --short HEAD
git diff --check
```

Expected: 只有已审核的计划文档改动；无产品代码和未知二进制改动。

- [x] **Step 2: 验证 Java 17 与 Android SDK 35**

Run:

```powershell
java -version
Test-Path "$env:LOCALAPPDATA\Android\Sdk\platforms\android-35\android.jar"
Test-Path "$env:LOCALAPPDATA\Android\Sdk\build-tools"
```

Expected: Java 主版本为 17；`android-35/android.jar` 与至少一个 Build Tools 目录存在。若失败，先安装官方 JDK 17 与 Android SDK 35，并在未跟踪的 `local.properties` 中写入实际 `sdk.dir`。不要改 Gradle 版本来绕过缺失工具链。

- [x] **Step 3: 验证当前项目可解析依赖**

Run:

```powershell
.\gradlew.bat --version
.\gradlew.bat :app:tasks --all
```

Expected: Gradle 8.9 使用 Java 17 启动，能列出 `testDebugUnitTest`、`connectedDebugAndroidTest`、`lintDebug` 与 `assembleDebug`。

- [x] **Step 4: 记录修改前构建结果**

Run:

```powershell
.\gradlew.bat :app:assembleDebug :app:lintDebug
```

Expected: 构建和 Lint 通过；若当前主分支已有失败，保存完整命令、首个根因和环境版本，在实现前单独解决，不把基线故障混入皮崽功能提交。

- [x] **Step 5: 提交工具链所需的最小仓库修复（仅当确实需要）**

```powershell
git add app/build.gradle.kts build.gradle.kts gradle/wrapper/gradle-wrapper.properties
git commit -m "构建: 修复 Android 本地测试基线"
```

Expected: 若无需仓库修复则不创建空提交；`local.properties` 永不入库。

## Task 1：按六份子计划交付可回滚批次

- [ ] **Step 1: 执行计划 01，获得可审计的兼容结论**

  状态：`NOT_RUN_DEVICE_REQUIRED`（D01）。probe 实现、构建与 merged Manifest 已完成；A/B/C/D 微信真机报告尚未产生，因此不勾选。

完成标准：四组构建可独立安装/启用，报告只含脱敏计数与固定测试句；有真机时按决策矩阵更新正式服务配置，无真机时保留现有兼容服务并明确门禁未完成。

- [x] **Step 2: 执行计划 02，稳定聊天链路**

完成标准：旧请求不能覆盖新会话；OCR/网络/等待不阻塞主线程；现有四适配器、分析、候选、复制和填入回归通过，仍然没有发送动作。

- [x] **Step 3: 执行计划 03，完成纯 Kotlin 宠物核心**

完成标准：相同事件序列可复现；预算、冷却、用户反馈、敏感语境、确认权限、失败回执与重启恢复规则都有 JVM 测试。勿扰/睡眠时段不在当前 V1 生产范围。

- [x] **Step 4: 执行计划 04，完成素材和双窗口**

完成标准：56 个 PNG 映射与透明/尺寸检查通过；皮崽默认边缘缩进，触摸区域不遮聊天，回复面板关闭即移除；横竖屏、键盘和截图隐藏恢复均有测试或真机证据。

Plan 03 → Plan 04 反馈交接：`BubbleDismissed(TIMEOUT)` 只由已成功展示的气泡控制器发出。同一次展示使用稳定 `EventId`，timeout 至多提交一次；展示失败和 `REPLACED` 不计忽略。Plan 04 必须先用 TDD 覆盖重复 timeout 回调、失败/替换不反馈和真实 timeout 恰好一次，再接入核心；本阶段不扩张 `PetEvent` 公共接口或声称 UI 关联已验收。

- [x] **Step 5: 执行计划 05，完成聊天人格闭环**

完成标准：聊天观察和分析结果转成 `PetEvent`；结构化模型输出经 schema 与策略校验后才能产生动作；无效输出、安全场景和断网只降级为静态动作或沉默，不复用旧话术。

- [x] **Step 6: 执行计划 06，完成存储、安全和删除**

完成标准：旧 JSON 成功导入 Room 或安全回退；密钥完成 Keystore 迁移；所有旧类按调用证据处置；没有无引用资源、临时产物或长期双实现。

## Task 2：每批主 Agent 审核门禁

**Files:**
- Review: 本批工作树的 `git diff --name-status`
- Review: 本批所有生产文件与测试文件
- Update: 对应计划中的 checkbox 与验收证据

- [x] **Step 1: 检查范围与所有权**

Run:

```powershell
git status --short
git diff --name-status
git diff --stat
```

Expected: 修改只覆盖本批任务；没有密钥、dump、APK、`build/`、本机路径或无关用户改动。

- [x] **Step 2: 审阅真实调用链**

主 Agent 从 Android 入口沿调用路径检查到核心和 UI，不接受只存在但未接线的类。对删除项先运行：

```powershell
rg -n "OverlayController|JevClient|VisionClient|KeepAliveService|config_disguised|jev_reply" app docs README.md
```

Expected: 只有有意保留的迁移说明或零结果；Manifest、设置页和资源引用同步更新。

- [x] **Step 3: 重跑本批测试而非采信 subagent 结论**

Run:

```powershell
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:lintDebug :app:assembleDebug
git diff --check
```

Expected: 全部通过。涉及 Android 行为的批次额外运行 `:app:connectedDebugAndroidTest`；无设备时记录未执行原因并禁止宣称真机通过。

- [x] **Step 4: 检查占位与调试残留**

Run:

```powershell
rg -n "TODO|FIXME|NotImplementedError|println\(|printStackTrace\(|Thread\.sleep\(" app/src
git ls-files | rg "(^|/)(build|tmp|temp|dumps?)/|\.apk$|\.log$"
```

Expected: 没有新占位、生产调试输出、阻塞等待或临时产物；确需保留的历史命中必须在评审说明中逐项解释。

- [x] **Step 5: 审核并形成中文批次提交**

```powershell
git diff --cached --check
```

Expected: 先按对应子计划给出的精确文件清单暂存，再确认暂存区只包含本批已审核文件；使用该子计划给出的中文提交信息提交，确保提交可单独构建和回滚，不混入下一批工作。

## Task 3：第一阶段整体验收

**Files:**
- Update: `README.md`
- Update: `CHANGELOG.md`
- Update: `docs/acceptance.md`
- Create: `docs/pizai-v1-acceptance.md`

- [ ] **Step 1: 执行完整自动化验证**

  状态：自动部分 PASS（634 suites / 4268 tests、307 tasks、Lint 18 issues / 0 errors、7 个 APK）；`connectedDebugAndroidTest` 未在设备执行，因此整项保持未勾选。

Run:

```powershell
.\gradlew.bat clean :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
.\gradlew.bat :app:connectedDebugAndroidTest
git diff --check
```

Expected: 单元测试、Lint、Debug 构建与已连接设备测试通过；`app/build/outputs/apk/debug/app-debug.apk` 存在。没有设备时仅把 instrumentation 标为待真机，不降低标准。

- [ ] **Step 2: 在真机执行隐私安全冒烟**

  状态：`NOT_RUN_DEVICE_REQUIRED`（D01–D12）。无连接设备，没有生成聊天正文、截图或伪造 PASS。

逐项验证：微信兼容方案、QQ/X/飞书回归、皮崽拖动与边缘缩进、回复面板、横竖屏、键盘、锁屏恢复、截图三种结束路径、断网、连续关闭气泡、切换会话竞态、复制与填入不发送、十分钟静默无模型调用。勿扰/睡眠时段待后续产品定义与唯一事件源接入后再验收。

Expected: `docs/pizai-v1-acceptance.md` 只记录设备/系统/应用版本、步骤、计数、时延和 PASS/FAIL，不含真实聊天正文、截图、密钥或私人身份信息。

- [x] **Step 3: 做最终删除审计**

Run:

```powershell
rg -n "OverlayController|JevClient|VisionClient|KeepAliveService|SelectToSpeakService|config_disguised" app/src README.md docs
git status --short
git diff --check
```

Expected: 每个命中都有当前用途；被替代实现为零引用并已删除；工作树无一次性中间文件。

- [x] **Step 4: 更新面向用户的文档**

README 与 CHANGELOG 只描述已实际通过的能力；语音唤醒、全天活动记录、提醒、声音和音乐明确标为后续阶段，不写成现成功能。

- [x] **Step 5: 最终提交并等待用户审核**

```powershell
git add README.md CHANGELOG.md docs/acceptance.md docs/pizai-v1-acceptance.md
git diff --cached --check
git commit -m "文档: 完成皮崽第一阶段验收记录"
git status --short --branch
```

Expected: 工作树干净；本地提交可供用户逐批审核。未经用户明确要求，不执行 `git push`、发布 Release 或覆盖仓库中的签名 APK。

## 未关闭的用户决定与发布授权

- [ ] **D1：确定自定义模型端点的 HTTPS 策略。**
  - 状态：`WAITING_USER_DECISION`。推荐 validator 只允许 HTTPS；当前未修改 HTTP 行为。
- [ ] **D2：确认 V1 的删除承诺保持“逻辑删除 + 防业务复活”。**
  - 状态：`WAITING_USER_DECISION`。当前代码和文档不承诺取证级物理擦除。
- [ ] **D3：授权并确定版本、签名、真机安装、push/merge、Release 与商店填报范围。**
  - 状态：`NOT_AUTHORIZED` / `NOT_PERFORMED`。本分支未签名、未 push、未发布。

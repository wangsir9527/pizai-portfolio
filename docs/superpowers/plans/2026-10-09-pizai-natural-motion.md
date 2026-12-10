# Pizai Natural Motion Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在已验收的单猫扒边版上实现有真实步态的受控漫步、转身起停和自然闲置动作，同时保护微信分析、输入与生命周期。

**Architecture:** 增加纯活动策略和一个可取消的活动协调器；`PetOverlayHost` 保持唯一窗口位置执行出口。沿用 `FrameScheduler`、`PetPositionAnimator` 和 `FrameSequencePlayer`；闲置姿态与模型动作分开，前者不能抢占后者，不扩张模型协议。

**Tech Stack:** Kotlin、Android WindowManager/Handler、JUnit 4、Robolectric；compileSdk/targetSdk 35、minSdk 30、JVM 17，无新增依赖。

**Spec:** [已确认设计](D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1/docs/superpowers/specs/2026-10-09-pizai-motion-and-meow-design.md)，本批覆盖 §4.2、§5 和相关 §7–9；声音使用独立 C 批计划，不以本批占位类冒充完成。

## Global Constraints

- 桌面可以自由走动，聊天界面默认待在边缘，活跃陪伴模式允许有限活动，不穿过输入区。
- 低打扰每段后停留随机 60–120 秒，活跃陪伴停留 20–45 秒，每段持续 2–6 秒。
- 输入法显示、用户拖动、面板打开时停止自主走动；锁屏、系统敏感界面、屏幕关闭、权限撤销时隐藏或停用，并取消动作。
- 普通非聊天 App 默认停靠，不推定未知界面有安全漫步区；键盘、输入焦点或安全区域状态不确定时，保守停靠。
- 行走必须有真实步态帧并与位移协调；尾巴和眼睛变化必须有对应帧，不用全身摇晃冒充。
- 统一 512×512 RGBA、角色比例与脚底锚点；每张新图独立审核，整组再看循环效果。
- 扩展现有组装根，不建立第二个无障碍服务或独立悬浮宠物进程；`PetOverlayHost` 保持唯一位置执行出口。
- 隐藏、锁屏不继续唤醒计时；截图 lease 结束后按最新场景恢复，不能恢复旧路径；只持久化稳定位置。
- 测试集中在 `app/src/test/java/com/jev/probe/pet/` 的功能子目录；设备测试放相应 `androidTest` 子目录。
- 不修改聊天语义协议、模型密钥、无障碍服务身份或微信设置；不卸载、不清数据、不自动推送或安装。
- 当前手机不在；所有手机效果、至少 30 分钟耗电/稳定性结果均待真机验证，不能用本地模拟替代。
- 保留开始时已有 17 个脏文件和 2 个未跟踪检测测试；重叠文件只提交本批增量，不混入旧修复。

## Review Focus

1. 重复窗口事件不能不断重启等待期或首帧；Task 1/3 以可控时钟验证。
2. 键盘/窗口/密度/旋转变化使旧路线立刻失效；Task 2/4 故意投递取消后的回调。
3. 互动或分析动作在移动中到达，位置和姿态都立即让路；Task 2/3 检查实绘帧与位置。
4. HOME 包不是含 `launcher` 的包名，HOME 查询失败也不能误放行；Task 4 测试系统解析结果与未知状态。
5. 自由走动资源加载失败、窗口更新失败或销毁后迟到，不能复活第二只猫、落盘中间位置或留下循环任务；Task 2/3 检查失败与关闭。

---

## 执行与证据约定

工作树 `D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1`，分支 `feature/pizai-v1`，起点 `2c65845`。已有 A 批机器门禁及扒边交互三项用户反馈通过；本批开始重新运行相邻基线，不把旧测试计为新测试。

每项按写测试 → 实际 RED → 最小实现 → 同命令 GREEN → 相邻回归 → 中文提交推进。测试环境失败不是 RED。以下 PowerShell 命令均从工作树运行，不生成一次性脚本：

```powershell
$env:JAVA_HOME = 'D:/Codex/android-toolchain/jdk-extracted/jdk-17.0.20.1+1'
$env:ANDROID_HOME = 'D:/Codex/android-toolchain/sdk'
function Invoke-PizaiGradle {
    $pizaiPreviousOptions = [Environment]::GetEnvironmentVariable('JAVA_TOOL_OPTIONS', 'Process')
    try {
        $env:JAVA_TOOL_OPTIONS = '-Djdk.net.unixdomain.tmpdir=D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1'
        & "$env:JAVA_HOME/bin/java.exe" -classpath 'gradle/wrapper/gradle-wrapper.jar' `
            org.gradle.wrapper.GradleWrapperMain @args --console=plain
        if ($LASTEXITCODE -ne 0) { throw "Gradle exit code $LASTEXITCODE" }
    } finally {
        [Environment]::SetEnvironmentVariable('JAVA_TOOL_OPTIONS', $pizaiPreviousOptions, 'Process')
    }
}
```

该临时目录参数沿用A批已记录的本机构建修复：默认TEMP路径的Java AF_UNIX loopback失败，IPv4开关不解决UnixDomainSockets连接。只对当前构建进程及子JVM设置，退出恢复，不改系统安全配置或产品源码。

实施方法沿用用户此前允许的分工：独立任务可交给 subagent，主 agent 管理接口、审核实际 diff、整合验证。方案已确认；本书面计划是否可由自主审查代替逐批人工确认，以本轮用户对异步确认问题的回复为准。没有该回复时只完成计划，不实现代码。

## 文件责任与接口

| 文件（相对仓库） | 责任 |
|---|---|
| `app/src/main/java/com/jev/probe/pet/overlay/PetActivityPolicy.kt` | 场景/输入状态、漫步开关、等待与路线的确定性策略 |
| `app/src/main/java/com/jev/probe/pet/overlay/PetActivityCoordinator.kt` | 单一待机任务、方向/起停、场景代次、取消与恢复 |
| `app/src/main/java/com/jev/probe/pet/overlay/PetOverlayHost.kt` | 自主移动许可、执行位置、交互/截图/关闭立即撤销许可 |
| `app/src/main/java/com/jev/probe/pet/overlay/PetPositionAnimator.kt` | 在保留 240ms 吸附默认值下支持指定行走时长和线性位移 |
| `app/src/main/java/com/jev/probe/pet/overlay/OverlaySurfaces.kt`、`AndroidPetWindowSurface.kt` | 将受限闲置姿态交给唯一 sprite，不创建新窗口 |
| `app/src/main/java/com/jev/probe/pet/overlay/PetAmbientCatalog.kt`、`PetSpriteView.kt` | 已审核步态/转身/眨眼/摆尾映射；沿用原播放器与脚底矩阵 |
| `app/src/main/java/com/jev/probe/pet/overlay/AndroidPetSceneObserver.kt` | HOME 解析、必要窗口/输入/锁屏元数据，不读取新聊天内容 |
| `app/src/main/java/com/jev/probe/capture/source/AccessibilityEventPolicy.kt` | 只为已确认 HOME 放开桌面显示，保留自身/系统界面隐藏 |
| `app/src/main/java/com/jev/probe/capture/ChatCaptureComposition.kt` | 活动协调器组装、状态推送和释放；不改变采集/模型算法 |
| `app/src/main/java/com/jev/probe/settings/SettingsDraft.kt`、`AppSettings.kt`、`SettingsActivity.kt` | “固定位置”有真实持久化和即时应用，沿用原保存/清除锁 |
| `app/src/main/res/drawable-nodpi/pet_ambient_*.png`、`art/pizai-natural-motion-v1/` | 仅实际接入的独立资源及来源、审核、循环预览 |
| `app/src/test/java/com/jev/probe/pet/overlay/*Activity*Test.kt`、`*Ambient*Test.kt` | 活动、资源、实绘和生命周期回归 |
| `app/src/test/java/com/jev/probe/pet/capture/source/AccessibilityEventPolicyTest.kt` | 桌面放行与敏感界面不退化 |
| `app/src/test/java/com/jev/probe/settings/` | 开关保存、默认值、清除与兼容 |
| `docs/pizai-natural-motion-acceptance.md` | 真实机器证据、素材审核、设备待验项、APK/hash/回滚 |

新增类型的固定协议：

```kotlin
enum class PetScene { HOME, CHAT, OTHER, SENSITIVE, UNKNOWN }
enum class PetInputState { CLEAR, BLOCKED, UNKNOWN }
enum class AmbientPose { STAND, TURN_LEFT, TURN_RIGHT, WALK_LEFT, WALK_RIGHT, BLINK, TAIL }
data class PetActivityContext(
    val scene: PetScene,
    val input: PetInputState,
    val mode: PresenceMode,
    val fixedPosition: Boolean,
    val interactive: Boolean,
    val unlocked: Boolean,
    val permitted: Boolean
)
data class PetWalkRoute(val target: PixelOffset, val durationMs: Long, val pose: AmbientPose)
```

`PetActivityPolicy` 消费上述上下文和现有 bounds/placement/像素单位，不引入 Android 类型；`nextDelayMs(mode, randomValue)` 返回已确认区间，`route(context, placement, area, sizePx, marginPx, randomValue, edgeTravelPx: Int = sizePx / 2, inputReservePx: Int = sizePx * 7 / 4)` 返回 `PetWalkRoute?`。后两个默认值以现有64dp窗口推导32dp/112dp，组装根也可显式传入转换后的像素值。随机值需有限且在 `[0,1)`；无安全路线返回 null，不循环立即重试。

host 新增 `onActivityAvailabilityChanged: (() -> Unit)?`、`canRunAmbient: Boolean`、`startAmbientWalk(route: PetWalkRoute, onFinished: () -> Unit): Boolean`、`stopAmbient()`、`presentAmbient(pose: AmbientPose?)`。控制器只调用这些受限出口，不能获取 WindowManager 或写 raw 坐标。

surface 新增 `presentAmbient(pose: AmbientPose?)`，view 内只有 `PetAnimation.IDLE` 可展示闲置姿态；原思考/互动/表情优先级不变。所有新增接口必须有真实调用及释放，无空类和未使用开关。

## Task 1：纯场景策略与安全路线

**Files:** 新建 `PetActivityPolicy.kt`，测试 `PetActivityPolicyTest.kt`，路径见上表。

**Interfaces:** 消费 `PetActivityContext`、`WindowPlacement`、`AvailableBounds`；产出 `PetWalkRoute?` 和等待时长。

- [ ] 写 RED：桌面允许；LOW 聊天、OTHER/UNKNOWN/SENSITIVE、输入未知/显示、固定、锁屏、不允许全部返回 null；ACTIVE 聊天只能留在原侧边带，脚底不进入下部输入保留区。

```kotlin
@Test fun unknownInputNeverCreatesRoute() {
    val context = PetActivityContext(PetScene.HOME, PetInputState.UNKNOWN,
        PresenceMode.ACTIVE, false, false, true, true)
    assertNull(PetActivityPolicy.route(context,
        WindowPlacement(320, 400, 64, 64, PetAnchor(352, 464)),
        AvailableBounds(0, 24, 400, 800), 64, 8, 0.5f))
}
@Test fun waitingBudgetsMatchBothModes() {
    assertEquals(60_000L, PetActivityPolicy.nextDelayMs(PresenceMode.LOW_DISTURBANCE, 0f))
    assertEquals(20_000L, PetActivityPolicy.nextDelayMs(PresenceMode.ACTIVE, 0f))
    assertTrue(PetActivityPolicy.nextDelayMs(PresenceMode.ACTIVE, 0.999f) < 45_001L)
}
```

- [ ] 运行 `Invoke-PizaiGradle :app:testDebugUnitTest --tests '*PetActivityPolicyTest'`，记录缺类型/行为的实际失败。
- [ ] 实现上下文准入及路线：HOME 在可用下部活动带内短距水平路线；CHAT ACTIVE 在原侧 `sizePx + 32dp` 边带内活动，排除底部 112dp 输入区域；窄屏、区域不足、同起终点安全拒绝。具体 dp 在组装根转换一次，纯函数参数必须使用对应 px，不把 32/112 当 px。
- [ ] 增补随机极值、非零屏幕原点、窄屏、高密度、上下边界、同侧边带测试，GREEN 后提交 `实现皮崽受控活动范围与等待策略`。

## Task 2：唯一 host 出口及步态位移同步

**Files:** `PetOverlayHost.kt`、`PetPositionAnimator.kt`、`OverlaySurfaces.kt`、`AndroidPetWindowSurface.kt`；测试 `PetAmbientHostTest.kt`，扩展 `OverlayFakes.kt`。

**Interfaces:** host 消费 route，暴露许可变化；surface 消费受限 `AmbientPose?`；不改变旧 API 默认行为。`animate` 增加尾部参数 `durationMillis: Long = durationMs`、`linear: Boolean = false`；只漫步使用线性插值。`FakePetWindowSurface` 增加 `var lastAmbientPose: AmbientPose? = null` 和 `presentAmbient` 实现供 Task 3 使用。

- [ ] 写 RED：ACTIVE attach 后开始安全 route，移动期间触摸开始即取消；旧 frame 即使强行投递也不能改变位置。

```kotlin
@Test fun lateWalkFrameCannotMoveAfterTouch() {
    val f = PetMotionTestFixture()
    f.host.attach(PresenceMode.ACTIVE)
    val p = requireNotNull(f.host.currentPlacement)
    assertTrue(f.host.startAmbientWalk(PetWalkRoute(
        PixelOffset(p.x - 80, p.y), 2000, AmbientPose.WALK_LEFT)) {})
    f.clock.advanceBy(500)
    val old = f.clock.lastTask
    f.host.onInteractionStart()
    val stopped = f.host.currentPlacement
    old.deliverEvenIfCancelled()
    assertEquals(stopped, f.host.currentPlacement)
    assertEquals(0, f.saved.size)
}
```

- [ ] 运行 `Invoke-PizaiGradle :app:testDebugUnitTest --tests '*PetAmbientHostTest' --tests '*PetPositionAnimatorTest'` 得到 RED。
- [ ] 实现许可：attached/visible、无截图 lease、非 shutdown、非触摸/拖动/吸附、面板未开、当前无高优先动作才准入。动作 `play(non-IDLE)`、bounds、mode、lease、detach、shutdown 都撤销自主移动及姿态；LOW 先沿旧240ms展开到全身，再完成转身后走步，不在扒边位移上播行走帧；行走结束先停步再重新停靠，不能用 240ms 吸附速度走路。
- [ ] 每次 update 检查当前 bounds；单段结束才可保存稳定位置，取消不保存。异常固定原因日志并终止路线，不能持续定时重复失败。
- [ ] 增补半程线性位置、步态仅位移时开启、正常结束保存一次、面板/分析抢占、嵌套 lease、取消/销毁/更新异常、高优先非循环动作结束后的恢复、LOW 返回扒边 8s 不退化用例，GREEN 后提交 `接入可取消的皮崽自主移动与动作优先级`。

## Task 3：独立素材、自然姿态和单计时协调器

**Files:** `PetAmbientCatalog.kt`、`PetSpriteView.kt`、`PetActivityCoordinator.kt`、PNG/art 目录；测试 `PetAmbientAssetTest.kt`、`PetAmbientRenderingTest.kt`、`PetActivityCoordinatorTest.kt`。

**Interfaces:** coordinator 消费 host、policy、`FrameScheduler`、clock/random 和 `update(context)`；产出受限 host 调用，`close()` 为终态。catalog `animation(pose): AnimationSpec`；沿用现有帧播放器，不扩张模型 PetAnimation enum。

- [ ] 写 RED：重复同上下文不延期；场景变化取消任务，强投旧任务不走动；close 后不复活；随机等待落入模式区间且最多一个活动调度任务。

```kotlin
@Test fun repeatedContextDoesNotStarveFirstWalk() {
    val f = PetMotionTestFixture()
    f.host.attach(PresenceMode.ACTIVE)
    val coordinator = PetActivityCoordinator(f.host, f.clock, { f.clock.nowMs }, { 0f })
    val home = PetActivityContext(PetScene.HOME, PetInputState.CLEAR,
        PresenceMode.ACTIVE, false, false, true, true)
    coordinator.update(home)
    f.clock.advanceBy(10_000)
    coordinator.update(home)
    f.clock.advanceBy(10_000)
    assertNotNull(f.pet.lastAmbientPose)
    coordinator.close()
}
```

- [ ] 运行三个 `*Ambient*Test`/`*PetActivityCoordinatorTest` 得到实际 RED。素材缺失应是真实缺失，不能预先替换为站姿让测试绿。
- [ ] 使用 imagegen 延续当前猫母版生成真实左右步态各 4 帧、方向站姿/起停过渡、睁闭眼、摆尾必要帧；每张独立 PNG、透明、512 RGBA，脚底480/统一比例；逐張审核再循环审核。不用站立猫平移冒充走路、不把左看改名为步态。图片后处理仅在用户明确允许范围内，原始母版与程序化报告保留。
- [ ] catalog 只映射实际采用资源。view 在 IDLE 才启用 ambient，同姿态不重启首帧；paused/detached 取消全部帧任务；脚底固定呼吸幅度不超过1.5%，尾巴和眼睛由帧实现；扒边继续原抓边锚点。
- [ ] coordinator 到期重查上下文与 host 许可，执行转身→行走→停步→停留；闲置动作 BLINK/TAIL/转头有间隔，不持续全身晃动。遇到打断只生成新路径，不恢复旧路径；缺资源停止并记录原因。
- [ ] Robolectric NATIVE 渲染实际 64px 窗口，验证脚底、左右方向、至少两种不同脚步、步态与位置同步、高优先动作不被 ambient 覆盖、隐藏无回调。校验PNG header/alpha/mapping/hash，旧60资源不得改变。通过后提交 `加入皮崽真实步态与自然闲置动作`。

## Task 4：Android 场景、固定位置和关闭完整接入

**Files:** `AndroidPetSceneObserver.kt`、`AccessibilityEventPolicy.kt`、`ChatCaptureComposition.kt`、`SettingsDraft.kt`、`AppSettings.kt`、`SettingsActivity.kt`；相关 settings/source/scene 测试子目录。

**Interfaces:** observer `current(foregroundPackage: String?): PetActivityContext`、`close()`，消费 mode/fixed/enabled providers 和窗口元数据，不存聊天原文。policy 构造器尾部 `homePackages: Set<String> = emptySet()`；HOME 识别走 `PackageManager` 的 ACTION_MAIN/CATEGORY_HOME 查询，不依赖包名子串。draft 增加尾部 `petFixedPosition: Boolean = false`，同步默认、保存、恢复、清空及严格 reconfiguredMap。

- [ ] 写 RED：自定义 HOME 显示、未知 foreground 停靠、系统/self 敏感仍隐藏；锁屏和屏灭禁止；IME或输入状态无法确定禁止；固定开关保存/重进/清除一致且不改变密钥配置。

```kotlin
@Test fun resolvedCustomHomeParksWithoutReadingChat() {
    val policy = AccessibilityEventPolicy(setOf("com.tencent.mm"), "com.jev.probe",
        setOf("example.home"))
    assertEquals(AccessibilityEventDecision.PARK_IDLE,
        policy.decide(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "example.home", "example.home"))
    assertEquals(AccessibilityEventDecision.HIDE_OVERLAY,
        policy.decide(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, "com.android.systemui", "com.android.systemui"))
}
@Test fun fixedPositionSurvivesOrdinarySettingsSave() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    val settings = AppSettings(context)
    assertEquals(AppSettingsSaveResult.Saved,
        settings.replace(AppSettingsDraft.Default.copy(petFixedPosition = true)))
    assertTrue(AppSettings(context).petFixedPosition)
}
```

- [ ] 运行对应 scene/source/settings 测试得到 RED。
- [ ] observer 只读取前台 package、窗口类型/IME、必要输入焦点布尔值、PowerManager/Keyguard 状态；不遍历桌面图标或全树、不新增权限。输入状态未知安全停靠；注册并释放屏幕/解锁接收器以即时取消，而不是轮询聊天树。
- [ ] composition 在原窗口决策、模式同步、bounds、屏幕状态、设置变化和生命周期上更新 coordinator；HOME PARK_IDLE 保留 chat flow 的旧上下文清理。关闭先撤销活动，再原 shutdown。固定开关有说明和真实保存入口，设置不与模型保存互相覆盖。
- [ ] 重复事件、own overlay前台、撤权、服务重建、固定位置切换、键盘出现时的旧回调取消、微信CAPTURE策略不变测试 GREEN，提交 `接通桌面陪伴与固定位置安全设置`。

## Task 5：全套门禁、资源预览、交付和回滚

**Files:** `docs/pizai-natural-motion-acceptance.md`、`art/pizai-natural-motion-v1/README.md`、`validation_report.txt`、`preview.html`、`apk/pizai-natural-motion/`。

- [x] 执行 fresh `Invoke-PizaiGradle :app:test :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin --continue --rerun-tasks`，解析 XML 的 tests/failures/errors/skipped，记录 Lint 现存告警，不把编译 androidTest 当设备运行。
- [ ] 运行 `git diff --check`，独立上下文审查 spec/plan/diff/测试证据；问题逐个 RED→GREEN 修复并重跑门禁。
- [x] 浏览器循环预览每个动作及 64px 真实尺寸左右方向、扒边返回和透明背景；逐帧人工审核，程序检查尺寸、RGBA、alpha、安全边距、脚底与 catalog。视觉未过的资源不进 APK。
- [x] 复制 verified debug APK 为 `apk/pizai-natural-motion/JevAssistant-1.3-natural-motion.apk`，比对包名/签名/权限与扒边回滚包，验证APK内资源 hash，记录构建来源和机器门禁。
- [ ] 设备待验：桌面漫步/固定、聊天LOW停靠/ACTIVE边带、输入法/面板/分析打断、旋转/窄屏、锁屏/截屏lease恢复、单猫、至少30分钟稳定/耗电。手机带走不能安装或完成这些；待用户回到现场重新授权。
- [x] 保留 `apk/pizai-edge-peek/JevAssistant-1.3-edge-peek.apk`；新普通 prefs 字段对旧版可忽略，不升级数据库。只清理由本批产生且确认无用的一次性产物，不触碰已有被安全策略阻止清理的目录。
- [ ] 自审覆盖全部B范围、标记步骤实际状态，中文提交 `记录皮崽自然动作本地验收与真机待验项`；最终明确代码/提交/APK/手机安装分别是什么状态。

## 计划自审

- B 批覆盖活动表、真实步态和闲置姿态、唯一位置出口、模式/输入/截图/关闭取消、设置恢复、素材与设备验收。
- C 批声音没有伪装成 B 的已实现功能；声音、ASR、提醒、音乐仍分别有验收范围。
- 32dp边带与112dp输入区在实现时通过density换算；只在已确认安全输入状态放行，不能凭“键盘高度变小”猜输入已结束。
- 不新增游戏引擎、并行悬浮服务或模型动作类型；旧脏文件与已验收资源需保留。
- 没有手机的限制写入交付标准；明确资源失败与延期不能被宣称通过。

## 本轮准备证据（不是功能完成声明）

Controller补证：2026-10-10约02:05已使用可用Playwright复核B5扩展预览，17/17加载、全部七姿态及左右扒边返回逐帧通过。下段实现进程浏览器失败为当时事实，本地视觉待验已关闭；不改变设备、独立任务/整支审查待验。生产源码未变，不重复同套门禁。临时服务关闭；三份一次性截图/浏览器记录的删除被安全策略拒绝，保留并登记，不绕过。

2026-10-10 状态增补：用户已于2026-10-09授权本地实施，不需逐批等待计划确认；下列「尚未收到」仅为此前准备时点。B1–4任务及null focus修复已由controller完成范围审查。B5 fresh 六变体5430/5430、Lint 0错误/21告警、assembleDebug与AndroidTest编译exit0；72资源源码/运行/APK像素一致，已复制本地候选，旧17dirty hash一致。完整证据见 `docs/pizai-natural-motion-acceptance.md` 及本地 `task-5-report.md`。本轮浏览器受工具连接/审批never限制，新增预览仅syntax通过；该checkbox保持未勾。设备验收与controller独立任务/整支终审均待验，C声音未接，候选未安装、未推送、未合并。

- 两批实施计划已提交为 `84e1a3c`，尚未收到“自审后不逐批等待确认、直接实施”的异步问题回复；截至本记录，仅完成计划与现有基线检查，没有新增产品代码、素材或APK，也没有安装手机。
- 定向基线 fresh 运行：`PetOverlayMotionTest` 19、`AndroidPetDockTest` 10、`AccessibilityEventPolicyTest` 4、`AppSettingsTest` 22、`SettingsSaverTest` 14，合计69，failures/errors/skipped均0；`BUILD SUCCESSFUL in 30s`。
- 首次PowerShell未加引号的IPv4参数被拆分，Java未启动Gradle；纠正参数后遇到原本已知的默认TEMP/AF_UNIX失败。堆栈确认UnixDomainSockets路径后，使用A批已记录的进程级unixdomain.tmpdir参数恢复；未修改系统安全配置。
- `git diff --check`通过；开始时17个已有脏文件的SHA-256逐个比对无变化。原始两个未跟踪检测测试保留。这里只证明原基线，不能据此宣布新的运动/声音功能通过。

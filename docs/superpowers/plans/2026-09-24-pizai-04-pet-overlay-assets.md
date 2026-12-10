# 皮崽宠物悬浮窗与素材 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 将 56 个已审核的独立透明 PNG 作为 Android 资源接入，用脚底锚点稳定播放 16 个情绪与 6 组动作，并用宠物窗口和内容窗口替换会遮挡聊天的旧单根悬浮窗。

**Architecture:** `PetAnimationCatalog` 是资源名、锚点和帧时序的唯一映射，`FrameSequencePlayer` 只按时序逐帧切换且不常驻解码全部位图；`OverlayBoundsResolver` 纯 Kotlin 计算安全区域、吸边与部分缩进。WindowManager 只保留两个 surface：紧贴 64dp 角色的宠物窗口，以及按需存在的内容窗口；内容窗口在不可触摸的短气泡和可交互回复面板之间切换，关闭即 `removeView`。`PetOverlayHost` 实现计划 02 的 `OverlayVisibilityLeaseFactory`，截图成功、失败或超时都通过幂等 lease 恢复截图前可见状态。

**Tech Stack:** Android Views、WindowManager `TYPE_APPLICATION_OVERLAY`、Kotlin Coroutines 1.8.1、JUnit 4.13.2、AndroidX Test、56 个 RGBA PNG、计划 03 的 `PetAction`/`ExecutionReceipt`。

**Spec:** `docs/superpowers/specs/2026-09-23-pizai-pet-runtime-design.md`

> **执行状态（2026-10-08）：** `[x]` 表示资源、实现和 JVM/静态门禁已有证据；`[ ]` 保留给 D10 的真机资源解码、WindowManager 触摸/IME/旋转与人工视觉验收。

## Global Constraints

- Task 5/6 开始前，计划 03 的 `PetAnimation`、七种 `PetAction`、`ActionRequestId`、`ApprovedDispatch`、`ExecutionReceipt` 与 `PetActionDispatcher` 接口必须已经冻结并通过 JVM 测试；资源、纯几何和播放器 Task 可先行。
- 素材源固定为工作区外的 `C:\Users\Administrator\Documents\Codex\2026-09-23\referenced-chatgpt-conversation-this-is-an\outputs\xiaoban_v2_assets`；只复制 56 个运行时 PNG，不复制 review 拼图、生成提示、中间脚本或旧 ZIP。
- 角色、动作和特效 PNG 必须是 512×512 RGBA；气泡 PNG 必须是 512×256 RGBA；透明角像素、缺失文件与额外文件均使测试失败。
- 所有角色和动作使用 `anchorX=0.5`、`anchorY=0.9375`、`baselinePx=480`；显示尺寸默认 64dp，允许范围 56–72dp。
- Android 资源统一使用 `pet_` 前缀与 `drawable-nodpi`，不得在状态机或 View 中拼接资源名、按文件名反射资源或保留 `xiaoban` 用户可见命名。
- 动画播放器同一时刻只向 `ImageView` 设置当前一帧资源；不得预解码、缓存或常驻持有 56 张 Bitmap。
- 默认 `LOW_DISTURBANCE` 模式使 64dp sprite 窗口露出 40dp 并吸附最近侧边；`ACTIVE_COMPANION` 完整显示，距系统安全边界至少 8dp。画布透明边距会使实际可见猫身小于窗口露出宽度，须真机验收。
- 宠物 sprite 窗口的可触摸区域固定为角色窗口大小；内容窗口关闭后必须调用 `removeView`，不能留下透明大窗口。
- 两个 surface 均按内容实际尺寸创建，绝不创建全屏透明或不可触摸遮罩；内容窗口关闭立即 `removeView`。Android 12+ 的 `TYPE_APPLICATION_OVERLAY` 是不可信窗口：短气泡 `FLAG_NOT_TOUCHABLE` 还需窗口 `LayoutParams.alpha` 满足系统遮挡阈值，双窗重叠需按组合透明度验证，不能把 View 背景透明当作穿透。纯装饰 effect 若需单独窗口，只能复用内容 surface；优先在 sprite 内绘制，不得增加第三窗。
- `PetOverlayActionDispatcher` 只实现 `dispatch(ApprovedDispatch)`；以 `ActionRequestId` 做 UI 副作用幂等，不能提供裸 `PetAction` 派发入口或存储/空动作旁路。
- 截图隐藏必须复用计划 02 的 `capture/ocr/OverlayVisibilityLease.kt`，不得创建同义 lease 或让 `ScreenCapture` 直接依赖 `PetOverlayHost`。
- 横竖屏、状态栏、刘海、手势区和可见 IME 都通过 `OverlayBoundsResolver` 的同一入口处理，手势回调中不得散落屏幕常量。
- 旧 `OverlayController.kt` 只有在新双窗口完成现有分析、候选、复制、填入、OCR 与菜单回归后删除；最终不保留两套运行路径。

## Review Focus

- PNG 文件名数量正确但内容被 AAPT 或复制过程改成无 alpha、错误尺寸或透明角带底色时，资源测试是否能拦截；Task 1 覆盖。
- 快速连续切换两段动画时，旧动画延迟回调是否还能覆盖新动画或多次触发完成；Task 2 的 generation/cancel 测试覆盖。
- 键盘在拖动后弹出、旋转屏幕或系统手势 inset 改变时，角色是否仍留在可用区域且脚底锚点不跳；Task 3 覆盖。
- 截图发生同步异常、平台失败、取消或 watchdog 超时时，宠物和原本打开的面板是否各自恢复到截图前状态；并发 lease/关闭/重建后旧 lease 不能复活新窗口；Task 4 与计划 02 回归覆盖。
- Android 12+ 下短气泡覆盖测试按钮时，下层 App 是否仍收到点击；双窗重叠时也不能被不可信 overlay 的组合遮挡透明度挡住；Task 4 真机测试覆盖。
- 回复面板关闭、服务销毁或悬浮权限被撤销时，WindowManager 是否没有残留大窗口或重复 remove 崩溃；Task 4、6 覆盖。

---

## 文件结构与资源命名

```text
app/src/main/java/com/jev/probe/pet/overlay/
├── PetAnimationCatalog.kt
├── FrameSequencePlayer.kt
├── PetSpriteView.kt
├── PetBubbleView.kt
├── OverlayBoundsResolver.kt
├── AndroidAvailableBoundsProvider.kt
├── PetOverlayHost.kt
├── AndroidPetWindowSurface.kt
├── ReplyPanelController.kt
├── AndroidContentWindowSurface.kt
└── PetOverlayActionDispatcher.kt

app/src/main/res/drawable-nodpi/
├── pet_base_*.png                    # 4
├── pet_emotion_*.png                 # 16
├── pet_effect_*.png                  # 7
├── pet_bubble_*.png                  # 5
└── pet_action_action-name_frame-number.png # 24，精确名称见下方集合
```

精确资源集合：

```text
pet_base_front, pet_base_left, pet_base_right, pet_base_back
pet_emotion_idle, pet_emotion_happy, pet_emotion_thinking, pet_emotion_notice
pet_emotion_surprised, pet_emotion_confused, pet_emotion_shy, pet_emotion_cheer
pet_emotion_puzzled, pet_emotion_angry, pet_emotion_sad, pet_emotion_warning
pet_emotion_proud, pet_emotion_sleep, pet_emotion_love, pet_emotion_gossip
pet_effect_heart, pet_effect_question, pet_effect_exclamation, pet_effect_sparkle
pet_effect_sweat, pet_effect_zzz, pet_effect_bulb
pet_bubble_normal, pet_bubble_positive, pet_bubble_idea, pet_bubble_warning, pet_bubble_danger
pet_action_think_01..04, pet_action_wave_01..04, pet_action_jump_01..04
pet_action_look_left_01..04, pet_action_look_right_01..04, pet_action_sleep_01..04
```

### Task 1: 导入 56 个独立资源并建立二进制质量门禁

**Files:**
- Create: `app/src/main/res/drawable-nodpi/pet_*.png`（精确 56 个）
- Test: `app/src/test/java/com/jev/probe/pet/overlay/PetAssetFileTest.kt`
- Test: `app/src/androidTest/java/com/jev/probe/pet/overlay/PetPackedAssetTest.kt`

**Interfaces:**
- Consumes: 素材源 `spec/manifest.json` 中的尺寸、RGBA、锚点和时序。
- Produces: 可由 `R.drawable.pet_*` 静态引用的 56 个资源。

- [x] **Step 1: 先写会因资源目录为空而失败的文件级测试**

```kotlin
class PetAssetFileTest {
    private val root = File("src/main/res/drawable-nodpi")
    private val bases = setOf("front", "left", "right", "back").map { "pet_base_$it.png" }
    private val emotions = setOf(
        "idle", "happy", "thinking", "notice", "surprised", "confused", "shy", "cheer",
        "puzzled", "angry", "sad", "warning", "proud", "sleep", "love", "gossip"
    ).map { "pet_emotion_$it.png" }
    private val effects = setOf("heart", "question", "exclamation", "sparkle", "sweat", "zzz", "bulb")
        .map { "pet_effect_$it.png" }
    private val bubbles = setOf("normal", "positive", "idea", "warning", "danger")
        .map { "pet_bubble_$it.png" }
    private val actions = setOf("think", "wave", "jump", "look_left", "look_right", "sleep")
        .flatMap { action -> (1..4).map { frame -> "pet_action_${action}_${frame.toString().padStart(2, '0')}.png" } }
    private val expected = (bases + emotions + effects + bubbles + actions).toSet()

    @Test fun resource_set_is_exactly_the_56_runtime_pngs() {
        val actual = root.listFiles().orEmpty().filter { it.extension == "png" && it.name.startsWith("pet_") }
            .map(File::getName).toSet()
        assertEquals(56, expected.size)
        assertEquals(expected, actual)
    }

    @Test fun every_png_has_expected_size_alpha_and_transparent_corners() {
        expected.forEach { name ->
            val image = ImageIO.read(File(root, name))
            val bubble = name.startsWith("pet_bubble_")
            assertEquals(name, 512, image.width)
            assertEquals(name, if (bubble) 256 else 512, image.height)
            assertTrue("$name must have alpha", image.colorModel.hasAlpha())
            val png = File(root, name).readBytes()
            assertEquals("$name must be PNG RGBA (IHDR color type 6)", 6, png[25].toInt())
            val corners = listOf(0 to 0, image.width - 1 to 0, 0 to image.height - 1, image.width - 1 to image.height - 1)
            assertTrue("$name corners must be transparent", corners.all { (x, y) -> image.getRGB(x, y).ushr(24) == 0 })
        }
    }
}
```

再加 RED：源 manifest 仅作为导入审核输入，列出其中 56 个源路径并断言与上面的目标集合一一对应、无重复；导入后逐个比较源/目标 SHA-256。角色与动作锚点必须为 `(0.5, 0.9375)`，动作时序与 Task 2 表一致；effect 锚点单独为 `(0.5, 0.5)`。运行时唯一资源真相是静态 `R.drawable.pet_*` catalog，不能读取或打包源 manifest。

- [x] **Step 2: 运行测试并确认因 56 个文件缺失而失败**

Run:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.overlay.PetAssetFileTest"
```

Expected: `resource_set_is_exactly_the_56_runtime_pngs` FAIL，差异列出全部预期 `pet_*.png`。

在导入前先运行 `:app:assembleDebug`，把 `app/build/outputs/apk/debug/app-debug.apk` 的 Length 记入本 Task 证据；后续以同一 variant 比较 APK 体积，不拿 56 张源 PNG 的 7,679,204 bytes 直接当 APK 增量。

- [x] **Step 3: 用一次性 PowerShell 循环复制并规范命名**

该命令只复制文件，不生成或提交脚本：

```powershell
$assetRoot = 'C:\Users\Administrator\Documents\Codex\2026-09-23\referenced-chatgpt-conversation-this-is-an\outputs\xiaoban_v2_assets'
$repoRoot = (Resolve-Path -LiteralPath '.').Path
if ((Resolve-Path -LiteralPath (git rev-parse --show-toplevel)).Path -ne $repoRoot) { throw 'Run from the current worktree root' }
$dest = Join-Path $repoRoot 'app/src/main/res/drawable-nodpi'
New-Item -ItemType Directory -Force -Path $dest | Out-Null
foreach ($name in @('front','left','right','back')) { Copy-Item -LiteralPath "$assetRoot\character\base\$name.png" -Destination "$dest\pet_base_$name.png" }
foreach ($name in @('idle','happy','thinking','notice','surprised','confused','shy','cheer','puzzled','angry','sad','warning','proud','sleep','love','gossip')) { Copy-Item -LiteralPath "$assetRoot\character\emotions\$name.png" -Destination "$dest\pet_emotion_$name.png" }
foreach ($name in @('heart','question','exclamation','sparkle','sweat','zzz','bulb')) { Copy-Item -LiteralPath "$assetRoot\effects\$name.png" -Destination "$dest\pet_effect_$name.png" }
foreach ($name in @('normal','positive','idea','warning','danger')) { Copy-Item -LiteralPath "$assetRoot\bubble\$name.png" -Destination "$dest\pet_bubble_$name.png" }
foreach ($action in @('think','wave','jump','look_left','look_right','sleep')) {
    foreach ($frame in 1..4) {
        $sourceName = 'frame_{0:D3}.png' -f $frame
        $targetName = 'pet_action_{0}_{1:D2}.png' -f $action,$frame
        Copy-Item -LiteralPath "$assetRoot\actions\$action\$sourceName" -Destination "$dest\$targetName"
    }
}
```

复制前先检查 `$dest` 的解析绝对路径仍在当前 worktree 内；已存在的目标只允许 SHA-256 与源相同，否则停止，不覆盖。复制后立即检查 `git status --short`，本 Task 只应新增这 56 个 PNG 和测试文件，不应出现 `spec/review` 拼图、ZIP 或脚本。工作树其他任务的既有改动须保留，不纳入本 Task 提交。

- [ ] **Step 4: 运行资源测试并确认通过**

  状态：文件级、AAPT 资源表与 APK 静态检查 PASS；设备端 `PetPackedAssetTest` 属于 D10，`NOT_RUN_DEVICE_REQUIRED`。

Run:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.overlay.PetAssetFileTest"
```

Expected: 两个测试 PASS，实际集合精确等于 56 个文件。

再运行 `:app:assembleDebug`；在 APK 的 AAPT 资源表中核对精确 56 个 `pet_*` drawable 名称：

```powershell
$buildTools = Get-ChildItem "$env:LOCALAPPDATA/Android/Sdk/build-tools" -Directory | Sort-Object { [version]$_.Name } | Select-Object -Last 1
$aapt2 = Join-Path $buildTools.FullName 'aapt2.exe'
$packed = & $aapt2 dump resources 'app/build/outputs/apk/debug/app-debug.apk' |
    Select-String 'drawable/(pet_[a-z0-9_]+)' |
    ForEach-Object { [regex]::Match($_.Line, 'drawable/(pet_[a-z0-9_]+)').Groups[1].Value } | Sort-Object -Unique
$expected = Get-ChildItem 'app/src/main/res/drawable-nodpi/pet_*.png' | ForEach-Object BaseName | Sort-Object -Unique
if ($packed.Count -ne 56 -or (Compare-Object $expected $packed)) { throw 'Packaged pet drawable inventory differs from the exact 56 source names' }
```

`PetPackedAssetTest` 对 56 个静态 `R.drawable.pet_*` 逐项调用 `BitmapFactory.decodeResource`（`inScaled=false`），断言解码后尺寸、alpha 与四角仍正确。记录导入前后 `debug` APK 的字节差值和 56 张源文件合计大小；若 AAPT 改写或体积异常，排查后再提交，不能以源码目录测试替代打包门禁。无设备时 Android 解码测试标记 pending。

- [x] **Step 5: 提交原子素材批次**

```powershell
git add app/src/main/res/drawable-nodpi app/src/test/java/com/jev/probe/pet/overlay/PetAssetFileTest.kt app/src/androidTest/java/com/jev/probe/pet/overlay/PetPackedAssetTest.kt
git diff --cached --check
git commit -m "素材: 导入皮崽独立透明资源"
```

### Task 2: 建立完整 Catalog 与不会串帧的逐帧播放器

**Files:**
- Create: `app/src/main/java/com/jev/probe/pet/overlay/PetAnimationCatalog.kt`
- Create: `app/src/main/java/com/jev/probe/pet/overlay/FrameSequencePlayer.kt`
- Create: `app/src/main/java/com/jev/probe/pet/overlay/PetSpriteView.kt`
- Test: `app/src/test/java/com/jev/probe/pet/overlay/PetAnimationCatalogTest.kt`
- Test: `app/src/test/java/com/jev/probe/pet/overlay/FrameSequencePlayerTest.kt`

**Interfaces:**
- Consumes: `PetAnimation`、`BubbleStyle` 和 56 个 `R.drawable.pet_*`。
- Produces: `PetAnimationCatalog.animation(PetAnimation)`、`FrameSequencePlayer.play/cancel`、单帧 `PetSpriteView`。

- [x] **Step 1: 写出完整映射、时序和取消失败测试**

```kotlin
class PetAnimationCatalogTest {
    @Test fun catalog_references_all_56_resources_once_by_logical_slot() {
        assertEquals(4, PetAnimationCatalog.baseAssets.size)
        assertEquals(16, PetAnimationCatalog.emotionAssets.size)
        assertEquals(7, PetAnimationCatalog.effectAssets.size)
        assertEquals(5, PetAnimationCatalog.bubbleAssets.size)
        assertEquals(6, PetAnimationCatalog.actionAssets.size)
        assertEquals(24, PetAnimationCatalog.actionAssets.values.sumOf { it.frames.size })
        assertEquals(56, PetAnimationCatalog.allDrawableResources.size)
        assertTrue(PetAnimationCatalog.allAnchoredSprites.all { it.anchorX == 0.5f && it.anchorY == 0.9375f })
    }

    @Test fun action_durations_match_reviewed_manifest() {
        assertEquals(listOf(160L, 180L, 700L, 260L), PetAnimationCatalog.actionAssets.getValue(PetAnimation.THINK).frames.map { it.durationMs })
        assertEquals(listOf(120L, 120L, 180L, 240L), PetAnimationCatalog.actionAssets.getValue(PetAnimation.WAVE).frames.map { it.durationMs })
        assertEquals(listOf(160L, 120L, 220L, 180L), PetAnimationCatalog.actionAssets.getValue(PetAnimation.JUMP).frames.map { it.durationMs })
        assertEquals(listOf(120L, 140L, 500L, 180L), PetAnimationCatalog.actionAssets.getValue(PetAnimation.LOOK_LEFT).frames.map { it.durationMs })
        assertEquals(listOf(120L, 140L, 500L, 180L), PetAnimationCatalog.actionAssets.getValue(PetAnimation.LOOK_RIGHT).frames.map { it.durationMs })
        assertEquals(listOf(500L, 550L, 1100L, 1100L), PetAnimationCatalog.actionAssets.getValue(PetAnimation.SLEEP).frames.map { it.durationMs })
    }
}
```

```kotlin
class FrameSequencePlayerTest {
    @Test fun starting_new_animation_cancels_old_callback() {
        val scheduler = FakeFrameScheduler()
        val shown = mutableListOf<Int>()
        val completed = mutableListOf<String>()
        val player = FrameSequencePlayer(scheduler)
        player.play(sequence(1, 2), { shown += it }, { completed += "old" })
        player.play(sequence(7, 8), { shown += it }, { completed += "new" })
        scheduler.advanceBy(500)
        assertEquals(listOf(1, 7, 8), shown)
        assertEquals(listOf("new"), completed)
    }

    @Test fun looping_sequence_wraps_without_completion_until_cancelled() {
        val scheduler = FakeFrameScheduler()
        val shown = mutableListOf<Int>()
        val player = FrameSequencePlayer(scheduler)
        player.play(sequence(3, 4, loop = true), shown::add) { fail("loop must not complete") }
        scheduler.advanceBy(450)
        player.cancel()
        val countAtCancel = shown.size
        scheduler.advanceBy(500)
        assertEquals(countAtCancel, shown.size)
    }

    @Test fun reentrant_cancel_inside_onFrame_leaves_no_old_callback() {
        val scheduler = FakeFrameScheduler()
        val shown = mutableListOf<Int>()
        val player = FrameSequencePlayer(scheduler)
        player.play(sequence(1, 2), { frame -> shown += frame; player.cancel() })
        scheduler.advanceBy(500)
        assertEquals(listOf(1), shown)
        assertEquals(0, scheduler.pendingCount)
    }

    @Test fun duplicate_last_frame_delivery_completes_once() {
        val scheduler = FakeFrameScheduler()
        var completions = 0
        FrameSequencePlayer(scheduler).play(sequence(1, 2), {}, { completions++ })
        scheduler.advanceBy(500)
        scheduler.replayLastDelivered()
        assertEquals(1, completions)
    }
}
```

`FakeFrameScheduler` 提供 `pendingCount` 与 `replayLastDelivered()`，并能故意在 `cancel()` 后投递旧 callback。`detach()` 后推进虚拟时间，旧帧设置次数和待执行 callback 数都为零。

- [x] **Step 2: 运行测试并确认 Catalog/播放器缺失**

Run:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.overlay.PetAnimationCatalogTest" --tests "com.jev.probe.pet.overlay.FrameSequencePlayerTest"
```

Expected: 编译失败，首个错误为缺少 `PetAnimationCatalog` 或 `FrameSequencePlayer`。

- [x] **Step 3: 实现资源清单且逐项抄入审核时序**

```kotlin
enum class BasePose { FRONT, LEFT, RIGHT, BACK }
enum class PetEmotion { IDLE, HAPPY, THINKING, NOTICE, SURPRISED, CONFUSED, SHY, CHEER, PUZZLED, ANGRY, SAD, WARNING, PROUD, SLEEP, LOVE, GOSSIP }
enum class PetEffect { HEART, QUESTION, EXCLAMATION, SPARKLE, SWEAT, ZZZ, BULB }
data class SpriteAsset(@DrawableRes val drawableRes: Int, val anchorX: Float = 0.5f, val anchorY: Float = 0.9375f)
data class AnimationFrame(@DrawableRes val drawableRes: Int, val durationMs: Long)
data class AnimationSpec(
    val frames: List<AnimationFrame>,
    val loop: Boolean,
    val bubbleStyle: BubbleStyle,
    val anchorX: Float = 0.5f,
    val anchorY: Float = 0.9375f
)
```

Catalog 的六组动作必须使用以下精确资源、时序、循环与气泡：

| Key | Frames | Duration ms | Loop | Bubble |
|---|---|---|---|---|
| `THINK` | `pet_action_think_01..04` | 160, 180, 700, 260 | true | IDEA |
| `WAVE` | `pet_action_wave_01..04` | 120, 120, 180, 240 | false | POSITIVE |
| `JUMP` | `pet_action_jump_01..04` | 160, 120, 220, 180 | false | POSITIVE |
| `LOOK_LEFT` | `pet_action_look_left_01..04` | 120, 140, 500, 180 | false | NORMAL |
| `LOOK_RIGHT` | `pet_action_look_right_01..04` | 120, 140, 500, 180 | false | NORMAL |
| `SLEEP` | `pet_action_sleep_01..04` | 500, 550, 1100, 1100 | true | NORMAL |

其余 `PetAnimation` 映射静态情绪资源：`IDLE→idle`、`HAPPY→happy`、`NOTICE→notice`、`SURPRISED→surprised`、`CONFUSED→confused`、`SHY→shy`、`CHEER→cheer`、`PUZZLED→puzzled`、`ANGRY→angry`、`SAD→sad`、`WARNING→warning`、`PROUD→proud`、`LOVE→love`、`GOSSIP→gossip`。静态情绪的显示时长与 bubble style 完整照抄源 manifest；`emotionAssets` 还要包含静态 `thinking` 与 `sleep`，不能因为动作使用同名状态而漏计资源。

- [x] **Step 4: 实现 generation 令牌播放器和主线程 scheduler**

```kotlin
fun interface ScheduledFrame { fun cancel() }
fun interface FrameScheduler { fun schedule(delayMs: Long, block: () -> Unit): ScheduledFrame }

class FrameSequencePlayer(private val scheduler: FrameScheduler) {
    private var generation = 0L
    private var pending: ScheduledFrame? = null
    private var completed = true

    fun play(spec: AnimationSpec, onFrame: (Int) -> Unit, onComplete: () -> Unit = {}) {
        cancel()
        val mine = generation
        completed = false
        fun show(index: Int) {
            if (mine != generation || completed) return
            val frame = spec.frames[index]
            onFrame(frame.drawableRes)
            if (mine != generation || completed) return // onFrame may reenter cancel/play
            pending = scheduler.schedule(frame.durationMs) {
                if (mine != generation || completed) return@schedule
                val next = index + 1
                when {
                    next < spec.frames.size -> show(next)
                    spec.loop -> show(0)
                    else -> {
                        pending = null
                        completed = true
                        generation += 1 // duplicate delivery cannot complete twice
                        onComplete()
                    }
                }
            }
        }
        require(spec.frames.isNotEmpty()) { "AnimationSpec.frames must not be empty" }
        show(0)
    }

    fun cancel() {
        generation += 1
        pending?.cancel()
        pending = null
        completed = true
    }
}
```

`HandlerFrameScheduler` 只能绑定 `Looper.getMainLooper()`；`PetSpriteView` 使用 `AppCompatImageView`、`FIT_CENTER`、`adjustViewBounds=false`，帧切换只调用 `setImageResource(drawableRes)`，不自行保存 Bitmap。`detach()` 先取消 player/Handler callback，再对 ImageView 清除当前 drawable 与监听器，防止旧 View/Context 被 callback 引用；不预解码或手工缓存 56 张 Bitmap。静止状态只显示一张静态资源，不维持空转 loop。

- [x] **Step 5: 运行 Catalog/播放器测试并提交**

Run:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.overlay.PetAnimationCatalogTest" --tests "com.jev.probe.pet.overlay.FrameSequencePlayerTest"
```

Expected: 全部 PASS，旧动画完成回调没有出现。

```powershell
git add app/src/main/java/com/jev/probe/pet/overlay app/src/test/java/com/jev/probe/pet/overlay
git diff --cached --check
git commit -m "功能: 实现皮崽资源目录与逐帧播放器"
```

### Task 3: 用统一 Resolver 固定脚底锚点、吸边、旋转和键盘边界

**Files:**
- Create: `app/src/main/java/com/jev/probe/pet/overlay/OverlayBoundsResolver.kt`
- Create: `app/src/main/java/com/jev/probe/pet/overlay/AndroidAvailableBoundsProvider.kt`
- Test: `app/src/test/java/com/jev/probe/pet/overlay/OverlayBoundsResolverTest.kt`

**Interfaces:**
- Consumes: `PetAnchor`、`PresenceMode`、当前 WindowMetrics/insets。
- Produces: `AvailableBounds`、`WindowPlacement`、`OverlayBoundsResolver.resolve/snapAfterDrag`。

- [x] **Step 1: 写出边缘缩进、IME 和旋转失败测试**

```kotlin
class OverlayBoundsResolverTest {
    private val resolver = OverlayBoundsResolver(fullMarginPx = 8, peekVisibleWidthPx = 40, anchorYRatio = 0.9375f)

    @Test fun low_disturbance_peeks_40px_on_nearest_edge() {
        val bounds = AvailableBounds(0, 24, 1080, 2200)
        val right = resolver.resolve(PetAnchor(1050, 500), 64, PresenceMode.LOW_DISTURBANCE, bounds)
        assertEquals(1040, right.x)
        assertEquals(40, bounds.right - right.x)
        val left = resolver.resolve(PetAnchor(20, 500), 64, PresenceMode.LOW_DISTURBANCE, bounds)
        assertEquals(-24, left.x)
    }

    @Test fun active_mode_is_fully_inside_gesture_and_ime_bounds() {
        val keyboardBounds = AvailableBounds(0, 50, 1080, 1200)
        val result = resolver.resolve(PetAnchor(1070, 1800), 64, PresenceMode.ACTIVE_COMPANION, keyboardBounds)
        assertTrue(result.x >= 8)
        assertTrue(result.x + result.width <= 1072)
        assertTrue(result.y + result.height <= 1192)
    }

    @Test fun rotation_reclamps_saved_anchor_without_changing_sprite_size() {
        val portrait = resolver.resolve(PetAnchor(1000, 1500), 64, PresenceMode.ACTIVE_COMPANION, AvailableBounds(0, 24, 1080, 2200))
        val landscape = resolver.resolve(portrait.anchor, 64, PresenceMode.ACTIVE_COMPANION, AvailableBounds(0, 24, 2200, 1080))
        assertEquals(64, landscape.width)
        assertEquals(64, landscape.height)
        assertTrue(landscape.y >= 32)
        assertTrue(landscape.y + 64 <= 1072)
    }

    @Test fun foot_anchor_is_always_at_93_75_percent_of_window_height() {
        val result = resolver.resolve(PetAnchor(500, 700), 64, PresenceMode.ACTIVE_COMPANION, AvailableBounds(0, 0, 1080, 2200))
        assertEquals(result.y + 60, result.anchor.y)
    }

    @Test fun dp_sizes_scale_once_at_density_1_2_and_3() {
        for (density in listOf(1f, 2f, 3f)) {
            val sizePx = (64 * density).roundToInt()
            val resolver = OverlayBoundsResolver((8 * density).roundToInt(), (40 * density).roundToInt(), 0.9375f)
            val bounds = AvailableBounds(0, 0, (1080 * density).roundToInt(), (2200 * density).roundToInt())
            val placed = resolver.resolve(PetAnchor(bounds.right, bounds.bottom / 2), sizePx, PresenceMode.LOW_DISTURBANCE, bounds)
            assertEquals((40 * density).roundToInt(), bounds.right - placed.x)
            assertEquals(sizePx, placed.width)
        }
    }
}
```

- [x] **Step 2: 运行测试并确认 resolver 不存在**

Run:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.overlay.OverlayBoundsResolverTest"
```

Expected: 编译失败，缺少 `OverlayBoundsResolver`。

- [x] **Step 3: 实现纯 Kotlin 几何计算**

```kotlin
data class AvailableBounds(val left: Int, val top: Int, val right: Int, val bottom: Int)
data class WindowPlacement(val x: Int, val y: Int, val width: Int, val height: Int, val anchor: PetAnchor)

class OverlayBoundsResolver(
    private val fullMarginPx: Int,
    private val peekVisibleWidthPx: Int,
    private val anchorYRatio: Float
) {
    fun resolve(anchor: PetAnchor, spriteSizePx: Int, mode: PresenceMode, bounds: AvailableBounds): WindowPlacement {
        require(bounds.right > bounds.left && bounds.bottom > bounds.top)
        val rawY = anchor.y - (spriteSizePx * anchorYRatio).roundToInt()
        val minY = bounds.top + fullMarginPx
        val maxY = (bounds.bottom - fullMarginPx - spriteSizePx).coerceAtLeast(minY)
        val y = rawY.coerceIn(minY, maxY)
        val nearestLeft = anchor.x <= (bounds.left + bounds.right) / 2
        val x = if (mode == PresenceMode.LOW_DISTURBANCE) {
            if (nearestLeft) bounds.left - (spriteSizePx - peekVisibleWidthPx)
            else bounds.right - peekVisibleWidthPx
        } else {
            (anchor.x - spriteSizePx / 2).coerceIn(
                bounds.left + fullMarginPx,
                (bounds.right - fullMarginPx - spriteSizePx).coerceAtLeast(bounds.left + fullMarginPx)
            )
        }
        return WindowPlacement(
            x = x,
            y = y,
            width = spriteSizePx,
            height = spriteSizePx,
            anchor = PetAnchor(x + spriteSizePx / 2, y + (spriteSizePx * anchorYRatio).roundToInt())
        )
    }

    fun snapAfterDrag(rawWindowX: Int, rawWindowY: Int, spriteSizePx: Int, mode: PresenceMode, bounds: AvailableBounds): WindowPlacement {
        val draggedAnchor = PetAnchor(rawWindowX + spriteSizePx / 2, rawWindowY + (spriteSizePx * anchorYRatio).roundToInt())
        return resolve(draggedAnchor, spriteSizePx, mode, bounds)
    }
}
```

- [x] **Step 4: 实现 Android 可用区域提供者**

`AndroidAvailableBoundsProvider` 使用与添加 overlay 相同 display 的 `WindowManager.currentWindowMetrics`；把 metrics bounds 和 `systemBars() or displayCutout()`、IME 可见时的 bottom inset 统一转换为 **WindowManager `Gravity.TOP|START` 的屏幕像素坐标**，不把 Activity 局部坐标直接传给 surface。minSdk 30 已满足 API，不新增 WindowManager 兼容库。组合根从同一 display density 只转换一次 64dp、8dp、40dp、6dp 等尺寸为 px，resolver 只接受 px。config、旋转、显示尺寸、system bars、cutout 和 IME 可见范围变化均调用 `host.onBoundsChanged()`；若当前非 focusable overlay context 无法得到可靠 IME inset，使用当前 root window 的 IME 可见边界作为同一屏幕坐标输入，不能假设 0 inset 等于键盘未出现。

增加纯 resolver RED：窄屏宽度小于 sprite+16dp、可用高度变小、旋转后旧 anchor 重夹、左右吸边和反复显示/隐藏 IME 不漂移；设备测试记录 metrics、insets、最终 LayoutParams 坐标，确认宠物与内容窗都不进状态栏、刘海、手势区或键盘区域。

- [x] **Step 5: 运行边界测试并提交**

Run:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.overlay.OverlayBoundsResolverTest"
```

Expected: 四个测试 PASS。

```powershell
git add app/src/main/java/com/jev/probe/pet/overlay/OverlayBoundsResolver.kt app/src/main/java/com/jev/probe/pet/overlay/AndroidAvailableBoundsProvider.kt app/src/test/java/com/jev/probe/pet/overlay/OverlayBoundsResolverTest.kt
git diff --cached --check
git commit -m "功能: 统一皮崽悬浮窗边界与锚点计算"
```

### Task 4: 实现两个 WindowManager surface 与截图可见性 lease

**Files:**
- Create: `app/src/main/java/com/jev/probe/pet/overlay/PetBubbleView.kt`
- Create: `app/src/main/java/com/jev/probe/pet/overlay/PetOverlayHost.kt`
- Create: `app/src/main/java/com/jev/probe/pet/overlay/AndroidPetWindowSurface.kt`
- Create: `app/src/main/java/com/jev/probe/pet/overlay/ReplyPanelController.kt`
- Create: `app/src/main/java/com/jev/probe/pet/overlay/AndroidContentWindowSurface.kt`
- Test: `app/src/test/java/com/jev/probe/pet/overlay/PetOverlayHostTest.kt`
- Test: `app/src/test/java/com/jev/probe/pet/overlay/ReplyPanelControllerTest.kt`
- Create: `app/src/test/java/com/jev/probe/pet/overlay/OverlayFakes.kt`
- Modify: `app/src/test/java/com/jev/probe/pet/fixtures/PetFixtures.kt`
- Test: `app/src/androidTest/java/com/jev/probe/pet/overlay/OverlayWindowParamsTest.kt`

**Interfaces:**
- Consumes: `OverlayBoundsResolver`、`FrameSequencePlayer`、计划 02 的 `OverlayVisibilityLease`/`OverlayVisibilityLeaseFactory`。
- Produces: 可拖动/吸边/缩进的 `PetOverlayHost`，按需 add/remove 的 `ReplyPanelController`，截图 lease factory。

- [x] **Step 1: 写出双窗口生命周期和 lease 恢复失败测试**

```kotlin
class PetOverlayHostTest {
    @Test fun screenshot_lease_restores_exact_previous_visibility_once() {
        val pet = FakePetWindowSurface(visible = true)
        val content = FakeContentWindowSurface(attached = true, visible = true)
        val host = PetFixtures.overlayHost(pet, content)
        val lease = host.acquire()
        assertFalse(pet.visible)
        assertFalse(content.visible)
        lease.close()
        lease.close()
        assertTrue(pet.visible)
        assertTrue(content.visible)
        assertEquals(1, pet.restoreCalls)
        assertEquals(1, content.restoreCalls)
    }

    @Test fun screenshot_does_not_reopen_panel_that_was_closed() {
        val pet = FakePetWindowSurface(visible = true)
        val content = FakeContentWindowSurface(attached = false, visible = false)
        val host = PetFixtures.overlayHost(pet, content)
        host.acquire().close()
        assertFalse(content.attached)
        assertEquals(0, content.attachCalls)
    }

    @Test fun nested_leases_restore_only_after_last_close() {
        val pet = FakePetWindowSurface(visible = true)
        val host = PetFixtures.overlayHost(pet, FakeContentWindowSurface(attached = false, visible = false))
        val first = host.acquire(); val second = host.acquire()
        first.close(); assertFalse(pet.visible)
        second.close(); assertTrue(pet.visible)
        first.close(); assertEquals(1, pet.restoreCalls)
    }

    @Test fun failed_second_hide_rolls_back_first_and_old_lease_cannot_reopen_reattached_window() {
        val pet = FakePetWindowSurface(visible = true)
        val content = FakeContentWindowSurface(attached = true, visible = true)
        val host = PetFixtures.overlayHost(pet, content)
        content.failNextHide = true
        assertThrows(IllegalStateException::class.java) { host.acquire() }
        assertTrue(pet.visible)
        val staleLease = host.acquire()
        host.detach(); host.attach(PresenceMode.LOW_DISTURBANCE)
        assertFalse(pet.visible) // new desired attachment remains hidden during capture
        host.detach()
        staleLease.close()
        assertFalse(pet.attached) // old lease cannot revive either attachment
    }
}
```

```kotlin
class ReplyPanelControllerTest {
    @Test fun close_removes_content_surface_instead_of_hiding_large_window() {
        val surface = FakeContentWindowSurface(attached = false, visible = false)
        val controller = PetFixtures.replyPanel(surface)
        controller.open()
        controller.close()
        assertFalse(surface.attached)
        assertEquals(1, surface.removeCalls)
    }

    @Test fun transient_bubble_uses_same_content_surface_and_is_not_touchable() {
        val surface = FakeContentWindowSurface(attached = false, visible = false)
        val controller = PetFixtures.replyPanel(surface)
        controller.showPetBubble("我没催你，我只是替时间叹了口气。", BubbleStyle.NORMAL)
        assertEquals(ContentWindowMode.NON_TOUCHABLE_BUBBLE, surface.mode)
        controller.open()
        assertEquals(ContentWindowMode.INTERACTIVE_PANEL, surface.mode)
        assertEquals(1, surface.maxAttachedWindows)
    }
}
```

- [x] **Step 2: 运行 JVM 测试并确认 host/controller 不存在**

Run:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.overlay.PetOverlayHostTest" --tests "com.jev.probe.pet.overlay.ReplyPanelControllerTest"
```

Expected: 编译失败，缺少新 host、controller 或 fake 所依赖的 surface 接口。

- [x] **Step 3: 实现小型 surface 端口与 PetOverlayHost**

```kotlin
interface PetWindowSurface {
    val isAttached: Boolean
    val isVisible: Boolean
    fun attach(placement: WindowPlacement)
    fun update(placement: WindowPlacement)
    fun showFrame(@DrawableRes drawableRes: Int)
    fun setVisible(visible: Boolean)
    fun remove()
}

enum class ContentWindowMode { NON_TOUCHABLE_BUBBLE, INTERACTIVE_PANEL }
data class ReplyPanelUiModel(
    val loading: Boolean = false,
    val contextNoteCount: Int = 0,
    val contextHistoryCount: Int = 0,
    val contextSummary: String? = null,
    val captureNote: String? = null,
    val dangerText: String? = null,
    val intentText: String? = null,
    val candidates: List<ReplyCandidate> = emptyList(),
    val candidateSource: RuntimeContextKey? = null,
    val errorMessage: String? = null
)
sealed interface ContentWindowModel {
    data class Bubble(val text: String, val style: BubbleStyle) : ContentWindowModel
    data class Panel(val model: ReplyPanelUiModel) : ContentWindowModel
    data class Confirmation(val targetActionId: ActionRequestId, val prompt: String) : ContentWindowModel
}
interface ContentWindowSurface {
    val isAttached: Boolean
    val isVisible: Boolean
    fun show(mode: ContentWindowMode, model: ContentWindowModel)
    fun setVisible(visible: Boolean)
    fun remove()
}

fun interface AvailableBoundsProvider { fun current(): AvailableBounds }
interface PetPositionStore {
    fun load(): PetAnchor?
    fun save(anchor: PetAnchor)
}
```

`PetOverlayHost` 构造器只接收 `PetWindowSurface`、`ReplyPanelController`、`OverlayBoundsResolver`、`AvailableBoundsProvider`、`PetPositionStore`、`spriteSizePx` 和 `FrameSequencePlayer`；实现计划 02 的 `OverlayVisibilityLeaseFactory.acquire(): OverlayVisibilityLease`。第一个 lease 记录两个 surface 的 `(attachmentGeneration, wasVisible)`，按顺序隐藏，任一步抛异常即按已隐藏记录逐窗回滚后抛出；后续 lease 只增加 `hideDepth`，不重拍已隐藏快照。每个 lease 用 `AtomicBoolean` 保证只释放一次，只有最后一个 close 使深度归零。恢复时分别处理两个 surface，只有对应 attachment generation 未变且先前可见才设为可见；一窗失败不能跳过另一窗。`detach()` 先增加 host/attachment generation、取消播放器，然后幂等 remove 两窗；旧 lease close 不能 addView 或复活新 attachment。截图中收到的 attach/show/mode 更改只更新 host 的期望状态，实际 surface 继续隐藏，最后 close 后由 host 按最新期望状态应用；旧 lease 快照不得覆盖新期望状态。`acquire`、`close`、surface 状态转换均串行在 Main；factory 自身在隐藏后失败时负责恢复，因为 Plan 02 `ScreenCapture` 的 acquire 位于 `try/finally` 外。

Host 的其余公开方法固定为 `attach(mode)`、`detach()`、`play(animation)`、`onDrag(x,y)`、`onDragEnd(x,y)`、`onBoundsChanged()`、`setMode(mode)`、`isAttached`。`onDrag` 只更新窗口，`onDragEnd` 经 resolver 吸边后才保存脚底 anchor；`detach` 先 cancel player，再幂等 remove 两个 surface。

`ReplyPanelController` 的公开接口固定为 `open()`、`close()`、`showPetBubble(text, style)`、`hidePetBubble()`、`showCandidates(candidates, source: RuntimeContextKey)`、`showConfirmation(targetActionId: ActionRequestId, prompt)`、`render(model)`、`reset()`、`setVisible(visible)`、`isAttached` 与 `isVisible`。候选 source 是生成时 Plan 02 token/window/epoch 的不可变投影；复制可直接使用文字，填入必须重新交给 Plan 02 `FillRequest` 和当前 root/window 门禁。`OverlayFakes.kt` 实现上述两个 surface、内存 position store 和 fake scheduler；`FakeContentWindowSurface.failNextHide` 使下一次隐藏抛 `IllegalStateException`；测试 fixture 只负责用这些 fake 组装 host/controller，不复制生产判断。

- [x] **Step 4: 实现两个 Android surface 的严格窗口参数**

宠物窗口：`width=height=64dp`、`TYPE_APPLICATION_OVERLAY`、`FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCH_MODAL`、`PixelFormat.TRANSLUCENT`，根 View 尺寸与 sprite 的固定绘制 viewport 相同；绘制时按统一的透明内容 envelope 裁去源画布外侧留白并变换脚底锚点，使点击矩形贴合可见 sprite，不得加 316dp 或全屏透明父容器。拖动阈值 6dp，点击、拖动与 500ms 长按回调从 surface 交给 host；`ACTION_CANCEL` 清理长按 Runnable。权限撤销、`addView/updateViewLayout/removeView` 抛异常时按真实附着状态转为 detached，不留下假 `isAttached=true`。窗口 type 不使用需要 Activity token 的 application panel；当前 service context 已用 `TYPE_APPLICATION_OVERLAY`，真机仍须验证授权撤销与重建。

内容窗口只有一个：

- `NON_TOUCHABLE_BUBBLE` 使用 `FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCHABLE`，渲染仅包住内容的 `PetBubbleView`，不使用 `FLAG_LAYOUT_NO_LIMITS` 或全屏透明遮罩。Android 12+ 不可信 SAW 窗口触摸穿透还要求 `LayoutParams.alpha` 不超过 `InputManager.getMaximumObscuringOpacityForTouch()`；与宠物窗重叠时按组合透明度计算或避开重叠，不以 View 背景 alpha 冒充窗口 alpha。低于 API 31 仍用相同小窗口边界。
- `INTERACTIVE_PANEL` 使用 `FLAG_NOT_FOCUSABLE or FLAG_NOT_TOUCH_MODAL`，宽度为 `min(316dp, availableWidth-16dp)`，最大高度为可用高度的 40%，内部 ScrollView。
- `close()` 必须 `removeView` 并清空 view 引用；从气泡切面板先 `removeView` 再用新 params `addView`，WindowManager 中同时最多一个内容窗口。

内容 surface 使用 `DETACHED/BUBBLE/PANEL/HIDDEN_FOR_CAPTURE` 的唯一状态，失败后状态以真实 `isAttached` 为准；关闭、服务销毁与权限撤销均清理 View、监听器和回调。气泡/面板由同一 bounds provider 按宠物左右侧选择可用位置，避免状态栏、刘海、手势区与 IME；气泡文字按源 manifest 的 `left=62,top=58,right=48,bottom=52` inset 缩放并限制可见行数。纯装饰 effect 只绘在现有 sprite/content surface 内，不创建第三个 overlay；若未来另用可信 accessibility overlay，必须另作明确方案和触摸测试。

视觉固定为白/淡蓝/薄荷绿，与皮崽淡蓝围巾一致；圆角 18dp、描边 `#22000000`、面板标题“皮崽分析”。保留现有危险级别、真实意图、知识库计数、OCR 提示、候选卡片、重新分析、复制/填入；填入仍然只填不发送。

- [ ] **Step 5: 写并运行 WindowManager 参数 instrumentation 测试**

  状态：测试源码已实现并完成编译/打包；WindowManager 触摸穿透、权限撤销、旋转和 IME 行为为 D10 `NOT_RUN_DEVICE_REQUIRED`。

`OverlayWindowParamsTest` 不申请真实悬浮权限，只调用两个 surface 的 `createLayoutParams()` 纯构造方法并断言：宠物 window 为 64dp 方形；气泡含 `FLAG_NOT_TOUCHABLE`、无 `FLAG_LAYOUT_NO_LIMITS` 且 `LayoutParams.alpha` 满足系统阈值；面板不含 `FLAG_NOT_TOUCHABLE`；三者 type 均为 `TYPE_APPLICATION_OVERLAY`、窗口尺寸均非全屏。另增行为 instrumentation：Android 12+ 下气泡覆盖测试 App 按钮时，气泡独占区域的下层按钮收到点击；双窗重叠时 pet 实际 bounds 由 pet 接收、气泡其余区域仍穿透；关闭内容窗后同一区域触摸正常；权限撤销、旋转、IME 与 add/remove 异常后无残窗。Run:

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=com.jev.probe.pet.overlay.OverlayWindowParamsTest
```

Expected: 有设备时 PASS；无设备时参数/触摸/窗口行为均记录“待真机”，不能把 JVM 生命周期测试说成触摸穿透已验证。

- [x] **Step 6: 运行 JVM 测试并提交双窗口骨架**

Run:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.overlay.PetOverlayHostTest" --tests "com.jev.probe.pet.overlay.ReplyPanelControllerTest"
```

Expected: 全部 PASS。

```powershell
git add app/src/main/java/com/jev/probe/pet/overlay app/src/test/java/com/jev/probe/pet/overlay app/src/androidTest/java/com/jev/probe/pet/overlay
git diff --cached --check
git commit -m "功能: 实现皮崽双窗口悬浮层"
```

### Task 5: 用统一 dispatcher 把 PetAction 映射到 UI 与回执

**Files:**
- Create: `app/src/main/java/com/jev/probe/pet/overlay/PetOverlayActionDispatcher.kt`
- Test: `app/src/test/java/com/jev/probe/pet/overlay/PetOverlayActionDispatcherTest.kt`
- Create: `app/src/test/java/com/jev/probe/pet/overlay/OverlayDispatcherHarness.kt`

**Interfaces:**
- Consumes: 计划 03 的 `ApprovedDispatch(request: ActionRequest, expected: RuntimeContextKey?, gateRevision: Long)`、七种无内嵌 ID 的 `PetAction`、`ActionRequestId`、`ExecutionReceipt`，本计划的 host/panel/catalog；不依赖 `PetMemoryRepository`。
- Produces: 唯一 UI dispatcher `PetOverlayActionDispatcher : PetActionDispatcher`，只实现 `suspend dispatch(approved: ApprovedDispatch): ExecutionReceipt`；计划 05 只在既有接线中使用它，不得另建旁路 dispatcher。

- [x] **Step 1: 写出动作覆盖、主线程和失败回执测试**

```kotlin
class PetOverlayActionDispatcherTest {
    @Test fun all_seven_approved_ui_actions_return_their_request_id_once() = runTest {
        val harness = OverlayDispatcherHarness(this)
        val approved = harness.approvedSevenUiActions()
        val receipts = approved.map { harness.dispatcher.dispatch(it) }
        assertEquals(7, approved.size)
        assertTrue(receipts.all { it is ExecutionReceipt.Succeeded })
        assertEquals(approved.map { it.request.id }, receipts.map { it.actionId })
        assertEquals(7, harness.uiEffectCount)
    }

    @Test fun duplicate_id_and_stale_gate_do_not_repeat_or_start_ui_effect() = runTest {
        val harness = OverlayDispatcherHarness(this)
        val approved = harness.approvedAnimation(ActionRequestId("a1"), PetAnimation.WAVE)
        val first = harness.dispatcher.dispatch(approved)
        val duplicate = harness.dispatcher.dispatch(approved)
        assertEquals(first, duplicate)
        assertEquals(1, harness.uiEffectCount)
        val stale = harness.approvedAnimation(ActionRequestId("a2"), PetAnimation.WAVE, current = false)
        assertTrue(harness.dispatcher.dispatch(stale) is ExecutionReceipt.Failed)
        assertEquals(1, harness.uiEffectCount)
    }

    @Test fun surface_exception_becomes_structured_failure_without_message_leak() = runTest {
        val harness = OverlayDispatcherHarness(this, failAnimation = true)
        val receipt = harness.dispatcher.dispatch(harness.approvedAnimation(ActionRequestId("a1"), PetAnimation.WAVE))
        assertEquals(ActionRequestId("a1"), receipt.actionId)
        assertTrue(receipt is ExecutionReceipt.Failed)
        assertFalse(receipt.toString().contains("secret exception text"))
    }
}
```

`OverlayDispatcherHarness.approvedSevenUiActions()` 用 Plan 03 冻结的七个实际构造器各造一个 `ActionRequest(ActionRequestId, PetAction)`，其 `FakeApprovedDispatch` 只实现公开接口并可失效。再写 RED：在 IO 调 `dispatch` 时 surface 只在 Main 变更；Main 调度等待期间 gate 变旧则零副作用；相同 ID/不同动作拒绝并且不执行；候选携带原 `RuntimeContextKey`，点击经 Plan 02 `FillRequest` 门禁跨窗口/跨 request 返回 stale；确认框成功证据只表示展示。

- [x] **Step 2: 运行测试并确认 dispatcher 不存在**

Run:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.overlay.PetOverlayActionDispatcherTest"
```

Expected: 编译失败，缺少 `PetOverlayActionDispatcher`。

- [x] **Step 3: 实现穷尽动作映射**

`dispatch(approved)` 先读取 `approved.request.id/action`，在注入的 `mainDispatcher` 上、紧靠 UI 变更前检查 `approved.isStillCurrent()`，并用有界 ID→动作指纹/回执表保证同 ID 只执行一次；同 ID/不同动作结构化拒绝，不重放 UI。`when(action)` 穷尽七种 UI 行为；成功 evidence 只记录 `surface`、`animation`、`mode` 或 `candidateCount`，不记录气泡文本和候选正文。回执 `actionId` 必须与 `approved.request.id` 相同，关联 `expected/gateRevision` 按 Plan 03 冻结回执协议返回；捕获异常后写脱敏结构化日志并返回结构化 `DISPATCH_FAILED`，不把异常 message 放进用户回执。若失败可重试，runtime 必须给新 `ActionRequestId`，不能用原 ID 重放副作用。

映射固定如下：

```text
PlayAnimation       -> PetOverlayHost.play
ShowPetBubble       -> ReplyPanelController.showPetBubble
HidePetBubble       -> ReplyPanelController.hidePetBubble
SetOverlayPresence  -> PetOverlayHost.setMode
OpenReplyPanel       -> ReplyPanelController.open
ShowReplyCandidates -> ReplyPanelController.showCandidates(candidates, source: RuntimeContextKey)
RequestConfirmation -> ReplyPanelController.showConfirmation
```

- [x] **Step 4: 运行 dispatcher 测试并提交**

Run:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.overlay.PetOverlayActionDispatcherTest"
```

Expected: 两个测试 PASS，失败回执不含原异常文字。

```powershell
git add app/src/main/java/com/jev/probe/pet/overlay/PetOverlayActionDispatcher.kt app/src/test/java/com/jev/probe/pet/overlay/PetOverlayActionDispatcherTest.kt
git diff --cached --check
git commit -m "功能: 接入皮崽 UI 动作派发回执"
```

### Task 6: 替换旧 OverlayController、接入设置与截图 lease

**Files:**
- Modify: `app/src/main/java/com/jev/probe/capture/ChatCaptureService.kt`
- Modify: 计划 02 的 `app/src/main/java/com/jev/probe/capture/ChatCaptureComposition.kt` 与唯一 `ChatCaptureUi` adapter
- Modify: 计划 02 最终保留的 `app/src/main/java/com/jev/probe/capture/ocr/ScreenCapture.kt`
- Modify: `app/src/main/java/com/jev/probe/core/Prefs.kt`
- Modify: `app/src/main/java/com/jev/probe/SettingsActivity.kt`
- Create: `app/src/main/java/com/jev/probe/pet/overlay/PresenceModeCodec.kt`
- Create: `app/src/main/java/com/jev/probe/pet/overlay/PrefsPetPositionStore.kt`
- Delete: `app/src/main/java/com/jev/probe/overlay/OverlayController.kt`
- Test: `app/src/test/java/com/jev/probe/pet/overlay/PetOverlaySettingsTest.kt`
- Test: 计划 02 的 `app/src/test/java/com/jev/probe/pet/capture/ocr/ScreenCaptureTest.kt`

**Interfaces:**
- Consumes: 新 host/panel/dispatcher，计划 02 的 `OverlayVisibilityLeaseFactory` 与截图成功/失败/超时回归。
- Produces: 正式运行路径只使用新双窗口；用户可切换低打扰/活跃陪伴；旧类零引用并删除。

- [x] **Step 1: 先写模式持久化与 lease 回归测试**

`PetOverlaySettingsTest` 直接测试 `PresenceModeCodec.decode/encode`：未知值与 null 回退 `LOW_DISTURBANCE`，`ACTIVE_COMPANION` 编码后可无损解码；在计划 02 的 `ScreenCaptureTest` 增加成功、平台失败、watchdog 超时、取消、平台同步异常与迟到 callback 的回归：每次已 acquire 的 lease `closeCount == 1`，节流在 acquire 前返回则 `acquireCount == 0`。再用 `ChatCaptureFlowTest` 的真实 UI port 输入做 RED：旧回复跨会话不进新 panel；隐藏/park 后两个 surface detach；候选按钮继续走 `FillRequest` 当前性门禁；长按菜单保留手动分析、一次 OCR、存联系人、设置和本次隐藏。

- [x] **Step 2: 运行定向测试并确认新设置/新接线尚未实现**

Run:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.overlay.PetOverlaySettingsTest" --tests "com.jev.probe.pet.capture.ocr.ScreenCaptureTest" --tests "com.jev.probe.pet.capture.ChatCaptureFlowTest"
```

Expected: 模式测试因 preference adapter 不存在失败；新 host lease/唯一 UI 接线断言失败。Plan 02 已通过的原截图测试保持通过，不能人为要求它们重新失败。

- [x] **Step 3: 在 Prefs 和设置页加入唯一模式开关**

`PresenceModeCodec.encode(mode)` 返回枚举 name，`decode(raw)` 只接受两个已知 name，其余值返回 `LOW_DISTURBANCE`。`Prefs` 增加 `petPresenceMode`、`petAnchorX`、`petAnchorY` 并通过 codec 存取。`PrefsPetPositionStore` 优先读取新 anchor；新值不存在时只把旧 `bubbleX/bubbleY` 当成窗口左上角，用注入的 `spriteSizePx` 换算为 `x + width/2`、`y + height*0.9375`，首次拖动后写新 key，不能把旧 top-left 冒充脚底锚点。计划 06 再统一迁移设置结构。设置页“外观”卡片增加一行“活跃陪伴（完整显示并增加主动互动）”；关闭时文案说明“低打扰：边缘缩进、场景触发、随叫随到”。保存按钮只写这一枚举，不创建第二个会相互冲突的“完整显示”布尔值。

- [x] **Step 4: 用新组件逐项替换 ChatCaptureService 调用**

在 Plan 02 的 `ChatCaptureComposition` 中一次组装 `PetOverlayHost`、`ReplyPanelController`、唯一 `PetOverlayActionDispatcher` 与 `OverlayVisibilityLeaseFactory`，让现有 `ChatCaptureUi` adapter 一次切换到新 host/panel；`ChatCaptureService` 仅保留生命周期与用户菜单回调。不得在 service 各方法内 new 新组件或保留新旧 overlay 可并行使用的开关。按下表把 adapter 的旧调用一次切换成新调用，旧 `OverlayController` 在同一迁移批次删除：

| 旧调用 | 新调用 |
|---|---|
| `OverlayController(this)` | `ChatCaptureComposition` 创建并只暴露新 host/panel/dispatcher |
| `showIdle` | host attach/play `IDLE`，内容窗口保持关闭 |
| `showLoading` | panel loading model；若 runtime 已批准 `PlayAnimation(THINK)`，仅经 `dispatch(ApprovedDispatch)` 播放 |
| `setContextInfo` / `setNote` | panel 更新不可变 `ReplyPanelUiModel` |
| `showError` | panel error model；若 runtime 已批准 `PlayAnimation(WARNING)`，仅经 `dispatch(ApprovedDispatch)` 播放 |
| `showJudgment` | panel render judgment model |
| `showReplies` | panel render candidates 与生成时的不可变 `RuntimeContextKey`，保留 copy/fill 回调并经 Plan 02 `FillRequest` 复核 |
| `resetForNewConversation` | panel reset 并关闭，host 保持小窗口 |
| `isShowing` | `host.isAttached` |
| `hide` | `host.detach()`（内部同时 close panel） |
| `setHiddenForShot` | 删除；`ScreenCapture` 只使用注入的 `OverlayVisibilityLeaseFactory` |

宠物点击打开回复面板或触发手动分析；长按菜单保留“一次 OCR、保存联系人、设置、隐藏本次”，只是承载 View 改为宠物窗口回调。`onDestroy` 先禁用新回调/请求，再取消 service scope、player/Handler，最后幂等 detach 两个 surface；旧截图 lease 迟到 close 不得重建它们。Plan 02 `ChatCaptureFlow` 的 token/current-window 门禁仍是所有判断、候选与填入 UI 更新的唯一入口。

- [x] **Step 5: 把 PetOverlayHost 作为计划 02 lease factory 注入截图链路**

`ChatCaptureComposition` 的 `ScreenCapture` 构造处传入计划 02 已冻结的 `leaseFactory = petOverlayHost`；删掉旧 `ScreenCapture(service, hideOverlay, restoreOverlay)` 过渡构造调用。禁止恢复回调直接 `setVisible(true)`；恢复只能经 host 的引用计数 lease 协议完成，且服从最新期望状态与 attachment generation。

- [x] **Step 6: 跑完回归后删除旧类**

Run:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.overlay.*" --tests "com.jev.probe.pet.capture.ocr.ScreenCaptureTest" --tests "com.jev.probe.pet.capture.ChatCaptureFlowTest"
rg -n "OverlayController|setHiddenForShot" app/src
```

Expected: 测试 PASS；第二条在删除文件后零结果；实际运行路径只在 `ChatCaptureComposition` 组装一次 dispatcher。达到这个结果才在同一原子迁移提交中删除 `OverlayController.kt`：

```powershell
git add app/src/main/java/com/jev/probe/capture app/src/main/java/com/jev/probe/core/Prefs.kt app/src/main/java/com/jev/probe/SettingsActivity.kt app/src/main/java/com/jev/probe/pet/overlay app/src/test
git add -u app/src/main/java/com/jev/probe/overlay/OverlayController.kt
git diff --cached --check
git commit -m "重构: 用皮崽双窗口替换旧悬浮层"
```

### Task 7: 执行资源、窗口、截图和真机终检

**Files:**
- Review: `app/src/main/res/drawable-nodpi/pet_*.png`
- Review: `app/src/main/java/com/jev/probe/pet/overlay/`
- Review: `app/src/main/java/com/jev/probe/capture/`
- Review: `app/src/main/java/com/jev/probe/SettingsActivity.kt`

**Interfaces:**
- Consumes: Task 1-6 的完整实现。
- Produces: 可交给计划 05 的稳定 UI 与唯一 dispatcher。

- [x] **Step 1: 运行 56 个资源和全部 JVM 回归**

Run:

```powershell
.\gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.overlay.*"
.\gradlew.bat :app:testDebugUnitTest
```

Expected: 56 个资源、catalog、帧序列重入/取消、密度/安全区、双窗口生命周期、lease 引用计数/旧 generation、批准动作 ID 幂等与截图回归全部 PASS。

- [ ] **Step 2: 运行 Android、Lint 和构建门禁**

  状态：Lint、构建与 `git diff --check` PASS；`connectedDebugAndroidTest` 为 D10 `NOT_RUN_DEVICE_REQUIRED`。

Run:

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest
.\gradlew.bat :app:lintDebug :app:assembleDebug
git diff --check
```

Expected: 有设备时 instrumentation PASS，覆盖 AAPT 后资源解码、Android 12+ 气泡点击穿透、两窗重叠/关闭、权限撤销、旋转、IME 与截图恢复；Lint、构建、whitespace 检查 PASS。无设备时明确记录 instrumentation pending，不能声称真机验证完成。

- [x] **Step 3: 检查资源和旧路径清洁度**

Run:

```powershell
(Get-ChildItem app/src/main/res/drawable-nodpi/pet_*.png).Count
rg -n "OverlayController|xiaoban|frame_00|BitmapFactory\.decodeResource|Thread\.sleep|NotImplementedError" app/src/main
git status --short
```

Expected: 计数为 56；源码检查零结果；工作树没有 review 拼图、ZIP、临时脚本、APK、日志或未知二进制文件。

- [ ] **Step 4: 在真机逐项验收，不使用私人聊天内容作证据**

  状态：`NOT_RUN_DEVICE_REQUIRED`（D10）；没有生成私人聊天内容或伪造视觉/触摸结论。

使用固定测试会话完成：默认边缘缩进与实际可见猫身、活跃模式完整显示、左右吸边、横竖屏、键盘开关、系统手势区、点击/拖动/长按、16 个静态情绪、6 组四帧动作、快速切动画、短气泡覆盖测试按钮时 Android 12+ 下层点击仍到达、双窗重叠/关闭后触摸、候选复制与只填入不发送、截图成功/失败/超时/取消恢复、悬浮权限撤销、服务重启位置恢复。证据只记录设备/系统版本、步骤、窗口尺寸、状态与 PASS/FAIL，不保存真实聊天正文或截图。

- [x] **Step 5: 主 Agent 复核调用链和接口冻结**

从 `ChatCaptureService → ChatCaptureComposition → ChatCaptureUi → host/panel` 追一遍，再从 `PetRuntime → ApprovedDispatch → PetOverlayActionDispatcher` 穷尽检查七种 `PetAction`；确认不存在裸 action 派发、直接 WindowManager 旁路、第三个窗口、`OverlayController` 活路径或直接发送消息 API。计划 05 接入 `ConversationSkill` 时只复用既有 dispatcher 和 UI 接线，所有模型动作经 `PetRuntime.submit(proposals: List<ActionProposal>)`、策略、action ID 幂等和回执。

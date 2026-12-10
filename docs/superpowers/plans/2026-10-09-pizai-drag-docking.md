# Pizai Drag and Docking Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 让皮崽拖动跟手、左右平滑吸边，点按探出后按交互状态缩回，并保持现有微信分析和单猫窗口生命周期。

**Architecture:** 复用现有 `OverlayBoundsResolver`、`FrameScheduler`、窗口和截图 lease；增加一个可取消的位置插值器。`PetOverlayHost` 仍是唯一位置出口，持久陪伴模式与临时展开分离；不重写聊天管线。

**Tech Stack:** Kotlin、Android WindowManager、Handler、JUnit 4、Robolectric；现有 compileSdk/targetSdk 35、minSdk 30、JVM 17，无新增依赖。

**Spec:** [已确认设计](D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1/docs/superpowers/specs/2026-10-09-pizai-motion-and-meow-design.md)，本计划实现 §4.1 和相关 §7–9。自主走动/自然动作、猫叫分别是后两批，不属于本批完成声明，也没有取消。

## Global Constraints

- 吸附区域初始为边缘内 48dp，吸附时使用平滑减速，不瞬移。
- 低打扰模式松手后回到最近左右边缘并部分缩进；活跃模式在中间松手可保留位置，在吸附区域内则靠边完整显示。
- 面板关闭或互动结束后，低打扰模式在 8 秒无操作后缩回；用户持续拖动或面板仍打开时不计时缩回。
- 只保存完成拖动或停靠后的稳定位置；不逐帧写数据库。
- 扩展现有组装根，不建立第二个无障碍服务或独立悬浮宠物进程。
- 截图 lease 覆盖期间暂停自主移动与音效，结束后按最新场景恢复，不能恢复旧路径。本批取消吸附和缩回计时，释放后重新计算，不恢复过期插值。
- 测试集中放在 `app/src/test/java/com/jev/probe/pet/` 的相关子目录；设备测试放在相应 `androidTest` 子目录，不运行会清除用户生产配置的测试。
- 本轮不改模型密钥、无障碍服务身份或微信设置；不卸载、不清数据、不自动推送或发布。
- 手机安装与真机操作需另行取得用户授权；保留当前 APK，先核对同包名同签名再覆盖，未保存输入风险提前说明。
- 保留所有当前未提交修复。已有脏文件不得整文件暂存；不能为提交本批而混入旧改动。

## Review Focus

1. 多点触控、取消后再收到 UP：不能误点猫、长按菜单或留下拖动态；Task 4 的取消/第二指测试。
2. 吸附途中出现键盘或旋转：新边界优先，旧回调不能写回旧坐标；Task 3 的边界代次测试。
3. 截图嵌套 lease、隐藏失败、窗口移除失败：无第二只猫、无迟到复活或落盘；Task 3 保留旧异常用例并增加计时取消测试。
4. 重复场景事件刷新相同模式：不能立即缩回、不断重启计时或把 ACTIVE 改成 LOW_DISTURBANCE；Task 3 的模式/临时展开测试。
5. 负坐标、RTL 和有系统栏的屏幕：坐标体系一致、触摸窗口仍为 64dp，不把数学坐标当真机通过；Task 4 布局参数测试及 Task 5 实机证据。

---

## 实施顺序与文件责任

工作目录：`D:\Codex\jev-chat-jarvis\.worktrees\pizai-v1`，分支 `feature/pizai-v1`，计划起点 `517cacd`。开始执行时重新检查 HEAD 和脏文件，不能假设它们未变化。

| 文件 | 动作 / 单一责任 |
|---|---|
| `app/src/main/java/com/jev/probe/pet/overlay/OverlayBoundsResolver.kt` | 修改；拖动限制、吸边几何和靠边完整展开 |
| `app/src/main/java/com/jev/probe/pet/overlay/PetPositionAnimator.kt` | 新建；可取消的减速插值，不创建窗口、不存设置 |
| `app/src/main/java/com/jev/probe/pet/overlay/PetOverlayHost.kt` | 修改；位置执行、临时展开、交互优先级、稳定位置保存 |
| `app/src/main/java/com/jev/probe/pet/overlay/ReplyPanelController.kt` | 小改；真实交互面板占用状态通知，保留现有候选与错误保护 |
| `app/src/main/java/com/jev/probe/pet/overlay/AndroidPetWindowSurface.kt` | 修改；触摸取消、单指识别、实际窗口布局 |
| `app/src/main/java/com/jev/probe/pet/overlay/AndroidContentWindowSurface.kt` | 小改；内容窗口使用与宠物相同的绝对坐标，不放宽窗口边界 |
| `app/src/main/java/com/jev/probe/capture/ChatCaptureComposition.kt` | 小改；注入时钟/调度器、连接和释放回调 |
| `app/src/test/java/com/jev/probe/pet/overlay/TimedOverlayScheduler.kt` | 新建；可控时间、故意投递已取消任务的回归夹具 |
| `app/src/test/java/com/jev/probe/pet/overlay/PetMotionTestFixture.kt` | 新建；统一 host/面板/位置存储夹具 |
| `app/src/test/java/com/jev/probe/pet/overlay/OverlayBoundsResolverTest.kt` | 增加阈值、拖动和展开几何测试 |
| `app/src/test/java/com/jev/probe/pet/overlay/PetPositionAnimatorTest.kt` | 新建；插值、取消、完成与重入测试 |
| `app/src/test/java/com/jev/probe/pet/overlay/PetOverlayMotionTest.kt` | 新建；host 的吸附、展开、面板与截图计时测试 |
| `app/src/test/java/com/jev/probe/pet/overlay/ReplyPanelInteractionTest.kt` | 新建；交互状态通知及失败通知测试 |
| `app/src/test/java/com/jev/probe/pet/overlay/AndroidPetTouchTest.kt` | 新建；真实 View 触摸序列、布局参数、窗口数量测试 |
| `docs/pizai-motion-docking-acceptance.md` | 新建；本批机器证据、设备待验项、APK/hash 和回滚说明 |

不增加设置字段或数据库版本。本批不生成图片、不引入音频、不修改模型协议或无障碍身份。

## 运行约定与基线门槛

2026-10-09 已尝试现有四组定向测试。Gradle 在执行测试前失败：Java NIO loopback 建连报 `Invalid argument: connect`；`--no-daemon` 重试仍失败。它不是测试断言失败，也不能记为测试通过。执行 Task 1 的 RED 前先恢复本地测试运行；仅在当前构建进程内调整工具参数，不能关闭防火墙、改手机或修改安全设置。若无法恢复，报告环境阻塞，不伪造 RED/GREEN。

所有代码步骤使用同一个 PowerShell 会话中的构建函数；它不生成脚本文件：

```powershell
Set-Location -LiteralPath 'D:\Codex\jev-chat-jarvis\.worktrees\pizai-v1'
function Invoke-PizaiGradle {
    & 'D:\Codex\android-toolchain\jdk-extracted\jdk-17.0.20.1+1\bin\java.exe' `
        -classpath 'gradle/wrapper/gradle-wrapper.jar' `
        org.gradle.wrapper.GradleWrapperMain @args --console=plain
    if ($LASTEXITCODE -ne 0) { throw "Gradle exit code $LASTEXITCODE" }
}
```

每个测试小循环：只写该行为测试 → 运行并记录实际 RED → 最小实现 → 同命令 GREEN → 相邻回归。编译错误可以证明新增接口缺失，但环境错误不是 RED。每一步控制为 2–5 分钟的小动作；不要一次写完所有实现才补测试。

## Task 1：确定性拖动与吸边几何

**Files:** 修改 `OverlayBoundsResolver.kt`；测试 `OverlayBoundsResolverTest.kt`，均在上表精确目录。

**Interfaces:**

- Consumes: `AvailableBounds(left: Int, top: Int, right: Int, bottom: Int)`、`PetAnchor(x: Int, y: Int)`、现有 `WindowPlacement`、`PresenceMode`。
- Produces: 构造器末尾增加 `snapThresholdPx: Int = 48`；`clampDuringDrag(rawWindowX: Int, rawWindowY: Int, spriteSizePx: Int, bounds: AvailableBounds): WindowPlacement`；`resolveExpanded(anchor: PetAnchor, spriteSizePx: Int, bounds: AvailableBounds): WindowPlacement`；保留现有 `resolve`、`snapAfterDrag` 和 `footAnchor` 签名。

- [ ] 写阈值 RED，边缘距离指窗口外侧到可用边缘的距离，不是脚底中心距离；恰好 48px 属于吸附区：

```kotlin
@Test fun active_snap_threshold_is_inclusive_and_middle_stays_put() {
    val r = OverlayBoundsResolver(8, 40, 1f, snapThresholdPx = 48)
    val area = AvailableBounds(0, 24, 400, 800)
    fun at(x: Int) = r.snapAfterDrag(x, 200, 64, PresenceMode.ACTIVE, area).x
    assertEquals(8, at(48))
    assertEquals(49, at(49))
    assertEquals(200, at(200))
    assertEquals(328, at(288)) // right distance = 400 - 288 - 64 = 48
    assertEquals(287, at(287))
}
```

- [ ] 运行 `Invoke-PizaiGradle :app:testDebugUnitTest --tests 'com.jev.probe.pet.overlay.OverlayBoundsResolverTest.active_snap_threshold_is_inclusive_and_middle_stays_put'`；预期缺构造参数或 `at(48)` 断言失败。
- [ ] 最小实现：LOW 继续按最近边；ACTIVE 先以原始左右距离判断，两个边都命中时取窗口中心较近的一边，再调用现有 `resolve` 限制 y 和脚底。核心代码：

```kotlin
val rawAnchor = footAnchor(rawWindowX, rawWindowY, spriteSizePx)
if (mode == PresenceMode.LOW_DISTURBANCE) return resolve(rawAnchor, spriteSizePx, mode, bounds)
val nearLeft = rawWindowX - bounds.left <= snapThresholdPx
val nearRight = bounds.right - rawWindowX - spriteSizePx <= snapThresholdPx
val snappedX = when {
    nearLeft && nearRight -> if (rawAnchor.x <= bounds.left + bounds.width / 2) bounds.left else bounds.right
    nearLeft -> bounds.left
    nearRight -> bounds.right
    else -> rawAnchor.x
}
return resolve(rawAnchor.copy(x = snappedX), spriteSizePx, PresenceMode.ACTIVE, bounds)
```

- [ ] 同命令 GREEN；再逐个 RED/GREEN 增加 `expanded_peek_keeps_its_edge`（左 -24→8，右 360→328）、`drag_clamps_without_snapping`（中部 x=200 保持；允许左右 peek 范围）、`density_scales_threshold_once`（1/2/3 倍）、`narrow_area_and_midpoint_choose_deterministically`（48px 宽区域不抛异常且脚底在边界内）。
- [ ] `resolveExpanded` 用 anchor 的最近边选择 `bounds.left` 或 `bounds.right` 再调用 ACTIVE `resolve`。`clampDuringDrag` 将 x 限制在 `left-size+peek .. right-peek`、y 沿用现有安全范围，使用 `footAnchor`，不根据 LOW 模式在 MOVE 时吸边。所有范围上限用 `coerceAtLeast(min)`；加入 `require(snapThresholdPx >= 0)`。
- [ ] 跑整组 `OverlayBoundsResolverTest`；检查新接口仅为本批调用所需。
- [ ] 暂存这两个原本干净的文件，`git diff --cached --check` 并检查暂存内容后中文提交：`增加皮崽拖动边界与左右吸附几何`。不得暂存其他文件。

## Task 2：可取消的平滑位置插值

**Files:** 新建 `PetPositionAnimator.kt`、`TimedOverlayScheduler.kt`、`PetPositionAnimatorTest.kt`。

**Interfaces:**

- Consumes: 现有 `FrameScheduler.schedule(delayMs: Long, block: () -> Unit): ScheduledFrame`、`ScheduledFrame.cancel()`。
- Produces: `data class PixelOffset(val x: Int, val y: Int)`；`PetPositionAnimator(scheduler: FrameScheduler, nowMillis: () -> Long, durationMs: Long = 240, frameMs: Long = 16)`；`animate(from: PixelOffset, to: PixelOffset, onPosition: (PixelOffset) -> Unit, onFinished: () -> Unit = {})`；`cancel()`。
- Test API: `TimedOverlayScheduler.nowMs: Long`、`pendingCount: Int`、`lastTask: Task`、`advanceBy(deltaMs: Long)`；`Task.deliverEvenIfCancelled()`。

- [ ] 写可控调度器，任务仅含到期时间、block、取消/已投递标记；`advanceBy` 按到期顺序执行并推进 nowMs，最后设为目标时间。此夹具不接 Android、不自发运行。写 RED：

```kotlin
internal class TimedOverlayScheduler : FrameScheduler {
    internal class Task(val due: Long, private val block: () -> Unit) : ScheduledFrame {
        var cancelled = false
        var delivered = false
        override fun cancel() { cancelled = true }
        fun deliverEvenIfCancelled() { delivered = true; block() }
    }
    var nowMs = 0L
        private set
    private val tasks = mutableListOf<Task>()
    val lastTask get() = tasks.last()
    val pendingCount get() = tasks.count { !it.cancelled && !it.delivered }
    override fun schedule(delayMs: Long, block: () -> Unit): ScheduledFrame {
        require(delayMs >= 0)
        return Task(nowMs + delayMs, block).also(tasks::add)
    }
    fun advanceBy(deltaMs: Long) {
        require(deltaMs >= 0)
        val target = nowMs + deltaMs
        while (true) {
            val next = tasks.filter { !it.cancelled && !it.delivered && it.due <= target }
                .minByOrNull { it.due } ?: break
            nowMs = next.due
            next.deliverEvenIfCancelled()
        }
        nowMs = target
    }
}

@Test fun snap_decelerates_reaches_exact_end_and_finishes_once() {
    val clock = TimedOverlayScheduler()
    val positions = mutableListOf<PixelOffset>()
    var finished = 0
    val animator = PetPositionAnimator(clock, { clock.nowMs })
    animator.animate(PixelOffset(0, 10), PixelOffset(100, 20), positions::add) { finished++ }
    assertEquals(PixelOffset(0, 10), positions.single())
    clock.advanceBy(120)
    assertTrue(positions.last().x in 80..95)
    clock.advanceBy(120)
    assertEquals(PixelOffset(100, 20), positions.last())
    assertEquals(1, finished)
    assertEquals(0, clock.pendingCount)
}
```

- [ ] 运行 `Invoke-PizaiGradle :app:testDebugUnitTest --tests 'com.jev.probe.pet.overlay.PetPositionAnimatorTest'`；预期缺插值器接口。
- [ ] 实现仅一个 pending 任务和 generation。`animate` 先 cancel，发起点，按单调时钟计算 t；结束位置精确等于目标、完成只回调一次。每次调用外部 callback 后重新核对 generation，避免 callback 内 cancel/restart 后又排旧任务。核心插值：

```kotlin
val elapsed = maxOf(lastElapsed, (nowMillis() - startedAt).coerceAtLeast(0))
lastElapsed = elapsed
val t = (elapsed.toFloat() / durationMs).coerceIn(0f, 1f)
val eased = 1f - (1f - t) * (1f - t) * (1f - t)
val next = PixelOffset(
    (from.x + (to.x - from.x).toFloat() * eased).roundToInt(),
    (from.y + (to.y - from.y).toFloat() * eased).roundToInt()
)
onPosition(if (t == 1f) to else next)
```

- [ ] 同命令 GREEN；逐个补 RED/GREEN：`cancelled_callback_cannot_move_or_finish`（保存 lastTask，cancel 后强行投递）、`restart_discards_old_target`、`position_callback_can_cancel_without_scheduling_again`、`equal_endpoints_finish_without_timer`、`clock_rollback_never_moves_backwards`（使用已达到的最大 elapsed，不能只 clamp 到零）。构造器 `require(durationMs > 0 && frameMs > 0)`。
- [ ] 运行 `PetPositionAnimatorTest` 加 `FrameSequencePlayerTest`，确认没有新帧播放器、线程或依赖。
- [ ] 中文提交，仅本任务文件：`增加可取消的皮崽吸附插值器`。

## Task 3：Host 统一状态、临时探出和稳定落盘

**Files:** 修改 `PetOverlayHost.kt`、`ReplyPanelController.kt`；新建 `PetMotionTestFixture.kt`、`PetOverlayMotionTest.kt`、`ReplyPanelInteractionTest.kt`；更新下列既有 host 构造调用，其他逻辑不变：

- `app/src/test/java/com/jev/probe/pet/overlay/PetOverlayHostTest.kt`
- `app/src/test/java/com/jev/probe/pet/overlay/PetCaptureUiAdapterTest.kt`
- `app/src/test/java/com/jev/probe/pet/overlay/OverlayDispatcherHarness.kt`
- `app/src/test/java/com/jev/probe/pet/capture/ManualOcrParkIntegrationTest.kt`
- `app/src/test/java/com/jev/probe/pet/capture/ReplyPanelParkIntegrationTest.kt`
- `app/src/test/java/com/jev/probe/pet/integration/chat/PetChatIntegrationTest.kt`
- `app/src/main/java/com/jev/probe/capture/ChatCaptureComposition.kt`（仅补构造参数，让这一提交可编译；触摸/布局接线归 Task 4）。

**Interfaces:**

- Consumes: Task 1 三个几何函数；Task 2 `PixelOffset`/插值器/时钟夹具；现有 `PetPositionStore.load()/save(anchor: PetAnchor)` 和截图 lease。
- Produces: Host 构造器在 `spriteSizePx: Int` 后新增必填 `scheduler: FrameScheduler, nowMillis: () -> Long, onMotionFailure: (String) -> Unit`；保留所有现有公共方法；新增 `onInteractionStart(): Unit`、`onInteractionEnd(): Unit`、`onDragCancel(): Unit`、`onPanelInteractionChanged(open: Boolean): Unit`。
- Produces: Panel 新增 `var onInteractionChanged: ((Boolean) -> Unit)? = null`、`val isInteractionOpen: Boolean`。指 Panel/Menu/Confirmation 的实际交互窗口占用；截图隐藏不是关闭，bubble 不算交互面板。
- Test fixture: `PetMotionTestFixture` 公开 `clock`、`pet`、`panel`、`saved: MutableList<PetAnchor>`、可写 `area: AvailableBounds`、`host`；全用现有 fake，无新增影子业务类。

- [ ] 先建统一夹具：

```kotlin
internal class PetMotionTestFixture {
    val clock = TimedOverlayScheduler()
    val pet = FakePetWindowSurface()
    val panel = ReplyPanelController(FakeContentWindowSurface(), clock)
    val saved = mutableListOf<PetAnchor>()
    val failures = mutableListOf<String>()
    var area = AvailableBounds(0, 24, 400, 800)
    val host = PetOverlayHost(pet, panel, OverlayBoundsResolver(8, 40, 1f),
        AvailableBoundsProvider { area }, object : PetPositionStore {
            override fun load(): PetAnchor? = saved.lastOrNull()
            override fun save(anchor: PetAnchor) { saved += anchor }
        }, 64, clock, { clock.nowMs }, { failures += it })
    init { panel.onInteractionChanged = host::onPanelInteractionChanged }
}
```

- [ ] 写 RED，运行 `Invoke-PizaiGradle :app:testDebugUnitTest --tests 'com.jev.probe.pet.overlay.PetOverlayMotionTest'`：

```kotlin
@Test fun drag_end_animates_then_saves_only_final_anchor() {
    val f = PetMotionTestFixture()
    f.host.attach(PresenceMode.ACTIVE)
    f.host.onInteractionStart()
    f.host.onDrag(30, 200)
    f.host.onDragEnd(30, 200)
    assertEquals(30, f.host.currentPlacement!!.x)
    assertTrue(f.saved.isEmpty())
    f.clock.advanceBy(240)
    assertEquals(8, f.host.currentPlacement!!.x)
    assertEquals(listOf(PetAnchor(40, 264)), f.saved)
}
```

- [ ] 最小接入吸附：Host 持有插值器；`onDrag` 更新 placement 和 anchor，调用 `clampDuringDrag`；结束按最新 bounds 求目标，动画帧只更新窗口/内存；完成且同 generation、仍 attached、非截图隐藏才 save 一次。所有位置更新经同一个 `applyPlacement(next: WindowPlacement): Unit`，先成功 `pet.update(next)` 再更新内存和面板位置。

```kotlin
private fun applyPlacement(next: WindowPlacement) {
    pet.update(next)
    placement = next
    anchor = next.anchor
    panel.onBoundsChanged()
}
```

- [ ] 给所有构造调用补实际 `FrameScheduler`、单调时钟和失败回调；production 使用已有 Handler 的调度能力、`SystemClock::uptimeMillis`，失败回调仅记录固定 reason（如 `window_update_failed`），不记录异常正文或聊天。测试使用统一 `TimedOverlayScheduler` 并收集 failures。不要给 production 增加“未注入则瞬移”的隐藏兜底。RED/GREEN 确认吸附完成只写一次，`onDragCancel` 不写被中断位置。
- [ ] 单独测试 Panel 通知：open→render→menu→close 只发 `[true, false]`；show 失败且没有窗口不得发 true；remove 失败时只要原交互 surface 仍 attached 就保持占用，不发 false；captureHidden true/false 不发关闭/打开。修改 Panel 小范围状态通知，不改现有 retained candidates、错误禁用和菜单返回行为。

```kotlin
@Test fun failed_remove_keeps_interaction_occupied_until_retry_succeeds() {
    val surface = FakeContentWindowSurface()
    val panel = ReplyPanelController(surface, FakeBubbleScheduler())
    val notifications = mutableListOf<Boolean>()
    panel.onInteractionChanged = { notifications += it }
    panel.open()
    surface.failNextRemove = true
    assertThrows(IllegalStateException::class.java) { panel.close() }
    assertTrue(panel.isInteractionOpen)
    assertEquals(listOf(true), notifications)
    panel.close()
    assertFalse(panel.isInteractionOpen)
    assertEquals(listOf(true, false), notifications)
}
```

- [ ] Panel 增加 `private var lastInteractionOpen = false` 和 `private fun publishInteractionState(): Unit`，以 `surface.isAttached && mode == ContentWindowMode.INTERACTIVE_PANEL` 计算，只在 true/false 改变时通知。close 中成功 remove 后才清空 mode/desired；失败保留实际窗口占用。show/rebuild 的 finally 发布最终状态，不能在旧窗口成功移除后、新窗口 show 失败时仍保持“打开”。
- [ ] 分离 `mode`（持久设置）与 `temporarilyExpanded`。`setMode` 相同值直接返回；真正变化取消旧计时后按新模式重算。`setPresence(true, true)` 只请求临时探出；`setPresence(true, false)` 不覆盖 ACTIVE，也不抢占尚未到期的临时展开；`setPresence(false, ...)` detach。临时展开用 `resolveExpanded` 保留停靠边，默认 LOW 的初次 attach 仍 peek。
- [ ] 写/跑以下 RED 再实现 8 秒计时；`setPresence` 本身不存偏好，不逐帧持久化：

```kotlin
@Test fun repeated_mode_sync_does_not_cancel_temporary_expansion() {
    val f = PetMotionTestFixture()
    f.host.attach(PresenceMode.LOW_DISTURBANCE)
    f.host.setPresence(true, true)
    f.clock.advanceBy(240)
    assertEquals(328, f.host.currentPlacement!!.x)
    f.clock.advanceBy(7_000)
    f.host.setMode(PresenceMode.LOW_DISTURBANCE)
    f.host.setPresence(true, false)
    assertEquals(328, f.host.currentPlacement!!.x)
    f.clock.advanceBy(1_000)
    f.clock.advanceBy(240)
    assertEquals(360, f.host.currentPlacement!!.x)
}
```

- [ ] Host 内新增 `cancelMotionAndCollapse(): Unit`、`scheduleCollapseIfIdle(): Unit`、`settle(target: WindowPlacement, persist: Boolean, afterSettled: () -> Unit = {}): Unit`。每个计时用 generation；8 秒从完整展开完成或最后一次交互结束起算。开启 Panel 取消缩回计时；Panel 最后关闭才重计 8 秒。ACTIVE 不缩回。DOWN 取消吸附/计时，UP/CANCEL 结束交互；drag MOVE 不逐次排新缩回任务。取消后先安静停靠，再从当前允许状态恢复计时。

缩回的核心实现如下；字段类型明确为 `collapseTask: ScheduledFrame?`、`collapseGeneration: Long`、`interactionInProgress: Boolean`、`temporarilyExpanded: Boolean`、`suspending: Boolean`。取消方法递增 collapseGeneration、cancel 并清空 collapseTask，另调用位置插值器 cancel。`settle` 的 afterSettled 仅在本代运动完成时调用。

```kotlin
private fun scheduleCollapseIfIdle() {
    if (collapseTask != null || mode != PresenceMode.LOW_DISTURBANCE ||
        !temporarilyExpanded || interactionInProgress || panel.isInteractionOpen ||
        hideDepth > 0 || suspending || !desiredAttached || !pet.isAttached) return
    val generation = collapseGeneration
    collapseTask = scheduler.schedule(8_000) {
        if (generation != collapseGeneration) return@schedule
        collapseTask = null
        if (interactionInProgress || panel.isInteractionOpen || hideDepth > 0 ||
            suspending || !desiredAttached || !pet.isAttached) return@schedule
        temporarilyExpanded = false
        val current = placement ?: return@schedule
        val target = resolver.resolve(current.anchor, spriteSizePx,
            PresenceMode.LOW_DISTURBANCE, bounds.current())
        settle(target, persist = true)
    }
}
```

DOWN 的实现顺序是 cancel→interactionInProgress=true；`onDrag` 开始后还记录 `dragging: Boolean`。bounds 变化时，拖动用 clampDuringDrag，临时展开用 resolveExpanded，其他用当前 mode resolve。这样键盘出现不会在拖动中突然吸边。`onDragCancel` 清掉两个交互标记、取消旧回调，只有非 suspending/非 lease 隐藏且仍可见时才安静停靠，不持久化被取消的中间位置。
- [ ] 将以下四个 Review Focus 落成实际测试并逐个 RED/GREEN：

```kotlin
@Test fun panel_holds_expansion_and_close_starts_fresh_eight_seconds() {
    val f = PetMotionTestFixture()
    f.host.attach(PresenceMode.LOW_DISTURBANCE)
    f.host.setPresence(true, true)
    f.clock.advanceBy(240)
    f.panel.open()
    f.clock.advanceBy(20_000)
    assertEquals(328, f.host.currentPlacement!!.x)
    f.panel.close()
    f.clock.advanceBy(7_999)
    assertEquals(328, f.host.currentPlacement!!.x)
    f.clock.advanceBy(241)
    assertEquals(360, f.host.currentPlacement!!.x)
}

@Test fun bounds_change_invalidates_old_snap_and_uses_latest_drag_anchor() {
    val f = PetMotionTestFixture()
    f.host.attach(PresenceMode.ACTIVE)
    f.host.onInteractionStart()
    f.host.onDrag(30, 650)
    f.host.onDragEnd(30, 650)
    val old = f.clock.lastTask
    f.area = AvailableBounds(0, 24, 400, 400)
    f.host.onBoundsChanged()
    val current = f.host.currentPlacement
    old.deliverEvenIfCancelled()
    assertEquals(current, f.host.currentPlacement)
    assertTrue(f.host.currentPlacement!!.y + 64 <= 392)
}

@Test fun detach_invalidates_timer_and_does_not_resurrect_or_save() {
    val f = PetMotionTestFixture()
    f.host.attach(PresenceMode.ACTIVE)
    f.host.onDragEnd(30, 200)
    val old = f.clock.lastTask
    f.host.detach()
    old.deliverEvenIfCancelled()
    assertFalse(f.pet.isAttached)
    assertTrue(f.saved.isEmpty())
}

@Test fun screenshot_lease_cancels_motion_and_release_does_not_replay_it() {
    val f = PetMotionTestFixture()
    f.host.attach(PresenceMode.ACTIVE)
    f.host.onDragEnd(30, 200)
    val old = f.clock.lastTask
    val lease = f.host.acquire()
    assertFalse(f.pet.isVisible)
    old.deliverEvenIfCancelled()
    assertTrue(f.saved.isEmpty())
    lease.close()
    val current = f.host.currentPlacement
    old.deliverEvenIfCancelled()
    assertEquals(current, f.host.currentPlacement)
}
```

- [ ] 保留旧 nested lease、隐藏失败回滚、remove 失败保留 ownership、单独恢复异常测试。`onBoundsChanged` 在取消旧运动后以当前 placement/anchor 重算；不能拿拖动前 anchor。隐藏前取消 touch/运动/计时；释放使用最新模式和边界，detach 后不能重新排计时。同步 update 异常仍交现有结构化动作结果；异步帧异常 cancel 后仅调用一次 `onMotionFailure("window_update_failed")`，不得成为主线程未捕获异常，不丢窗口 ownership。
- [ ] 截图 acquire 的可见性切换前先置 suspending 并取消计时，再调用 surface 隐藏；防止隐藏触发 CANCEL 回调时又排新吸附。完成 acquire 后由 hideDepth 保持门禁；失败回滚只恢复最新允许状态。增加 `capture_hide_cancel_does_not_schedule_a_new_motion`，确认 lease 持有时 pendingCount 为零。
- [ ] 增加 `active_preference_survives_unexpanded_presence_action`、`touch_interrupts_snap_without_saving_old_target`、`cancel_ends_interaction_and_allows_new_drag`、`failed_update_cancels_remaining_frames`；跑 `com.jev.probe.pet.overlay.*`、`com.jev.probe.pet.capture.*`、`com.jev.probe.pet.integration.chat.*` 三组。
- [ ] 检查差分。`ReplyPanelController.kt`、`ReplyPanelParkIntegrationTest.kt` 已有旧改动，先对照执行起点的原始 diff：可干净分离本批 hunk 才选择性提交，不能 `git add` 整个脏文件。若 hunk 无法可靠分离，保留工作区改动并记录未提交，不制造掺杂提交。干净文件和可核验本批补丁中文提交：`统一皮崽临时展开与可取消吸边状态`。

## Task 4：真实窗口与健壮触摸接线

**Files:** 修改 `AndroidPetWindowSurface.kt`、`AndroidContentWindowSurface.kt`、`ChatCaptureComposition.kt`；新建 `AndroidPetTouchTest.kt`；保留 `AndroidOverlayLifecycleTest.kt` 的单窗口回归。

**Interfaces:**

- Consumes: Task 3 Host 的新交互方法、现有 `onDrag(Int, Int)`/`onDragEnd(Int, Int)`。
- Produces: Surface 新增 `var onInteractionStart: (() -> Unit)?`、`var onInteractionEnd: (() -> Unit)?`、`var onDragCancel: (() -> Unit)?`；布局函数签名不变。没有第二个窗口/服务或新的触摸容器。

- [ ] Robolectric/PAUSED、sdk 35 用 `ShadowSettings.setCanDrawOverlays(true)`，`WindowInspector.getGlobalWindowViews()` 找到本次新增 PetSpriteView；每个测试 finally remove。写 RED：

```kotlin
@Test fun pet_window_uses_absolute_coordinates_and_allows_edge_peek() {
    val p = AndroidPetWindowSurface.createLayoutParams(64, -24, 200)
    assertEquals(64, p.width)
    assertEquals(64, p.height)
    assertEquals(Gravity.TOP or Gravity.LEFT, p.gravity)
    assertEquals(0, p.fitInsetsTypes)
    assertTrue(p.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS != 0)
    assertTrue(p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE != 0)
    assertEquals(-24, p.x)
}
```

- [ ] `Invoke-PizaiGradle :app:testDebugUnitTest --tests 'com.jev.probe.pet.overlay.AndroidPetTouchTest'` 观察实际 RED。布局最小改动：两个窗口都用 TOP|LEFT 和 `setFitInsetsTypes(0)` 保持已有 bounds 的绝对屏幕坐标；仅 pet 加 `FLAG_LAYOUT_NO_LIMITS`，保留 NOT_FOCUSABLE/NOT_TOUCH_MODAL 和 64dp。内容面板不加此 flag，仍由现有 placeContent 限制在可用范围内。不改变微信受保护窗口或系统安全设置。
- [ ] 再写内容窗口坐标 RED，确认不是只修猫而把面板留在另一套 RTL/inset 坐标：

```kotlin
@Test fun content_coordinates_match_pet_but_stay_inside_bounds() {
    val p = AndroidContentWindowSurface.createLayoutParams(200, 100, 8, 32,
        ContentWindowMode.INTERACTIVE_PANEL, 0.92f)
    assertEquals(Gravity.TOP or Gravity.LEFT, p.gravity)
    assertEquals(0, p.fitInsetsTypes)
    assertEquals(0, p.flags and WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
    assertEquals(8, p.x)
    assertEquals(32, p.y)
}
```

- [ ] 添加测试工具 `dispatch(view: View, action: Int, x: Float, y: Float): Unit`，使用 `SystemClock.uptimeMillis()`；事件 dispatch 后 recycle。以下测试放在已定义的 Robolectric/PAUSED 测试类中：

```kotlin
private fun dispatch(view: View, action: Int, x: Float, y: Float) {
    val event = MotionEvent.obtain(0L, SystemClock.uptimeMillis(), action, x, y, 0)
    try { view.dispatchTouchEvent(event) } finally { event.recycle() }
}

@Test fun cancel_then_up_never_clicks_or_finishes_drag() {
    ShadowSettings.setCanDrawOverlays(true)
    val context: Context = RuntimeEnvironment.getApplication()
    val pet = AndroidPetWindowSurface(context, 64, 6)
    var taps = 0
    var dragEnds = 0
    var cancels = 0
    pet.onTap = { taps++ }
    pet.onDragEnd = { _, _ -> dragEnds++ }
    pet.onDragCancel = { cancels++ }
    pet.attach(WindowPlacement(8, 100, 64, 64, PetAnchor(40, 164)))
    try {
        val view = WindowInspector.getGlobalWindowViews().single { it is PetSpriteView }
        dispatch(view, MotionEvent.ACTION_DOWN, 20f, 20f)
        dispatch(view, MotionEvent.ACTION_MOVE, 50f, 30f)
        dispatch(view, MotionEvent.ACTION_CANCEL, 50f, 30f)
        dispatch(view, MotionEvent.ACTION_UP, 50f, 30f)
        assertEquals(0, taps)
        assertEquals(0, dragEnds)
        assertEquals(1, cancels)
    } finally { pet.remove() }
}
```

- [ ] 最小触摸状态：DOWN 记录 activePointerId、坐标和真实当前 params，通知 start 并排 500ms 长按；MOVE 必须 active pointer 存在且仅单指，超过现有 6dp 阈值才拖动；UP 仅活动序列可触发 dragEnd 或 performClick，再通知 end。CANCEL/第二指/活动指消失均清掉 pointer/长按任务，通知 cancel 一次，再来的 UP 不触发 click。长按回调用 gesture generation 检查活动序列和 attached/visible。新 DOWN 可以正常重新开始。

触摸取消的关键顺序是先清状态，再通知 host，防止回调重入。使用 Surface 的私有字段 `activePointerId = MotionEvent.INVALID_POINTER_ID`、`gestureGeneration = 0L`、`dragging = false`、`longPressed = false`、`longPress: Runnable? = null`：

```kotlin
private fun cancelTouch(notify: Boolean) {
    val wasActive = activePointerId != MotionEvent.INVALID_POINTER_ID
    activePointerId = MotionEvent.INVALID_POINTER_ID
    gestureGeneration++
    dragging = false
    longPressed = false
    longPress?.let(handler::removeCallbacks)
    longPress = null
    if (notify && wasActive) onDragCancel?.invoke()
}
```

在 listener 的 ACTION_POINTER_DOWN 分支调用 cancelTouch(true) 并消费事件；ACTION_UP 若 activePointerId 已无效，只消费，不触发 tap/end。`onInteractionEnd` 在正常 UP 的 finally 中调用，dragEnd 与 click 保持互斥。
- [ ] 原闭包状态收拢为 Surface 私有字段及 `cancelTouch(notify: Boolean): Unit`，由隐藏/remove 调用；成功移除才清理窗口 ownership，移除失败保持唯一窗口持有。不能靠 removeCallbacks 把正常 bounds watcher 一起破坏。
- [ ] 独立 RED/GREEN：`second_pointer_cancels_and_up_never_taps`、`new_down_after_cancel_can_drag`、`hidden_or_removed_window_never_long_presses`、`tap_and_long_press_do_not_drag`、`repeated_attach_before_first_layout_still_one_window`。注入例外的 host 回调时用 finally 清理本地手势，不能留下 activePointerId。
- [ ] composition `dp(48)` 注入 resolver，Handler调度 + uptimeMillis 注入 Host；DOWN/UP/CANCEL/drag 的回调按 Task 3 连接，`panel.onInteractionChanged = host::onPanelInteractionChanged`。shutdown 先使 host 不可恢复并 cancel，再解绑定所有新旧回调；保留 existing bounds watcher 对相同 bounds 的去重，不能每帧触发重吸附。
- [ ] 跑 `AndroidPetTouchTest`、`AndroidOverlayLifecycleTest`、`PetOverlayMotionTest` 和 `ReplyPanelParkIntegrationTest`。静态 flags 通过仍不是 OEM 实际位置通过。
- [ ] 差分/选择性暂存/中文提交：`接入皮崽窗口吸边与可取消单指拖动`。composition 若上任务已改，不夹带聊天行为重写。

## Task 5：集成门禁、候选 APK 与设备验收清单

**Files:** 新建 `docs/pizai-motion-docking-acceptance.md`；没有额外测试脚本、临时检测 service 或新 APK 身份。

**Interfaces:** 消费上述所有实现及现有 debug 产物；输出明确区分机器通过/设备未验的验收文档和候选 APK，不自动安装或推送。

- [ ] 运行完整门禁并记录命令、时间和实际测试数量：

```powershell
Invoke-PizaiGradle :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin
git diff --check
git diff --stat
git status --short
```

- [ ] 核对未修改 OCR/模型协议/Keystore/Room schema/无障碍身份；保留保存配置、候选上下文与截图隐藏测试。不能把“编译 AndroidTest”记为真机测试。
- [ ] 对候选 `app-debug.apk` 用现有 SDK `aapt dump badging` 和 `apksigner verify --print-certs` 确认 package `com.jev.probe`、version/SDK、非 probe 入口、与回滚包签名一致；`Get-FileHash -Algorithm SHA256` 记录 hash。正常 `Copy-Item -LiteralPath` 复制为 `JevAssistant-1.3-motion-a.apk`，先检查目标不存在；不覆盖 `JevAssistant-1.3-unread-feedback.apk`。不更改数据库，所以没有新 schema 的回滚障碍。

```powershell
& 'D:\Codex\android-toolchain\sdk\build-tools\35.0.0\aapt.exe' dump badging 'app/build/outputs/apk/debug/app-debug.apk'
& 'D:\Codex\android-toolchain\jdk-extracted\jdk-17.0.20.1+1\bin\java.exe' -jar `
    'D:\Codex\android-toolchain\sdk\build-tools\35.0.0\lib\apksigner.jar' `
    verify --print-certs 'app/build/outputs/apk/debug/app-debug.apk'
& 'D:\Codex\android-toolchain\jdk-extracted\jdk-17.0.20.1+1\bin\java.exe' -jar `
    'D:\Codex\android-toolchain\sdk\build-tools\35.0.0\lib\apksigner.jar' `
    verify --print-certs 'apk/pizai-motion-a/JevAssistant-1.3-unread-feedback.apk'
if (Test-Path -LiteralPath 'apk/pizai-motion-a/JevAssistant-1.3-motion-a.apk') {
    throw 'Candidate path already exists; inspect it before choosing another versioned path'
}
Copy-Item -LiteralPath 'app/build/outputs/apk/debug/app-debug.apk' `
    -Destination 'apk/pizai-motion-a/JevAssistant-1.3-motion-a.apk'
Get-FileHash -LiteralPath 'apk/pizai-motion-a/JevAssistant-1.3-motion-a.apk' -Algorithm SHA256
```
- [ ] 写文档，机器项只有实际通过才勾选。设备项初始保持未验：左右 peek 的实际可见宽度与点击区域、拖动取消、ACTIVE 中间停留/近边吸附、LOW 探出与 8 秒缩回、面板打开不缩回、输入法/旋转/锁屏/截图lease、一只猫、专用微信聊天分析/候选操作、至少 30 分钟稳定性。桌面当前仍按旧策略隐藏，本批不能声称桌面漫步已完成。
- [ ] 经授权安装后，用系统 WindowManager 坐标与 View 的实际屏幕位置核对 peek；截图只限用户授权的不含隐私的测试画面，不截图微信正文。若 OEM 实际布局不符，先诊断再修，不能扩大透明触摸区、关闭保护或隐瞒限制。
- [ ] 清理本批自己产生的无保留价值中间产物，保留长期回归测试、有效候选 APK 和回滚 APK；不删除来源不明或旧检测证据。
- [ ] 新上下文整支审查目标、diff 和机器证据；主 agent 逐条处理，再跑受影响门禁。若未获执行/设备授权，停止在相应门槛，不自行推进。
- [ ] 文档中文提交：`记录皮崽拖动吸边验证与设备验收边界`；最终交付分别列已实现、机器验证、真机验证、下一批自然动作/走动与猫叫。

## 回滚与后续批次

当前回滚 APK：`apk/pizai-motion-a/JevAssistant-1.3-unread-feedback.apk`，SHA-256 `B0ED2AC81E8EBC076409F3B5AB2BB506961DE8C3F7BD68522B28A8D862F77B50`。构建目录的额外副本被重建清理后，经用户授权只读复制手机旧安装包恢复，摘要与历史一致；交付目录现独立于 Gradle 输出。保留数据且签名匹配才考虑覆盖恢复；安装必须另获授权。本批不会迁移数据库，不用卸载清数据回滚，但本轮没有实测回滚。

批次 B 完成桌面/聊天安全活动范围、真正左右行走帧、起停转身和闲置小动作；批次 C 完成本地自然猫叫及静音/冷却/预算/试听。它们需各自计划和资源验收，本批不预留空类、闲置设置或占位资源。

## 计划自审记录

- 覆盖：§4.1 → Tasks 1–4；§7 的位置单出口/取消/lease → Tasks 2–4；§8 的相关 TDD/回归/设备边界 → Tasks 1–5；§9 交付回滚 → Task 5。§4.2/§5/§6 保留到独立 B/C 计划，不宣称完成。
- Review Focus 五项已指定责任任务和测试；设备物理位置单独列证据，不由 fake 自证。
- 新接口签名在相邻任务一致；所有新增工具函数/夹具均指定文件、类型和责任；无新增框架、数据库或依赖。
- 两个既有脏文件的提交例外已明确，不掺入先前修复；当前环境失败记录为门禁阻塞，未写测试通过。
- 2026-10-09 用户已选择 Native 执行；Tasks 1–5 已完成并逐项测试/提交。新上下文整支独立审查的 5 项 Important 已一轮 TDD 修复，最终六变体 4854/4854 通过、Lint 0 Error/20 Warning、APK 构建及 AndroidTest 编译通过。只读恢复旧安装包已授权完成，覆盖安装/设备验收未获本轮授权，仍保持未验。全部证据和 12 项实施裁定见 `docs/pizai-motion-docking-acceptance.md`；B/C 未取消、未计为完成。

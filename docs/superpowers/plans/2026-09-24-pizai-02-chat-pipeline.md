# 皮崽 02：聊天捕获与分析链路拆分 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 把 `ChatCaptureService` 缩减为 Android 生命周期与 API 入口，用可测试的快照管线、OCR 协调器、分析协调器和输入填写器消除旧结果覆盖新会话的竞态，同时保持现有聊天分析、候选回复、复制与“只填入不发送”行为。

**Architecture:** `AccessibilityEventSource` 只把平台事件转换为捕获决策，适配器遍历节点后交给单线程 `ChatSnapshotPipeline`。每个有效快照获得不透明 `conversationId` 和单调 `generationId`；`ConversationAnalysisCoordinator` 再为每次分析分配 `requestId`，取消可取消旧任务，并在主线程提交前复核三元 token。OCR 与截图使用 suspend API 和幂等 `OverlayVisibilityLease`；填写器的端口根本不暴露发送动作。

**Tech Stack:** Kotlin 1.9.24、Android SDK 35（minSdk 30）、Kotlin Coroutines Android/Test 1.8.1、JUnit 4.13.2、AndroidX Test、ML Kit Chinese OCR 16.0.1、现有 Android Views/WindowManager。

**Spec:** `docs/superpowers/specs/2026-09-23-pizai-pet-runtime-design.md`

> **执行状态（2026-10-08）：** `[x]` 表示实现和 JVM/编译门禁已有证据；`[ ]` 保留给 D10/D11 的真机窗口、输入、截图或真实网络验收。AndroidTest 已编译/打包，但未在设备执行。

**导航契约：** 从当前 root 读取 `WindowIdentity(packageName: String, windowId: Int?)`；`windowEpoch: Long` 是唯一的导航代次，仅在前台窗口身份改变，或确认非聊天、拒绝、禁用、占位标题时递增。重复内容事件不增加 epoch。扫描期间标记 `capturePending`，旧分析更新先暂存，避免转场中闪现；一个 conflated capture channel 串行处理并只保留最新待扫描信号。`AnalysisToken(conversationId, generationId, requestId)` 只标识一次模型请求。OCR 与填入携带来源窗口和同一 `windowEpoch`，显示或修改节点前复核当前窗口；Android windowId 可为 null，此时仍用包名和 epoch 门禁。短暂/未知标题不得继承上一聊天确认的联系人身份。

## Global Constraints

- 必须先完成计划 01 的 JVM 测试基线；兼容探针真机结论可以等待，但本计划不改正式无障碍服务类名。
- 网络、知识库读取、OCR、节点树遍历和等待不得阻塞 Android 主线程；View、Toast 和 WindowManager 只在主线程更新。
- 任何新快照都必须在 debounce 之前调用 `advanceTo`，使正在返回的旧判断和旧回复立即失效，包括“新快照不触发自动分析”的情况。
- 离开聊天、未知/自家页面、禁用、拒绝名单、树为空等待 OCR 时，统一使旧分析失效并取消 debounce；OCR 在窗口身份/epoch 改变时取消。新窗口扫描期间不提交旧 UI 更新。
- UI 只消费当前 `conversationId + generationId + requestId`的更新；只检查其中一个 ID 不合格。
- 用户点击候选后的填入必须携带产生候选的 `AnalysisToken` 与 `WindowIdentity/windowEpoch`，每次节点修改前再次核对；失效时不修改任何聊天输入框。
- 判断与候选回复在同一代次内并行，但失败必须是结构化 `AnalysisFailure`，不把失败文案加回模型历史，不复用上一轮结果。
- 同一请求的回复若先于判断完成，只在该请求内暂存；判断成功后按判断→回复顺序提交，判断失败则丢弃暂存回复。
- 填写路径只能对可编辑节点使用 `ACTION_CLICK`、`ACTION_SET_TEXT` 和 `ACTION_PASTE`；不定义、查找或调用发送按钮动作。
- 截图前通过 `OverlayVisibilityLeaseFactory.acquire()` 获取租约；成功、失败、超时、取消和平台抛异常都必须在 `finally` 中幂等 `close()`，截图层不得依赖 `PetOverlayHost`。
- 日志只记录 `stage`、`requestId`、`conversationId`、`generationId`、`durationMs`、`result`、`failureReason`、包名和计数；不记录聊天正文、会话标题、候选回复或 Key。
- 旧 `JudgeClient` 的原始 `e.message` 日志必须在本计划改为状态/异常类别；`HttpJson` 响应体不得进入新 UI 或日志。同步 HTTP 用现有客户端，限制同时在途旧请求并在发请求前复核 token。
- 新链路通过定向、全量和必要真机回归后，在同一任务中删除 `ChatCaptureService` 的旧字段/旧私有方法，不保留两套分析或 OCR 路径。
- 不在本计划删除 `OverlayController`、`JevClient`、`KeepAliveService` 或改动存储格式；它们的去留分别属于后续计划。

## Review Focus

- A 代次的网络请求在取消后仍返回，B 代次已显示时，A 是否完全无法提交判断、回复、失败或 Finished；Task 2 用 `NonCancellable` fake 固定该路径。
- A 分析期间切到未知/自家/非聊天窗口或关闭开关，甚至 B 的节点扫描尚未完成时，A 的任何 UI 更新是否被拒绝；Task 7 覆盖。
- A 候选被点选后切到 B，或一次填入的两个 delay 之间切到 B，B 的输入框是否完全不被改写；Task 5 与 Task 7 覆盖。
- 同一快照手动连点两次分析产生两个 `requestId` 时，第一请求的迟到更新是否被丢弃；Task 2 单独测试同 generation 不同 request。
- 回复先于判断返回时，候选是否最终显示在同一请求下；Task 2 覆盖。
- 截图超时后平台又迟到成功回调时，Bitmap/HardwareBuffer 是否释放且 overlay 只恢复一次；Task 3 覆盖 timeout + late callback。
- OCR A 正在识别时提交 B/C 两个新请求，或切到别的窗口，是否只保留仍属于当前窗口的 C；Task 4 覆盖 latest-wins、总超时与失败重试。
- `ACTION_SET_TEXT` 报成功但回读不一致、PASTE 报成功但无法回读或节点在等待期间消失时，是否最终只填入或复制而永不发送；Task 5 覆盖三条回退路径。

---

### Task 1: 建立快照 envelope 与单调代次

**Files:**
- Modify: `app/build.gradle.kts`
- Create: `app/src/main/java/com/jev/probe/capture/pipeline/ChatSnapshotEnvelope.kt`
- Create: `app/src/main/java/com/jev/probe/capture/pipeline/ConversationTitleStabilizer.kt`
- Create: `app/src/main/java/com/jev/probe/capture/pipeline/ChatSnapshotPipeline.kt`
- Create: `app/src/main/java/com/jev/probe/capture/ocr/OcrRequestSignature.kt`
- Create: `app/src/test/java/com/jev/probe/pet/capture/pipeline/ChatSnapshotPipelineTest.kt`
- Create: `app/src/test/java/com/jev/probe/pet/capture/ocr/OcrRequestSignatureTest.kt`

**Interfaces:**
- Consumes: `ChatSnapshotFingerprint.of(snapshot)` from plan 01。
- Produces: `WindowIdentity`、`ChatSnapshotEnvelope`、`ChatSnapshotDecision` 与 `ChatSnapshotPipeline.observe(window, windowEpoch, rawSnapshot)`。

- [x] **Step 1: 加入 coroutines 与虚拟时间测试依赖**

```kotlin
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}
```

Run: `./gradlew.bat :app:dependencies --configuration debugRuntimeClasspath`

Expected: dependency tree 中只有一个 Kotlin Coroutines 1.8.1 版本，无版本冲突。

- [x] **Step 2: 先写快照代次失败测试**

```kotlin
class ChatSnapshotPipelineTest {
    private val ids = ArrayDeque(listOf("conversation-1", "conversation-2"))
    private val pipeline = ChatSnapshotPipeline { ids.removeFirst() }

    @Test fun changed_messages_keep_conversation_and_advance_generation() {
        val first = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 1, snapshot("小王", "甲")).accepted()
        val second = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 1, snapshot("小王", "乙")).accepted()

        assertEquals("conversation-1", first.conversationId)
        assertEquals(first.conversationId, second.conversationId)
        assertEquals(first.generationId + 1, second.generationId)
    }

    @Test fun same_messages_in_another_title_are_not_deduplicated() {
        val first = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 1, snapshot("小王", "相同")).accepted()
        val second = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 2, snapshot("小李", "相同")).accepted()
        assertNotEquals(first.conversationId, second.conversationId)
        assertTrue(second.generationId > first.generationId)
    }

    @Test fun exact_repeat_returns_duplicate_without_new_generation() {
        val first = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 1, snapshot("小王", "甲")).accepted()
        val duplicate = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 1, snapshot("小王", "甲")) as ChatSnapshotDecision.Duplicate
        assertEquals(first, duplicate.envelope)
    }

    @Test fun transient_title_after_navigation_cannot_reuse_old_contact() {
        pipeline.observe(WindowIdentity("com.tencent.mm", 7), 1, snapshot("小王", "甲"))
        val next = pipeline.observe(WindowIdentity("com.tencent.mm", 7), 2, snapshot("连接中…", "乙"))
        assertTrue(next is ChatSnapshotDecision.UnconfirmedTitle)
    }

    private fun snapshot(title: String, text: String) =
        ChatSnapshot(title, listOf(Msg("other", text)))

    private fun ChatSnapshotDecision.accepted(): ChatSnapshotEnvelope =
        (this as ChatSnapshotDecision.Accepted).envelope
}
```

Run: `./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.capture.pipeline.ChatSnapshotPipelineTest"`

Expected: FAIL with unresolved pipeline/envelope types.

- [x] **Step 3: 定义快照公共契约**

```kotlin
data class WindowIdentity(val packageName: String, val windowId: Int?)

data class ChatSnapshotEnvelope(
    val conversationId: String,
    val generationId: Long,
    val packageName: String,
    val snapshot: ChatSnapshot,
    val windowId: Int?,
    val windowEpoch: Long
) {
    val windowIdentity: WindowIdentity get() = WindowIdentity(packageName, windowId)
}

sealed interface ChatSnapshotDecision {
    data class Accepted(val envelope: ChatSnapshotEnvelope) : ChatSnapshotDecision
    data class Duplicate(val envelope: ChatSnapshotEnvelope) : ChatSnapshotDecision
    data class NeedsOcr(
        val window: WindowIdentity,
        val windowEpoch: Long,
        val snapshot: ChatSnapshot,
        val signature: String
    ) : ChatSnapshotDecision
    data class UnconfirmedTitle(val window: WindowIdentity, val windowEpoch: Long) : ChatSnapshotDecision
}

fun interface ConversationIdSource {
    fun next(): String
}
```

`ChatSnapshotPipeline` 的不变式：

1. `observe(window: WindowIdentity, windowEpoch: Long, rawSnapshot: ChatSnapshot)` 先用 `ConversationTitleStabilizer` 处理短暂标题。明确的“连接中/Loading/Syncing”等占位标题返回 `UnconfirmedTitle`；可以显示 idle，但不得沿用上一聊天标题进行分析、OCR 联系人匹配或知识库写入。空/null 标题保持匿名会话并允许用户手动 OCR/分析，知识库不得按上一个联系人匹配。
2. `messages.isEmpty()` 返回 `NeedsOcr`，不提前增加 generation。
3. 去重键为 `packageName + windowEpoch + title + ChatSnapshotFingerprint`，不再只用消息文本；同一确认会话的重复 content event 不增加 windowEpoch。
4. 标题、包名或 windowEpoch 改变时获取新 `conversationId`；同会话消息改变时保留 conversation ID。
5. 每个 `Accepted` 使全局 service-lifetime `generationId` 严格递增，永不因切换包而归零。

- [x] **Step 4: 锁定 OCR 请求签名**

```kotlin
object OcrRequestSignature {
    fun of(packageName: String, title: String?, rects: List<BubbleRect>): String =
        if (rects.isEmpty()) "$packageName|${title.orEmpty()}" else
            "$packageName|${title.orEmpty()}|" + rects.joinToString(";") {
                val r = it.rect
                "${r.left},${r.top},${r.right},${r.bottom},${it.side}"
            }
}
```

`OcrRequestSignatureTest` 覆盖空 rect、rect 顺序、side、位置及跨包同标题/rect，确认 rect 路径也包括包名以免成功去重吞掉另一个 App 的截图。原实现遗漏包名是本次明确修复的兼容缺陷。

- [x] **Step 5: 运行定向测试并提交**

Run: `./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.capture.pipeline.*" --tests "com.jev.probe.pet.capture.ocr.OcrRequestSignatureTest"`

Expected: PASS。

```powershell
git add app/build.gradle.kts app/src/main/java/com/jev/probe/capture/pipeline app/src/main/java/com/jev/probe/capture/ocr/OcrRequestSignature.kt app/src/test/java/com/jev/probe/pet/capture
git commit -m "重构: 建立聊天快照与代次契约"
```

### Task 2: 实现防旧结果覆盖的分析协调器

**Files:**
- Create: `app/src/main/java/com/jev/probe/capture/pipeline/AnalysisContracts.kt`
- Create: `app/src/main/java/com/jev/probe/capture/pipeline/ConversationAnalysisCoordinator.kt`
- Create: `app/src/main/java/com/jev/probe/capture/pipeline/JevConversationAnalysisGateway.kt`
- Create: `app/src/main/java/com/jev/probe/capture/pipeline/KbAnalysisContextProvider.kt`
- Create: `app/src/main/java/com/jev/probe/capture/pipeline/ChatPipelineObserver.kt`
- Modify: `app/src/main/java/com/jev/probe/jev/JudgeClient.kt`
- Create: `app/src/test/java/com/jev/probe/pet/capture/pipeline/ConversationAnalysisCoordinatorTest.kt`
- Create: `app/src/test/java/com/jev/probe/pet/capture/pipeline/AnalysisThreadBoundaryTest.kt`
- Create: `app/src/test/java/com/jev/probe/pet/capture/pipeline/AnalysisFailureSafetyTest.kt`

**Interfaces:**
- Consumes: `ChatSnapshotEnvelope`、现有 `JevClient`、`ContextBuilder`、`ChatContext`。
- Produces: `AnalysisToken`、`AnalysisRequest`、`AnalysisUpdate`、`ConversationAnalysisCoordinator.advanceTo/analyze/invalidate/isCurrent`。

- [x] **Step 1: 先写跨代次迟到结果失败测试**

```kotlin
@Test fun non_cancellable_old_result_cannot_commit_after_new_generation() = runTest {
    val updates = mutableListOf<AnalysisUpdate>()
    val gateway = FakeGateway(
        onJudge = { request ->
            if (request.envelope.generationId == 1L) withContext(NonCancellable) { delay(1_000) }
            judgment("g${request.envelope.generationId}")
        },
        onReplies = { request ->
            if (request.envelope.generationId == 1L) withContext(NonCancellable) { delay(1_000) }
            emptyList()
        }
    )
    val coordinator = coordinator(gateway, updates::add)
    val first = envelope("conversation-1", 1)
    val second = envelope("conversation-2", 2)

    coordinator.advanceTo(first)
    coordinator.analyze(first, "friend")
    runCurrent()
    coordinator.advanceTo(second)
    coordinator.analyze(second, "friend")
    advanceUntilIdle()

    assertTrue(updates.filterIsInstance<AnalysisUpdate.JudgmentReady>()
        .all { it.request.token.generationId == 2L })
    assertTrue(updates.none {
        it.request.token.generationId == 1L &&
            (it is AnalysisUpdate.JudgmentReady || it is AnalysisUpdate.RepliesReady ||
                it is AnalysisUpdate.Failed || it is AnalysisUpdate.Finished)
    })
}
```

Run: `./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.capture.pipeline.ConversationAnalysisCoordinatorTest.non_cancellable_old_result_cannot_commit_after_new_generation"`

Expected: FAIL with unresolved coordinator/contracts.

- [x] **Step 2: 冻结分析跨计划公共类型**

```kotlin
data class AnalysisToken(
    val conversationId: String,
    val generationId: Long,
    val requestId: String
)

data class AnalysisRequest(
    val token: AnalysisToken,
    val envelope: ChatSnapshotEnvelope,
    val relationship: String
)

enum class AnalysisStage { JUDGMENT, REPLIES }

data class AnalysisFailure(
    val stage: AnalysisStage,
    val userMessage: String,
    val failureReason: String,
    val retryable: Boolean
)

sealed interface AnalysisUpdate {
    val request: AnalysisRequest
    data class Started(override val request: AnalysisRequest) : AnalysisUpdate
    data class ContextReady(
        override val request: AnalysisRequest,
        val noteCount: Int,
        val historyCount: Int,
        val degraded: Boolean
    ) : AnalysisUpdate
    data class JudgmentReady(
        override val request: AnalysisRequest,
        val analysis: Analysis
    ) : AnalysisUpdate
    data class RepliesReady(
        override val request: AnalysisRequest,
        val replies: List<RankedReply>
    ) : AnalysisUpdate
    data class Failed(
        override val request: AnalysisRequest,
        val failure: AnalysisFailure
    ) : AnalysisUpdate
    data class Finished(override val request: AnalysisRequest) : AnalysisUpdate
}

fun interface RequestIdSource { fun next(): String }

interface ConversationAnalysisGateway {
    suspend fun judge(request: AnalysisRequest, context: ChatContext?): Analysis
    suspend fun draftAndRank(request: AnalysisRequest, context: ChatContext?): List<RankedReply>
}

fun interface AnalysisContextProvider {
    suspend fun build(envelope: ChatSnapshotEnvelope): ChatContext?
}

interface ChatPipelineObserver {
    fun onSnapshot(envelope: ChatSnapshotEnvelope) = Unit
    fun onAnalysis(update: AnalysisUpdate) = Unit

    data object None : ChatPipelineObserver
}
```

`Analysis` 中 `error != null` 在 gateway 边界转为 `AnalysisFailure(JUDGMENT, ...)`，不将带 error 的 `Analysis` 伪装成 `JudgmentReady`。`failureReason` 仅取异常类简名或内部枚举，`userMessage` 不包含 URL、供应商、堆栈或响应原文。

先写 `AnalysisFailureSafetyTest` RED：fake `Analysis.error="Bearer secret-123\n聊天原文"` 和抛出包含同样文本的异常，断言 `Failed.userMessage`、`failureReason` 与可记录诊断字符串均不包含 `secret-123`/`聊天原文`，只出现固定的用户提示与内部枚举。最小实现将旧 `JudgeClient` 的 `Log.w(TAG, "judge failed: ${e.message}")` 改为异常类别及 HTTP 状态；不得把 `ApiException.snippet` 带入日志。

- [x] **Step 3: 实现三元 token 提交门禁**

`ConversationAnalysisCoordinator` 公共 API 固定为：

```kotlin
fun advanceTo(envelope: ChatSnapshotEnvelope)
fun analyze(envelope: ChatSnapshotEnvelope, relationship: String): AnalysisToken?
fun invalidate() // clear current envelope/token and cancel active job
fun isCurrent(token: AnalysisToken): Boolean
fun cancel() // alias only for service teardown; do not maintain a second state
```

`advanceTo`、`analyze`、`invalidate`、`isCurrent` 使用 `@MainThread` 约束，service 和测试都只在 `mainDispatcher` 调用，使 current/active token 变更串行。`advanceTo` 在 `(conversationId, generationId)` 改变时立即 cancel 当前 job、清空 active request 并更新 current generation。`invalidate` 将 current 置空且取消当前 job，供所有离开/禁用/拒绝状态使用。`analyze` 仅接受当前 envelope，失效请求返回 null 且不调 gateway；有效时每次调用生成新 `requestId`，即使 envelope 相同也取消上一手动请求。每次回调统一通过：

```kotlin
private suspend fun emitIfCurrent(update: AnalysisUpdate) = withContext(mainDispatcher) {
    if (activeToken == update.request.token &&
        currentConversationId == update.request.token.conversationId &&
        currentGenerationId == update.request.token.generationId
    ) observer.onAnalysis(update)
}
```

`AnalysisUpdate.RepliesReady` 若比 `JudgmentReady` 先完成，先放在当前 request 的一个局部 pending slot，不通知 UI；判断成功后按 JudgmentReady→RepliesReady 提交；判断失败时丢弃 pending。`Finished` 必须在两路完成且可见更新处理完后只发一次。RED 测试用两只可控 `CompletableDeferred` 倒序完成，断言完整更新顺序；再让判断失败，断言回复不显示且仅有一个 `Failed(JUDGMENT)`。

`Finished` 仅表示工作结束，不能清掉用于候选点击的当前 `activeToken`；`isCurrent(token)` 在 Finished 后仍为 true，直到下一次 `analyze`、`advanceTo` 新代次或 `invalidate`。RED：候选生成完成后点击可填入；随后切会话同 token 立即失效。

上下文构建失败时发 `ContextReady(..., 0, 0, degraded=true)` 后继续两路模型请求；日志记 `failureReason`，不向模型注入失败文案。

- [x] **Step 4: 让旧同步客户端在 IO dispatcher 中执行**

`JevConversationAnalysisGateway` 和 `KbAnalysisContextProvider` 都显式接收 `ioDispatcher: CoroutineDispatcher`，所有 `JevClient` 和 `ContextBuilder` 调用都包在 `withContext(ioDispatcher)` 内。`AnalysisThreadBoundaryTest` 使用命名为 `test-io` 的单线程 executor，断言 gateway/context 在 `test-io` 执行，observer 在 `test-main` 执行，并在 `finally` 中 close 两个 dispatcher。

`ChatCaptureComposition` 传入一个共享的 `Dispatchers.IO.limitedParallelism(4)` 供旧同步 HTTP；最多四个网络调用同时占用 IO 执行线程。开始每次 `judge/draftAndRank` 前复核 `isCurrent(token)`；取消后迟到的同步结果仍由三元门禁丢弃。不要另写 HTTP 客户端。`AnalysisThreadBoundaryTest` 加 RED：用可控阻塞 fake 连续切换多次，断言同时在途调用不超过 4、当前窗口的 UI 不接收旧结果；真实 `HttpURLConnection` 不能保证立刻中断，在验收说明中明确这一点。

- [x] **Step 5: 补齐同 generation 不同 request 和单路失败测试**

`ConversationAnalysisCoordinatorTest` 还必须断言：

- 同 envelope 连续 `analyze` 获得不同 request ID，第一请求只允许已经提交的 `Started`，后续迟到更新全部丢弃。
- judgment 失败不取消 replies，replies 失败不删掉已提交 judgment，但每路只产生一个结构化 `Failed`。
- 无论成功或失败，当前请求恰好一个 `Finished`；失效请求不发 Finished。
- `cancel()` 后所有更新停止，不向 observer 传异常或取消文案。
- `invalidate()` 后同一 envelope 的 `analyze` 被拒绝；切非聊天页/禁用后，不再提交任何旧更新。
- 回复先于判断不丢失；判断失败后先到的回复不进入 overlay。

- [x] **Step 6: 运行竞态测试 50 次**

Run:

```powershell
1..50 | ForEach-Object {
  ./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.capture.pipeline.ConversationAnalysisCoordinatorTest" --quiet
  if ($LASTEXITCODE -ne 0) { throw "race test failed at run $_" }
}
```

Expected: 50 次全部 PASS，无 flaky timeout。

- [x] **Step 7: 提交**

```powershell
git add app/src/main/java/com/jev/probe/capture/pipeline app/src/main/java/com/jev/probe/jev/JudgeClient.kt app/src/test/java/com/jev/probe/pet/capture/pipeline
git commit -m "功能: 用会话代次隔离分析结果"
```

### Task 3: 用幂等租约重构截图边界

**Files:**
- Create: `app/src/main/java/com/jev/probe/capture/ocr/OverlayVisibilityLease.kt`
- Create: `app/src/main/java/com/jev/probe/capture/ocr/ScreenshotDriver.kt`
- Create: `app/src/main/java/com/jev/probe/capture/ocr/AccessibilityScreenshotDriver.kt`
- Modify: `app/src/main/java/com/jev/probe/capture/ocr/ScreenCapture.kt`
- Create: `app/src/test/java/com/jev/probe/pet/capture/ocr/ScreenCaptureTest.kt`
- Create: `app/src/androidTest/java/com/jev/probe/pet/capture/ocr/AccessibilityScreenshotDriverTest.kt`

**Interfaces:**
- Consumes: `AccessibilityService.takeScreenshot()` / `takeScreenshotOfWindow()`。
- Produces: `suspend ScreenCapture.capture(): ScreenshotResult` 和与任何 overlay 实现解耦的租约契约。

- [x] **Step 1: 先写成功、失败、超时的租约失败测试**

```kotlin
@Test fun closes_visibility_lease_once_on_timeout_and_late_result() = runTest {
    val lease = CountingLease()
    val driver = ControllableScreenshotDriver()
    val capture = ScreenCapture(
        driver = driver,
        leaseFactory = OverlayVisibilityLeaseFactory { lease },
        clock = FakeMonotonicClock(),
        hideSettleMs = 120,
        timeoutMs = 3_000
    )

    val deferred = async { capture.capture() }
    advanceTimeBy(3_121)
    assertTrue(deferred.await() is ScreenshotResult.Failed)
    driver.completeLate(ScreenshotResult.Failed(1, "ignored late result"))
    assertEquals(1, lease.closeCount)
}
```

Run: `./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.capture.ocr.ScreenCaptureTest"`

Expected: FAIL with unresolved lease/driver/result types.

同文件先加 RED：`cancel_after_bitmap_copy_recycles_once()`、`duplicate_platform_callback_closes_each_delivered_buffer_without_second_result()`；Android contract test 通过可控 callback adapter 构造 `HardwareBuffer`，分别断言取消前成功、取消后迟到成功及平台同步抛异常时 buffer 关闭、软件 bitmap 归属和 lease 恢复次数。

- [x] **Step 2: 冻结 overlay 隐藏公共边界**

```kotlin
fun interface OverlayVisibilityLease : AutoCloseable {
    override fun close()
}

fun interface OverlayVisibilityLeaseFactory {
    fun acquire(): OverlayVisibilityLease
}

internal class IdempotentOverlayVisibilityLease(
    private val delegate: OverlayVisibilityLease
) : OverlayVisibilityLease {
    private val closed = AtomicBoolean(false)
    override fun close() {
        if (closed.compareAndSet(false, true)) delegate.close()
    }
}
```

后续新 `PetOverlayHost` 只提供 factory adapter；`ScreenCapture`、`OcrCaptureCoordinator` 与本计划的测试均不 import 宠物 UI 类。

- [x] **Step 3: 将平台 API 与截图策略分开**

```kotlin
sealed interface ScreenshotResult {
    data class Ok(
        val bitmap: Bitmap,
        val scaleX: Float,
        val scaleY: Float,
        val originX: Int,
        val originY: Int
    ) : ScreenshotResult
    data class Failed(val code: Int, val humanMessage: String) : ScreenshotResult
}

fun interface ScreenshotDriver {
    suspend fun capture(): ScreenshotResult
}

fun interface MonotonicClock {
    fun elapsedRealtime(): Long
}
```

`AccessibilityScreenshotDriver` 保留 API 34 窗口截图、全屏回退、HardwareBuffer 关闭、ARGB_8888 拷贝和坐标缩放计算。使用 `suspendCancellableCoroutine`，对每个 callback 的 `HardwareBuffer` 用 `try/finally` 关闭；若已复制出软件 `Bitmap` 但 continuation 在接收前取消，则取消回收处理释放该 bitmap。迟到/重复 callback 只释放本次 callback 的资源，不第二次恢复 continuation；成功移交后由 Task 4 worker 唯一负责 `bitmap.recycle()`。

- [x] **Step 4: 用 `try/finally` 保证所有结束路径恢复 overlay**

`ScreenCapture.capture()` 在 `Mutex` 中串行单次截图与节流，队列仅由 Task 4 OCR coordinator 管；保留 1s 最小间隔与 1/2/4…30s 失败退避，核心结构固定为：

```kotlin
val lease = IdempotentOverlayVisibilityLease(leaseFactory.acquire())
return try {
    delay(hideSettleMs)
    withTimeout(timeoutMs) { driver.capture() }
} catch (_: TimeoutCancellationException) {
    ScreenshotResult.Failed(CODE_TIMEOUT, humanMessage(CODE_TIMEOUT))
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Throwable) {
    ScreenshotResult.Failed(CODE_INTERNAL, "截图失败")
} finally {
    lease.close()
}
```

`leaseFactory.acquire()`、overlay hide/restore 和 `driver.capture()` 均在主 dispatcher；若 `acquire()` 隐藏 overlay 后自身抛异常，factory adapter 必须在内部恢复。通过独立私有方法在 return 前更新 fail streak，不把原异常 message 显示给用户。

- [x] **Step 5: 补平台资源释放 instrumentation test**

`AccessibilityScreenshotDriverTest` 使用可控 fake callback adapter 验证正常成功、复制后取消、取消后迟到、重复回调和同步抛异常：每个到达的 HardwareBuffer 各关闭一次；软件 bitmap 无人接收时 recycle 一次，成功移交后只由 worker 回收；lease 每次 acquire 对应一次 restore。该测试不要求真实屏幕内容。

- [ ] **Step 6: 运行测试并提交**

  状态：JVM 测试与 AndroidTest 编译已通过；真实 `HardwareBuffer`/回调设备执行属于 D10，`NOT_RUN_DEVICE_REQUIRED`。

Run:

```powershell
./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.capture.ocr.ScreenCaptureTest"
./gradlew.bat :app:connectedDebugAndroidTest
```

Expected: JVM 契约测试 PASS；有设备时 instrumentation PASS，无设备时标记平台资源释放未实机验证。

```powershell
git add app/src/main/java/com/jev/probe/capture/ocr app/src/test/java/com/jev/probe/pet/capture/ocr app/src/androidTest/java/com/jev/probe/pet/capture/ocr
git commit -m "重构: 用幂等租约保证截图恢复"
```

### Task 4: 拆出 latest-wins OCR 协调器

**Files:**
- Modify: `app/src/main/java/com/jev/probe/capture/ocr/OcrEngine.kt`
- Modify: `app/src/main/java/com/jev/probe/capture/ocr/MlKitOcr.kt`
- Create: `app/src/main/java/com/jev/probe/capture/ocr/OcrCaptureContracts.kt`
- Create: `app/src/main/java/com/jev/probe/capture/ocr/OcrCaptureCoordinator.kt`
- Create: `app/src/main/java/com/jev/probe/capture/ocr/AndroidOcrCaptureWorker.kt`
- Create: `app/src/test/java/com/jev/probe/pet/capture/ocr/OcrCaptureCoordinatorTest.kt`
- Create: `app/src/androidTest/java/com/jev/probe/pet/capture/ocr/AndroidOcrCaptureWorkerTest.kt`

**Interfaces:**
- Consumes: suspend `ScreenCapture.capture()`、plan 01 的 `OcrTextGrouper`。
- Produces: `OcrCaptureCoordinator.submit/cancel`、`OcrCaptureWorker.capture`、`OcrCaptureOutcome`；请求沿用 Task 1 的 `WindowIdentity/windowEpoch`，不自造第二套导航 token。

- [x] **Step 1: 先写 A 执行中只保留最新 C 的失败测试**

```kotlin
@Test fun active_a_then_pending_b_and_c_emits_only_c() = runTest {
    val worker = ControllableOcrWorker()
    val emitted = mutableListOf<OcrCaptureOutcome>()
    val coordinator = coordinator(worker, emitted::add)

    coordinator.submit(intent("A"))
    runCurrent()
    coordinator.submit(intent("B"))
    coordinator.submit(intent("C"))
    worker.complete("A", snapshot("old"))
    runCurrent()
    worker.complete("C", snapshot("current"))
    advanceUntilIdle()

    assertEquals(listOf("C"), emitted.filterIsInstance<OcrCaptureOutcome.Completed>()
        .map { it.request.signature })
    assertEquals(listOf("A", "C"), worker.startedSignatures)
}
```

同文件先加 RED：A capture 后 `windowEpoch` 从 1 变 2，A 的 `Completed/Failed` 均不得 emit；A 的 OCR `Task` 永不回调时 15 秒总时限后只启动最新 C；同标题/rect 跨包手动和自动请求不互相去重。

Run: `./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.capture.ocr.OcrCaptureCoordinatorTest"`

Expected: FAIL with unresolved coordinator contracts.

- [x] **Step 2: 定义 OCR 请求与结果**

```kotlin
data class OcrCaptureIntent(
    val window: WindowIdentity,
    val windowEpoch: Long,
    val title: String?,
    val bubbleRects: List<BubbleRect>,
    val manual: Boolean,
    val signature: String
)

data class OcrCaptureRequest(
    val requestId: String,
    val window: WindowIdentity,
    val windowEpoch: Long,
    val title: String?,
    val bubbleRects: List<BubbleRect>,
    val manual: Boolean,
    val signature: String
)

sealed interface OcrCaptureOutcome {
    val request: OcrCaptureRequest
    data class Completed(
        override val request: OcrCaptureRequest,
        val snapshot: ChatSnapshot
    ) : OcrCaptureOutcome
    data class Failed(
        override val request: OcrCaptureRequest,
        val failureReason: String,
        val userMessage: String,
        val retryable: Boolean
    ) : OcrCaptureOutcome
}

fun interface OcrRequestIdSource { fun next(): String }
fun interface OcrCaptureWorker {
    suspend fun capture(request: OcrCaptureRequest): OcrCaptureOutcome
}
```

- [x] **Step 3: 实现单 active + 单 latest pending 状态机**

`submit(intent)` 规则：手动请求永不去重；自动请求仅对“已成功的同 windowEpoch + signature”去重。active 存在时不启动第二工作，只用最新请求覆盖 pending；active 完成时，如存在 pending 则不 emit active 结果，立即启动 pending。`submit/cancel` 与状态转移限定在 `mainDispatcher`。协调器由 composition 注入 `isCurrentWindow(window, windowEpoch)`；`cancel()` 清空 pending 并取消 job，任何结束回调均先用同一 `windowEpoch` 和当前 root 身份复核，失败则只释放资源。无需再增设 coordinator epoch。

单次 worker 总时限 15 秒，自动 Feishu 最多取最后 12 个可见 rect；超时返回结构化 `OCR_TIMEOUT`，清除 active 后继续最新 pending。总时限覆盖 screenshot 与全部 ML Kit 识别；取消后的迟到 callback 不提交结果。先用永不完成的 fake 写 RED，再实现最小 `withTimeout` 与上述上限。

失败不写入 `lastSuccessfulSignature`，因此后续同屏事件可在 `ScreenCapture` 退避后重试；成功但空消息返回 `OCR_EMPTY`，不冒充 Completed。

- [x] **Step 4: 把 OCR engine 改为 suspend 且不改 ML Kit 线程模型**

```kotlin
interface OcrEngine {
    suspend fun recognize(bitmap: Bitmap, region: Rect?): List<OcrLine>
}
```

`MlKitOcr` 用 `suspendCancellableCoroutine` 包装 Task listener，成功返回已排序行，失败记结构化日志后返回空列表。如 coroutine 已取消，listener 不 resume；cropped bitmap 由 Task 的单个 completion listener（含同步 `process()` 抛异常和 `InputImage` 失败路径）恰好 recycle 一次。先写 RED：`process()` 同步抛异常、等待中取消后 Task 才完成、空 region，均无 cropped bitmap 泄漏或二次 callback。

- [x] **Step 5: 实现 Android worker 并保证 Bitmap 只释放一次**

`AndroidOcrCaptureWorker` 在主 dispatcher 调 `ScreenCapture.capture()`，拿到 `Ok.bitmap` 后不跨 suspend，立即进入唯一 `try/finally { bitmap.recycle() }`；在 OCR dispatcher 调 `OcrEngine`。rect 路径在截图回调后通过 `BubbleRectProvider.current(expectedWindow: WindowIdentity)` 重测，节点遍历派到同一 `captureDispatcher`，主线程只做窗口身份读取及 View 操作；仅当前 root 的包名/windowId 与请求一致才使用新 rect，同窗口空 rect 可回退请求 rect，换窗一律返回 stale，不裁错图。whole-screen 保留 0.12~0.84 裁剪、OCR note 和全部 side=`other` 的现有语义。先写 RED：截图后换窗，旧 rect 不裁新窗口截图；`OcrEngine` 抛错/取消均只回收一次源 bitmap。

- [ ] **Step 6: 运行测试并提交**

  状态：OCR 协调器 JVM 测试与 worker 编译已通过；设备上的 rect/bitmap 行为属于 D10，`NOT_RUN_DEVICE_REQUIRED`。

Run:

```powershell
./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.capture.ocr.*"
./gradlew.bat :app:connectedDebugAndroidTest
```

Expected: coordinator 单元测试 PASS；有设备时 worker 的 rect/whole-screen/空结果/bitmap 释放测试 PASS。

```powershell
git add app/src/main/java/com/jev/probe/capture/ocr app/src/test/java/com/jev/probe/pet/capture/ocr app/src/androidTest/java/com/jev/probe/pet/capture/ocr
git commit -m "重构: 拆分 OCR 协调与平台执行"
```

### Task 5: 拆出只填入不发送的输入执行器

**Files:**
- Create: `app/src/main/java/com/jev/probe/capture/input/ChatInputPort.kt`
- Create: `app/src/main/java/com/jev/probe/capture/input/InputFillExecutor.kt`
- Create: `app/src/main/java/com/jev/probe/capture/input/AccessibilityChatInputPort.kt`
- Create: `app/src/test/java/com/jev/probe/pet/capture/input/InputFillExecutorTest.kt`
- Create: `app/src/androidTest/java/com/jev/probe/pet/capture/input/AccessibilityChatInputPortTest.kt`

**Interfaces:**
- Consumes: 当前窗口中第一个 `isEditable` 节点、ClipboardManager、Task 2 的 `AnalysisToken` 与 Task 1 的 `WindowIdentity/windowEpoch`。
- Produces: `suspend InputFillExecutor.fill(request: FillRequest): FillOutcome`；port 无 send/click-send API。

- [x] **Step 1: 先写三级回退与不发送失败测试**

```kotlin
@Test fun set_text_mismatch_falls_back_to_focus_then_paste() = runTest {
    val port = FakeChatInputPort(
        setResults = ArrayDeque(listOf(false, false)),
        readResults = ArrayDeque(listOf("候选回复"))
    )
    val request = FillRequest(currentToken, currentWindow, 1, "候选回复")
    val result = InputFillExecutor(port, isCurrent = { true }, delayMs = {}).fill(request)

    assertEquals(FillOutcome.Filled(FillMethod.PASTE), result)
    assertEquals(
        listOf("set:候选回复", "focus", "set:候选回复", "copy:候选回复", "clear", "paste", "read"),
        port.calls
    )
    assertFalse(port.calls.any { it.contains("send", ignoreCase = true) })
}
```

再先写 RED：点击 A 候选后切 B，以及 A 的第一次 `setText` 后在 150/300ms delay 内切 B；两次都返回 `SkippedStale`，B 节点没有 `ACTION_SET_TEXT`/`ACTION_PASTE`，剪贴板也不被旧请求改写。使用可控 fake 的 `isCurrent`、`currentWindow` 与虚拟时间。

Run: `./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.capture.input.InputFillExecutorTest"`

Expected: FAIL with unresolved input types.

- [x] **Step 2: 定义最小 port，不暴露发送能力**

```kotlin
data class FillRequest(
    val token: AnalysisToken,
    val window: WindowIdentity,
    val windowEpoch: Long,
    val text: String
)

interface ChatInputPort {
    fun currentWindow(): WindowIdentity?
    fun setText(text: String): Boolean
    fun focusInput(): Boolean
    fun clearInput(): Boolean
    fun paste(): Boolean
    fun readText(): String?
    fun copyToClipboard(text: String)
}

enum class FillMethod { SET_TEXT, PASTE }

sealed interface FillOutcome {
    data class Filled(val method: FillMethod) : FillOutcome
    data object CopiedForManualPaste : FillOutcome
    data object SkippedStale : FillOutcome
}
```

- [x] **Step 3: 用非阻塞 delay 复刻现有回退**

`InputFillExecutor` 注入 `isCurrent(FillRequest): Boolean`（由 composition 同时检查分析 token、windowEpoch 与 `capturePending`）。开始、每次 delay 之后、每次节点写入或剪贴板写入之前都要求它为真且 `port.currentWindow() == request.window`；否则返回 `SkippedStale`。当前情况下次序固定为：`setText` 成功才 delay 150ms→readback 全等；失败则 `focusInput`→delay 300ms→第二次 set/read；再失败则 copy→clear→paste→delay 150ms→readback。当 readback contains 目标文本，或 `paste=true` 且当前 ROM 无法回读（null）时，视为 `Filled(PASTE)`，保持现有兼容行为。最终失败再 copy 一次并返回 `CopiedForManualPaste`。生产默认 delay 为 `kotlinx.coroutines.delay`，删除全部 `Thread.sleep`。port 操作由 executor 的 `withContext(mainDispatcher)` 包住；`delay` 不阻塞主线程。

- [x] **Step 4: 把 Android 节点操作限定在 port 中**

`AccessibilityChatInputPort` 每次动作重新从 `rootInActiveWindow` 获取节点，仅搜索 `isEditable`，遍历上限 5000；不跨 delay 保存 `AccessibilityNodeInfo`。`currentWindow()` 返回当前 root 的包名/windowId。`setText/clearInput` 仅调 `ACTION_SET_TEXT`，`focusInput` 仅对该 editable 节点调 `ACTION_CLICK`，`paste` 仅调 `ACTION_PASTE`。仪器测试向 fake node bridge 注入动作记录，断言不存在第四种 action ID。测试还断言全部 port 调用在 Main，跨窗/节点消失时只 `SkippedStale` 或复制给用户，不触发发送。

- [ ] **Step 5: 运行测试并提交**

  状态：JVM 只填入不发送契约已通过；Android 节点动作仍为 D10 `NOT_RUN_DEVICE_REQUIRED`。

Run:

```powershell
./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.capture.input.*"
./gradlew.bat :app:connectedDebugAndroidTest
rg -n "ACTION_.*SEND|GLOBAL_ACTION|Thread\.sleep" app/src/main/java/com/jev/probe/capture/input
```

Expected: tests PASS；`rg` 零命中。

```powershell
git add app/src/main/java/com/jev/probe/capture/input app/src/test/java/com/jev/probe/pet/capture/input app/src/androidTest/java/com/jev/probe/pet/capture/input
git commit -m "重构: 隔离聊天输入填写边界"
```

### Task 6: 拆分事件源与四个 App 适配器

**Files:**
- Create: `app/src/main/java/com/jev/probe/capture/source/AccessibilityEventPolicy.kt`
- Create: `app/src/main/java/com/jev/probe/capture/source/AccessibilityEventSource.kt`
- Modify: `app/src/main/java/com/jev/probe/capture/ChatAppAdapter.kt`
- Create: `app/src/main/java/com/jev/probe/capture/adapter/ChatAdapterRegistry.kt`
- Create: `app/src/main/java/com/jev/probe/capture/adapter/ChatAdapterHelpers.kt`
- Create: `app/src/main/java/com/jev/probe/capture/adapter/WeChatAdapter.kt`
- Create: `app/src/main/java/com/jev/probe/capture/adapter/QQAdapter.kt`
- Create: `app/src/main/java/com/jev/probe/capture/adapter/FeishuAdapter.kt`
- Create: `app/src/main/java/com/jev/probe/capture/adapter/XAdapter.kt`
- Create: `app/src/main/java/com/jev/probe/capture/adapter/XMessageDescriptionParser.kt`
- Create: `app/src/test/java/com/jev/probe/pet/capture/source/AccessibilityEventPolicyTest.kt`
- Create: `app/src/test/java/com/jev/probe/pet/capture/adapter/XMessageDescriptionParserTest.kt`

**Interfaces:**
- Consumes: 现有 `ChatAppAdapter.extract(root, resources)` 三态契约。
- Produces: `AccessibilityEventDecision`、`AccessibilityEventSource.onAccessibilityEvent`、`ChatAdapterRegistry.forPackage`。

- [x] **Step 1: 先写键盘事件、自家页面与未适配 App 决策失败测试**

```kotlin
@Test fun ime_event_keeps_capture_when_root_is_adapted_chat() {
    assertEquals(
        AccessibilityEventDecision.CAPTURE,
        policy.decide(TYPE_WINDOW_CONTENT_CHANGED, "com.tencent.wetype", "com.tencent.mm")
    )
}

@Test fun own_app_hides_but_unknown_foreground_parks_idle() {
    assertEquals(AccessibilityEventDecision.HIDE_OVERLAY,
        policy.decide(TYPE_WINDOW_STATE_CHANGED, "com.jev.probe", "com.jev.probe"))
    assertEquals(AccessibilityEventDecision.PARK_IDLE,
        policy.decide(TYPE_WINDOW_STATE_CHANGED, "org.telegram.messenger", "org.telegram.messenger"))
}
```

Run: `./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.capture.source.AccessibilityEventPolicyTest"`

Expected: FAIL with unresolved source types.

- [x] **Step 2: 定义纯决策与薄 Android source**

```kotlin
enum class AccessibilityEventDecision { CAPTURE, HIDE_OVERLAY, PARK_IDLE, IGNORE }
```

`AccessibilityEventPolicy.decide(eventType, eventPackage, foregroundPackage)` 只接收字符串和 int；保留现有“用 root foreground 而不是 IME event package 判断是否离开聊天”规则。`AccessibilityEventSource` 在主线程只读 event/root package 和 root.windowId，形成 Task 1 的 `WindowIdentity`；调用 `onCapture(window: WindowIdentity)` 或 `onHide/onPark/onIgnore`，不遍历节点、不访问网络、不更新 View。`onHide/onPark` 由 Task 7 统一失效当前分析/OCR 与 debounce；`onIgnore` 保持状态。`root == null` 的窗口变化按未知前台处理，不沿用旧聊天。

- [x] **Step 3: 按责任移动四个适配器，不改规则**

`ChatAppAdapter.kt` 最终只保留 interface 和三态 KDoc。共享的 `findTitleInActionBar`、`findWeChatTitle`、`looksLikeTimestamp` 移到 `ChatAdapterHelpers.kt`；`collectFeishuBubbleRects` 跟 `FeishuAdapter` 同文件。移动时先保留原常量、遍历上限、resource id、坐标阈值和返回顺序，不借机调整抓取算法。

`XMessageDescriptionParser.parse(desc: String): Pair<String, String>?` 是唯一从原 private helper 提升的纯 Kotlin 语义；测试覆盖全角/半角分隔符、Read/已读、上下午时间、用户原始问号和空 body。

- [x] **Step 4: 建立显式适配器注册表**

```kotlin
class ChatAdapterRegistry(adapters: List<ChatAppAdapter>) {
    private val byPackage = adapters.associateBy(ChatAppAdapter::pkg)
    fun forPackage(packageName: String?): ChatAppAdapter? = byPackage[packageName]
    fun packages(): Set<String> = byPackage.keys
}
```

service 组装时明确传 `WeChatAdapter(), QQAdapter(), XAdapter(), FeishuAdapter()`，不使用反射或 ServiceLoader。

- [x] **Step 5: 运行回归并提交**

Run:

```powershell
./gradlew.bat :app:testDebugUnitTest
./gradlew.bat :app:assembleDebug
rg -n "class (WeChatAdapter|QQAdapter|FeishuAdapter|XAdapter)" app/src/main/java/com/jev/probe/capture
```

Expected: tests/build PASS；每个适配器恰好一个类定义。

```powershell
git add app/src/main/java/com/jev/probe/capture app/src/test/java/com/jev/probe/pet/capture
git commit -m "重构: 拆分捕获事件与聊天适配器"
```

### Task 7: 用新管线重写 `ChatCaptureService` 组装

**Files:**
- Modify: `app/src/main/java/com/jev/probe/capture/ChatCaptureService.kt`
- Modify: `app/src/main/java/com/jev/probe/overlay/OverlayController.kt`
- Create: `app/src/main/java/com/jev/probe/capture/ChatCaptureComposition.kt`
- Create: `app/src/main/java/com/jev/probe/capture/ChatCaptureFlow.kt`
- Create: `app/src/test/java/com/jev/probe/pet/capture/ChatCaptureFlowTest.kt`
- Create: `app/src/androidTest/java/com/jev/probe/pet/capture/ChatCaptureServiceContractTest.kt`

**Interfaces:**
- Consumes: Tasks 1~6 的 pipeline/coordinator/OCR/input/source 契约。
- Produces: 实际运行的新聊天链路、薄的纯 Kotlin `ChatCaptureFlow` 协调 seam，以及供 plan 05 消费的 `ChatPipelineObserver`。

- [x] **Step 1: 先写端到端纯 fake 竞态失败测试**

`ChatCaptureFlowTest` 直接实例化产品中的纯 Kotlin `ChatCaptureFlow`，串起真实 `ChatSnapshotPipeline`、`ConversationAnalysisCoordinator`、`OcrCaptureCoordinator` 与 fake UI port，执行：微信 A 快照启动分析→QQ B 快照不需自动分析→A 的不可取消结果返回。断言 UI recorder 已 reset 为 B，且从未收到 A 的 judgment/replies/error；不得在测试中复制一条私有的协调实现。

同文件先加 RED：A 分析中分别切自家/未知/非聊天/拒绝名单/禁用/树为空，A 的所有更新都被拒绝；A 的慢节点扫描未完成时 B 已前台，A 扫描结果被丢弃；同窗口重复 content event 扫描期间已完成的回复在确认 Duplicate 后仍能显示；A OCR 中切 B/未知窗口时旧 OCR 结果不入 pipeline。四个入口也要断言旧 debounce 被取消。

Run: `./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.capture.ChatCaptureFlowTest"`

Expected: FAIL，因为现有 service 仍直接用 `analyzing/pendingSnapshot` 且无新组装器。

- [x] **Step 2: 建立一处手工组装根**

`ChatCaptureComposition` 显式创建：

- `serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)`
- `captureDispatcher = Dispatchers.Default.limitedParallelism(1)`，只由一个 conflated `Channel<CaptureSignal>` 驱动适配器提取，不另开并行提取 job
- `ioDispatcher = Dispatchers.IO`；旧同步 HTTP 单独共享 `Dispatchers.IO.limitedParallelism(4)`，不新造 HTTP 客户端
- `ChatAdapterRegistry`、`ChatSnapshotPipeline`、`OcrCaptureCoordinator`
- `JevConversationAnalysisGateway`、`KbAnalysisContextProvider`、`ConversationAnalysisCoordinator`
- `AccessibilityChatInputPort`、`InputFillExecutor`
- `ChatCaptureFlow`，由它唯一维护 `WindowIdentity/windowEpoch`、`capturePending`、当前 envelope 与至多 6 个当前 request 的待提交 UI updates
- `ChatPipelineObserver` 默认 `None`

只在这一处出现 concrete class 组装；service 不在方法内重复 new client/executor。`close()` 取消 scope、analysis/OCR coordinator 与 capture channel，并释放专用 dispatcher（如使用 executor-backed dispatcher）。`Dispatchers.Default/IO.limitedParallelism` 只是视图，不能调用 `close()`。

- [x] **Step 3: 把服务入口改为不可变 envelope 流**

`ChatCaptureFlow` 的最小公开入口为 `onWindow(window: WindowIdentity?, decision: AccessibilityEventDecision): CaptureSignal?`、`onExtracted(signal: CaptureSignal, snapshot: ChatSnapshot?)`、`onOcr(outcome: OcrCaptureOutcome)`、`onAnalysis(update: AnalysisUpdate)`、`isCurrentFill(request: FillRequest): Boolean`、`close()`。null window 在 HIDE/PARK 时失效旧状态，在 CAPTURE 时不发 signal。`data class CaptureSignal(val window: WindowIdentity, val windowEpoch: Long)` 只把 Task 1 的同一 epoch 带过异步扫描，不是新 token。构造器注入 `currentWindow: () -> WindowIdentity?` 与最小 `ChatCaptureUi` port：`reset()`、`idle(snapshot: ChatSnapshot?)`、`render(update: AnalysisUpdate)`、`hide()`、`park()`；生产 adapter 将它映射到现有 overlay，JVM 测试注入 recorder。`ChatPipelineObserver` 由 Flow 在门禁通过后转发给 plan 05，不能在 Flow 之外旁路接收原始更新。平台 service 只转发事件/回调和生命周期，测试通过这些真实入口检查行为。service 处理次序必须是：

```text
AccessibilityEventSource -> ChatCaptureFlow.onWindow (主线程，先检查导航/标记 capturePending)
-> conflated capture channel -> capture dispatcher 遍历 adapter
-> 回主线程核对 CaptureSignal 的 windowEpoch/window 与当前 root
-> ChatCaptureFlow.onExtracted -> ChatSnapshotPipeline.observe
-> Accepted 时 analysisCoordinator.advanceTo + observer.onSnapshot + reset/render idle
-> 需要自动分析时对该 envelope debounce 800ms
-> analysisCoordinator.analyze(envelope, relationship)
```

`onWindow` 发现包/窗口身份变化或首次进入 HIDE/PARK/禁用状态时立即取消 debounce、`analysisCoordinator.invalidate()`、`ocrCoordinator.cancel()`，清空当前 envelope 和 pending UI updates，并按需增加 windowEpoch；同一未知窗口重复 PARK 不应取消一次正在进行的手动 OCR。`onExtracted` 的 null/白名单拒绝/占位标题首次确认时同样失效，重复的同状态事件不反复加 epoch。`NeedsOcr` 第一次出现时失效旧分析并提交 OCR，同窗口同 signature 的重复空树事件只 coalesce，不连续递增 epoch 或取消已在途 OCR。新的非空 `Accepted` 先取消旧 OCR、cancel debounce，再 `advanceTo`；manual analyze 使用当前 envelope 直接 `analyze`，同 generation 获得新 request ID。所有 UI 更新还要核对 `windowEpoch`、当前 root 身份与三元 token。

扫描期间 `capturePending=true`：同 request 最多暂存 6 个 `AnalysisUpdate`，不立即绘制；若扫描证实 Duplicate，按原序释放仍有效的 updates；若 Accepted/离开/失效则丢弃。这避免旧结果在 B 尚未提取完时闪现，也避免重复 content event 让当前分析永远卡在 Loading。`onOcr` 只在 request 的 window/epoch 与当前 root 一致时进入同一个 `ChatSnapshotPipeline.observe`，并遵循同一 UI 门禁。debounce 使用 `Job` + `delay(800)`，不再读取可变 `pendingSnapshot`。

- [x] **Step 4: 把分析更新映射到现有 overlay**

UI 映射固定为：

| update | `OverlayController` 动作 |
|---|---|
| `Started` | `showLoading()` + `setNote(snapshot.note)` |
| `ContextReady` | `setContextInfo(noteCount, historyCount)` |
| `JudgmentReady` | `showJudgment(analysis)` |
| `RepliesReady` | `showReplies(replies) { serviceScope.launch { fill(FillRequest(update.request.token, envelope.windowIdentity, envelope.windowEpoch, text)) } }` |
| `Failed(JUDGMENT)` | `showError(userMessage)` |
| `Failed(REPLIES)` | `showReplies(emptyList(), userMessage, onFill)`，仅当当前已有 judgment |
| `Finished` | 不另外覆盖已显示状态 |

`ChatSnapshotEnvelope.windowIdentity` 可由 `packageName + windowId` 派生，不另存第二份窗口状态。`OverlayController` 只增加必要的“当前是否已有 judgment”查询，不在本计划改视觉结构。填写结果为 `Filled` 时提示“已填入，确认后自己发送”；`CopiedForManualPaste` 时提示“已复制，长按输入框粘贴”；`SkippedStale` 不弹成功提示。填入 executor 使用 `ChatCaptureFlow.isCurrentFill` 和实际 root 身份复核。

- [x] **Step 5: 用 lease adapter 接旧 overlay，不让 OCR 持有 controller**

```kotlin
OverlayVisibilityLeaseFactory {
    overlay.setHiddenForShot(true) // acquire/close 均在 Main
    val closed = AtomicBoolean(false)
    OverlayVisibilityLease {
        if (closed.compareAndSet(false, true)) {
            overlay.setHiddenForShot(false)
        }
    }
}
```

Task 3 的 `ScreenCapture` 只接收该 factory。factory 在隐藏后构造租约失败时必须自行恢复。截图成功、失败、超时和 service `onDestroy` 测试都要断言每次获取租约后 `setHiddenForShot(false)` 最终发生恰好一次。

- [x] **Step 6: 删除旧双路径与阻塞等待**

从 `ChatCaptureService` 删除 `worker`、`submit`、`lastSignature`、`lastGoodTitle`、`analyzing`、`debounce` Runnable、`pendingSnapshot`、`ocrBusy`、`lastOcrSignature`、`runAnalysis`、`ocrSignature`、`ocrCapture`、`ocrByRects`、`ocrWholeScreen`、`finishOcrSnapshot`、`fillInput`、`trySetText`、`setTextRaw`、`readInput`、`findEditable`、`copyToClipboard` 和全部 `Thread.sleep`。`onSaveContact` 改用 service IO scope 且回 Main 提示，`MlKitOcr.warmUp()` 仍在 IO，连接后 900ms 重捕获继续保留。新类已覆盖旧职责后不保留 deprecated wrapper。

- [x] **Step 7: 验证服务契约**

`ChatCaptureServiceContractTest` 在可控 fake composition 中断言：

- `onDestroy()` 断开 overlay callbacks，cancel debounce/analysis/OCR/scope，不接收迟到更新。
- Prefs disabled 时只 hide，不遍历 adapter。
- 同快照且 overlay 已显示时不重分析；overlay 不显示时只恢复 idle。
- latestFrom=`me` 时仍 `advanceTo` 使旧请求失效，但不启动新模型请求。
- `Prefs.hasKey=false` 时显示可操作错误，不调 gateway。
- 切到非聊天/未知 App/禁用/拒绝名单时旧分析和 OCR 全失效；新窗口扫描未完成时旧更新被暂存而不可见。
- 点击候选后切聊天、或填入等待时切聊天，旧候选不写入新窗口，也没有发送动作。

- [ ] **Step 8: 运行全量回归并提交**

  状态：JVM、Lint、构建与提交已完成；其中 `connectedDebugAndroidTest` 未运行，故混合步骤不勾选。

Run:

```powershell
./gradlew.bat :app:testDebugUnitTest
./gradlew.bat :app:connectedDebugAndroidTest
./gradlew.bat :app:lintDebug :app:assembleDebug
rg -n "analyzing|pendingSnapshot|Thread\.sleep|newFixedThreadPool|private fun runAnalysis|private fun fillInput" app/src/main/java/com/jev/probe/capture
```

Expected: Gradle 任务 PASS；`rg` 零命中；无设备时只把 instrumentation 标记为未执行。

```powershell
git add app/src/main/java/com/jev/probe/capture app/src/main/java/com/jev/probe/overlay/OverlayController.kt app/src/test/java/com/jev/probe/pet/capture app/src/androidTest/java/com/jev/probe/pet/capture
git commit -m "重构: 切换到可取消的聊天分析管线"
```

### Task 8: 执行真机回归与清洁审计

> 状态：Step 1–3 与真实 Android 部分均属于 D10/D11，当前 `NOT_RUN_DEVICE_REQUIRED`。Step 4 的自动部分已 PASS，Step 5 仅记录未执行状态，均不冒充真机完成。

**Files:**
- Update after real execution: `docs/pizai-v1-acceptance.md`
- Review: `app/src/main/java/com/jev/probe/capture/`
- Review: `app/src/test/java/com/jev/probe/pet/capture/`

**Interfaces:**
- Consumes: 新管线 Debug APK 与已启用的正式无障碍服务。
- Produces: 无聊天正文的验收证据，供后续 Pet Runtime/UI 集成使用。

- [ ] **Step 1: 验证连续切换会话的竞态**

  状态：D10 `NOT_RUN_DEVICE_REQUIRED`；自动竞态测试 PASS。

用专用测试会话 A/B，在 A 分析 loading 时立即切 B 并产生新消息；重复 20 次。记录每次的 opaque IDs、结果归属和 PASS/FAIL，不记标题/正文。Expected: B 界面从不显示 A 判断、候选或错误；日志可见 A 的 stale result 被丢弃。

同设备继续覆盖：A loading 时切未知/自家/非聊天页面，A 不再显示；A 回复先于判断完成时最终仍出现候选；A OCR 期间切 B/未知页面不显示 A 识别；重复空树事件不使自动 OCR 永远取消。无设备时这些项保持 `NOT_RUN_DEVICE_REQUIRED`。

- [ ] **Step 2: 验证填入红线**

  状态：D10 `NOT_RUN_DEVICE_REQUIRED`；自动只填入不发送契约 PASS。

分别在微信、QQ、X、飞书点击一条候选的“填入”。Expected: 文本进入可编辑框或复制到剪贴板，发送按钮从未被触发；用户可编辑后手动发送。测试不向真实联系人发消息。

加一次“点 A 候选后立即切 B”和一次“首次 SET_TEXT 后切 B”测试；Expected: B 输入框不出现 A 文本，也不触发发送。

- [ ] **Step 3: 验证 OCR 与 overlay 恢复**

  状态：D10 `NOT_RUN_DEVICE_REQUIRED`；JVM lease/迟到回调测试 PASS。

用可控测试页分别制造截图成功、FLAG_SECURE 失败和快速切窗导致超时。Expected: 三种路径最终都恢复 overlay，没有长期隐藏、双重恢复闪烁或 `ocr busy` 卡死。

- [ ] **Step 4: 执行自动化总门禁**

  状态：自动部分 PASS；命令中的 `connectedDebugAndroidTest` 为 D10 `NOT_RUN_DEVICE_REQUIRED`。

Run:

```powershell
./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
./gradlew.bat :app:connectedDebugAndroidTest
git diff --check
rg -n "TODO|TBD|NotImplementedError|Thread\.sleep|printStackTrace|println\(" app/src/main app/src/test app/src/androidTest
rg -n "ACTION_.*SEND|performGlobalAction" app/src/main/java/com/jev/probe/capture
```

Expected: 单元、Lint、构建和有设备时的 Android 测试 PASS；没有新占位、阻塞 sleep、调试输出或发送动作。

- [ ] **Step 5: 更新验收记录并提交**

  状态：tracked 验收已记录未执行边界；没有真机结果可写 PASS，因此本真机验收步骤不勾选。

`docs/pizai-v1-acceptance.md` 只记录设备/ROM/Android/App 版本、测试步骤、结构化 ID/计数/耗时和 PASS/FAIL。无真机时不创造伪证据，标明本任务 instrumentation/手工项未完成。

```powershell
git add docs/pizai-v1-acceptance.md
git diff --cached --check
git commit -m "测试: 记录聊天管线真机回归"
```

## Final Verification

- [x] `ChatSnapshotPipelineTest` 确认包名/标题参与会话身份，同会话新消息单调增加 generation。
- [x] `ConversationAnalysisCoordinatorTest` 确认跨 conversation、跨 generation、同 generation 跨 request 的迟到结果全部失效。
- [x] `ChatCaptureFlowTest` 确认非 Accepted 导航失效、扫描中的 UI 暂存/释放、OCR 换窗丢弃及同窗口重复事件不饿死 OCR。
- [x] `ConversationAnalysisCoordinatorTest` 确认 replies 先于 judgment 时按序交付、判断失败丢弃候选；`AnalysisFailureSafetyTest` 确认原始错误响应不进入 UI/日志。
- [ ] `ScreenCaptureTest` 与 instrumentation 确认成功、失败、超时、取消、迟到回调都只 close lease 一次并释放底层资源。
  - 状态：JVM 部分 PASS；instrumentation 为 D10 `NOT_RUN_DEVICE_REQUIRED`。
- [x] `OcrCaptureCoordinatorTest` 确认 active + latest pending、15 秒总时限、跨包签名、换窗丢弃、中间请求不开工、失败可重试、手动不去重。
- [ ] `InputFillExecutorTest` 与 Android contract test 确认只 set/focus/paste/copy、节点操作在 Main、切窗后停止填入，不存在 send 能力。
  - 状态：JVM 部分 PASS；Android contract 为 D10 `NOT_RUN_DEVICE_REQUIRED`。
- [ ] `./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` PASS；有设备时 `connectedDebugAndroidTest` PASS。
  - 状态：自动部分 PASS；connected 部分 `NOT_RUN_DEVICE_REQUIRED`。
- [x] `git diff --check` PASS；工作树没有临时脚本、截图、dump、APK、logcat 或 build 产物。
- [x] 主 Agent 从 `ChatCaptureService.onAccessibilityEvent` 走查到 adapter、snapshot pipeline、OCR/analysis coordinator、overlay 与 input port，确认每个新类都在真实调用链上，无空壳抽象。

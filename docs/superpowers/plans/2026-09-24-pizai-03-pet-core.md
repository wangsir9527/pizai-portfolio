# 皮崽纯 Kotlin Pet Runtime Implementation Plan

> **For agentic workers:** Implement Task 1–6 in order with TDD. This plan is the Plan 03 contract; changes to Plan 02/04/05/06 consumers require main Agent review before those batches integrate.

**Goal:** 交付可复现的状态机、人格规则、主动行为门禁、非阻塞单消费者运行时与可审计回执，保持现有聊天分析及“只填入不发送”能力。

**Architecture:** Plan 02 的 `WindowIdentity/windowEpoch/AnalysisToken` 是聊天身份唯一来源。Plan 05 在已经通过 Plan 02 当前性门禁的回调里，将这些原值投影到纯 Kotlin `RuntimeContextKey`；不生成第二套会话/请求代次。捕获入口先推进 `ActiveConversationGate`，再向 `PetRuntime` 入队。单 Channel actor 只做同步去重、reducer、策略、状态发布和调度；动作与存储在队列外异步执行，结果作为内部命令回同一 Channel。actor 不等待网络、UI、数据库或慢订阅者。

**Tech Stack:** Kotlin 1.9.24、Java 17 `java.time`、Kotlin Coroutines 1.8.1、JUnit 4.13.2、`kotlinx-coroutines-test` 1.8.1。

**Spec:** `docs/superpowers/specs/2026-09-23-pizai-pet-runtime-design.md`

> **执行状态（2026-10-08）：** 本计划为纯 Kotlin 核心；全部步骤已实现并纳入 634 suites / 4268 tests 总门禁。跨 Android 设备行为仍由总验收 D09/D10 单列，不在此处伪造真机 PASS。

## 不变约束与跨计划身份

- `pet/core`、`pet/personality`、`pet/runtime`、`pet/memory` 只依赖 Kotlin/JDK/coroutines；不得导入 Android、capture 实现、HTTP 或 Room。Plan 05 的薄 adapter 负责从 Plan 02 类型复制字段。
- `RuntimeContextKey(windowPackage, windowId, windowEpoch, conversationId, generationId, requestId?)` 只是 Plan 02 `WindowIdentity + windowEpoch + AnalysisToken` 的不可变投影。`requestId=null` 仅用于已接受快照；分析开始、完成、失败与模型动作必须带非空 requestId。不得另造会话 ID、导航 epoch 或排序 token。
- Plan 02 `ChatCaptureFlow` 的 HIDE/PARK/禁用/非聊天判定必须同步调用 gate `invalidate(windowEpoch)`；`onSnapshot` 仅对当前已接受 envelope 调 `advanceSnapshot`；`onAnalysis(Started)` 仅对 Plan 02 已过滤为当前的 token 调 `advanceAnalysis`。这三种调用在 Plan 02 主线程串行，且先于 `runtime.submit`。Plan 02 现有 `ChatPipelineObserver` 只有 snapshot/analysis 两个回调，不报告导航失效；Plan 05 接线前须在 `ChatCaptureFlow` 的失效路径增一个同步回调或等价组合根 hook，不能从下一次 snapshot 猜测失效。后续更新与填入仍由 Plan 02 核对实际窗口和 token。
- gate 只前进：较小 `windowEpoch`、同 epoch 较小 `generationId`、已失效窗口的迟到更新无效。相同快照重复 `advanceSnapshot` 是 no-op，不能把已有的当前 requestId 清回 null。同 epoch/同 generation 的新 `requestId` 只能从 Plan 02 已确认当前的 `Started` 推进；不能比较不透明 requestId 的字典序。actor 不调用 gate 更新方法，只读取快照。gate 对每次有效推进分配内部 revision，仅用于识别同一 key 的旧在途动作，并不代表新的会话身份。
- `PetState` 不可变；reducer 是纯函数。系统时间、随机数、ID 只通过 `PetClock/PetRandom/PetIdGenerator` 获取。日期采用注入的 `ZoneId`，只在日期严格向前时重置预算。
- 所有持久化输入先转换成无正文的白名单记录；`SceneSummary.summary`、候选文本、模型 prompt/响应、错误原文和任意 evidence 文本不得写入事件/回执日志。Plan 06 Room 实现必须在事务中保存提交批次，不建立第二套状态写入路径。
- 第一阶段动作只限显示、动画、面板与确认展示；没有语音、提醒、音乐、发送消息或动态插件空壳。高风险目标动作的确认执行协议留到真实技能计划，显示确认框的回执绝不代表目标动作成功。
- Plan 01 已加入 coroutines/JUnit 依赖；Task 1 只核对版本和缺项，不重复改 `app/build.gradle.kts`。Plan 02 正在修改该文件，避免并行冲突。

## 冻结接口

```kotlin
@JvmInline value class EventId(val value: String)
@JvmInline value class ActionRequestId(val value: String)

data class RuntimeContextKey(
    val windowPackage: String,
    val windowId: Int?,
    val windowEpoch: Long,
    val conversationId: String,
    val generationId: Long,
    val requestId: String? = null
)

interface ActiveConversationGate {
    fun advanceSnapshot(key: RuntimeContextKey): GateSnapshot // requestId == null
    fun advanceAnalysis(key: RuntimeContextKey): GateSnapshot // 仅 Plan 02 已过滤的 Started 调用
    fun invalidate(windowEpoch: Long): GateSnapshot
    fun snapshot(): GateSnapshot
}
data class GateSnapshot(val revision: Long, val current: RuntimeContextKey?)

sealed interface PetEvent {
    val eventId: EventId
    val occurredAt: Instant
    val source: RuntimeContextKey? // 非聊天交互为 null
}
data class ActionRequest(val id: ActionRequestId, val action: PetAction)
data class ActionProposal(val request: ActionRequest, val expected: RuntimeContextKey)

interface PetActionPlanner {
    fun plan(event: PetEvent, state: PetState, ids: PetIdGenerator, random: PetRandom): List<ActionRequest>
}
interface PetActionDispatcher {
    suspend fun dispatch(approved: ApprovedDispatch): ExecutionReceipt
}
sealed interface ApprovedDispatch {
    val request: ActionRequest
    val expected: RuntimeContextKey?
    val gateRevision: Long
    fun isStillCurrent(): Boolean
}
// 唯一实现类私有于 PetRuntime.kt，由 actor 策略通过后创建；
// Plan 04 dispatcher 只消费该接口，不能直接构造已批准动作。

interface PetMemoryRepository {
    suspend fun load(): RuntimeSnapshot?
    suspend fun commit(batch: SafeCommitBatch): PersistResult // 一个事务：快照、白名单记录、去重窗口
}
data class SafeCommitBatch(
    val version: Long,
    val snapshot: RuntimeSnapshot,
    val events: List<SafeEventRecord>,
    val receipts: List<SafeReceiptRecord>
)
enum class RuntimeHealth { STARTING, READY, STORAGE_DEGRADED, CLOSED }
data class ProactiveReservation(
    val day: LocalDate,
    val actionType: ActionType,
    val budgetCost: Int
)
data class RuntimeSnapshot(
    val state: PetState,
    val version: Long,
    val recentEventIds: List<EventId>,
    val recentActionIds: List<ActionRequestId>,
    val pendingReservations: Map<ActionRequestId, ProactiveReservation>
)
// SafeEventRecord/SafeReceiptRecord 只由 core 白名单 mapper 构造，
// 不含 PetEvent、PetAction 的正文或自由 evidence Map。
```

模型字段沿用原设计，但身份统一收口：`PetState` 包含 `presenceMode/mood/energy/intimacy/teasingAcceptance/activity/lastInteractionAt/proactiveBudget/proactiveBudgetDay/cooldowns/context`；`PetContext` 只包含 `source: RuntimeContextKey?`、`isSensitiveScene/sceneRisk/dismissalStreak/ignoredStreak/lastFailure`，不重复存 conversationId/generationId，也不镜像由其它组件持久化的悬浮位置。`RuntimeFailure.reason` 使用 `AnalysisFailureReason` 等枚举，不允许自由异常正文。`SceneSummary` 保留 sentiment/sensitivity/risk/needsReply/summary，summary 只在内存使用。状态恢复对非有限浮点、越界整数和负预算归一化。枚举继续使用原设计的 `PresenceMode/PetMood/PetActivity/PetAnimation/BehaviorIntent/PetTone/SceneSentiment/SceneSensitivity/SceneRisk/BubbleStyle` 值，`ActionType` 只保留真实 UI 类别：`ANIMATION/PET_BUBBLE/OVERLAY/REPLY_PANEL/CONFIRMATION`。

`PetEvent` 只保留七种实际输入：`ChatObserved`（source.requestId=null、latestFromUser）、`AnalysisStarted`、`AnalysisCompleted`（scene、candidates）、`AnalysisFailed`（枚举原因、retryable）、`PetTapped`、`BubbleDismissed`、`ModeChanged`。前三个分析事件的 source 必须包含 requestId；用户本地事件的 source 为 null。真实拖动由 `PetPositionStore` 负责并已持久化，不向 runtime 建第二份位置状态；勿扰/睡眠时段及前台 App 语义待后续产品定义和唯一 producer 出现后再设计，不在 V1 保留空事件。`PetAction` 的七种真实 UI 行为见 Task 1；`ShowReplyCandidates` 直接携带生成候选时的 `RuntimeContextKey`，使面板能在点击时重建 Plan 02 的 `FillRequest`，仍须复核实际窗口。`BrainRequest/BehaviorDecision/BrainResult/PetBrain` 保留原纯 Kotlin 结构化边界，`PetBrain` 在 actor 外运行。

`SafeEventRecord` 的字段仅允许事件 ID、枚举事件类型、时间、opaque source ID、枚举 mood/sentiment/sensitivity/risk、布尔 needsReply 与整数候选数；`SafeReceiptRecord` 仅允许动作 ID、枚举动作类型/结果/失败原因、枚举 surface 与整数计数。两者无自由字符串或 `Map<String,String>` 载荷，构造器只供白名单 mapper 使用；Plan 06 不得直接序列化完整 `PetEvent`、`PetState` 的临时文本或 dispatcher 原始 evidence。

`PetRuntime` 提供 `start()/submit(event)/submit(proposals: List<ActionProposal>)/stop()`、`state: StateFlow<PetState>`、`health: StateFlow<RuntimeHealth>`、`receipts: SharedFlow<ExecutionReceipt>`。每个提案只在 `ActionProposal.expected` 保存一次源上下文；Plan 05 将旧 `runtime.submit(requests, key)` 调用转换为提案列表。源自模型的动作固定为主动行为，调用方不得自称 `USER_INITIATED` 或提供权限、风险、成本、冷却。一次提交返回的是“actor 已受理/拒绝并完成同步状态处理”，不是 UI/网络/磁盘已完成；真实结果只由对应 `ActionRequestId` 回执和快照版本确认。

`ExecutionReceipt` 的 `actionId: ActionRequestId` 必须与待处理请求相同。成功证据由具体 dispatcher 验证，runtime 再按动作类别白名单净化；未知证据和错误 ID 均转结构化失败，不得扣预算、写冷却或记成目标动作完成。回执须带 `expected: RuntimeContextKey` 与 gate revision 的内部关联，旧回执只能记为 `STALE_CONTEXT`，不能更新当前状态。

## actor、持久化与关闭协议

内部命令只分为 `Event`、`Proposals`、`DispatchFinished`、`PersistFinished`、`Close`；后两者只能由 runtime 工作协程发送。actor 每次处理命令不调用任何 `suspend` dispatcher/repository，不用阻塞式发送回执。状态版本单调增加。入队 gate 快照和处理时 gate 快照都必须符合预期；`AnalysisStarted` 更新当前 request，`AnalysisCompleted/Failed` 必须匹配 `PetState.context.source` 的完整 key。

每个 `EventId` 和 `ActionRequestId` 在 actor 中先查有界 LRU（各 256）；处理中 ID 也占位，重复入队不再执行。最近窗口随 `RuntimeSnapshot` 保存，Plan 06 事务回执确认后更新持久化水位。超过窗口的历史事件不自动重放；重启只恢复快照和去重窗口，不重放外部动作。ID 由 `PetIdGenerator` 全局唯一生成，空 ID/重复 ID 均拒绝。未来不可逆技能必须在其真实计划中增加更强的执行证据与恢复协议，不能拿此 UI 幂等窗口直接执行对外动作。

`PetActionPolicy` 从 `PetAction` 的 sealed 类型和 runtime 可信的事件来源推导权限、风险、类别、预算成本、冷却；不从外部 `ActionRequest` 读取这些字段。固定判断：权限 → 确认 → 敏感场景 → 用户反馈 → 预算 → 冷却。成功回执回队列、校验 id/context/revision 后才扣预算与设置冷却。失败和确认展示不扣目标动作预算。所有主动自由文案在敏感、低落或高风险场景直接降为无台词安全动作，不依赖模型自报 tone；延迟模型结果用执行时的最新状态再净化。勿扰规则需等待后续真实设置与事件源，当前不以永远为 false 的状态冒充门禁。

外部动作由单一受控 effect worker 顺序派发，actor 继续处理新事件；每个动作执行前调用 `ApprovedDispatch.isStillCurrent()`，回来后再次由 actor 核对。对需预算的主动动作，actor 先在 `RuntimeSnapshot.pendingReservations` 记录不含正文的 ID/日期/成本/类别并送 IO writer；只有 `PersistFinished` 确认该预留已持久化才派发。可用预算等于当前预算减去当天预留额；成功回执才真正扣预算并移除预留，明确失败则释放预留。崩溃后未决预留当天继续占用可用额度、不自动重派发，到次日预算重置时过期，避免重启后超额主动发言。外部副作用完成但回执迟到时不能逆转副作用，故第一阶段仅允许可幂等的 UI 动作，Plan 04 dispatcher 以 action ID 幂等；不可逆动作不得进入这个 dispatcher。持久化由单一 IO writer 串行提交 `SafeCommitBatch(version,...)`；回执 `PersistFinished(version,result)` 回队列，旧版本不能覆盖新快照。失败时进入 `STORAGE_DEGRADED`，保留当前内存状态并停止新主动动作，允许明确的存储重试，但绝不自动重放已派发动作。Plan 06 仓库使用一个 Room 事务保存批次；恢复时以最后成功版本为准。

Channel 容量固定为 64；effect 与 IO writer 的待处理队列也有界，满时 actor 对新动作给出 `BACKPRESSURE` 回执、对新持久化提交进入 `STORAGE_DEGRADED` 并拒绝后续主动动作，不能无限缓存在内存。相同快照的 `ChatObserved` 可在入队前合并为最新一条，`Analysis*`、模式、关闭和回执不能静默丢弃。满主队列时 `submit` 可挂起等待容量或因关闭抛出明确异常；不得在 Android 主线程同步等待其完成。回执 `SharedFlow` 用 `tryEmit` 或独立非阻塞通知通道，慢订阅者不阻塞 actor；可靠证据以 repository 快照/回执记录为准。

`start` 串行加载并归一化快照，只能启动一次 worker；并发调用共用同一初始化结果。`stop` 先关闭受理、使新提交立即失败，取消 effect/IO 工作，给所有等待中的 submit 完成或异常，发送 `Close` 并等待 actor 有界结束；重复 stop 幂等。外部任务失联或取消必须回结构化失败，不能让 `CompletableDeferred` 永久悬挂。调用方取消等待不取消已受理命令；命令接收前取消则不入队。不得通过 `RuntimeRestored` 公共事件任意覆盖状态；恢复只在 `start` 加载阶段发生。

## Task 1：冻结纯 Kotlin 模型与隐私记录

**Files:** `pet/core/PetTypes.kt`、`PetEvent.kt`、`PetState.kt`、`PetAction.kt`、`PetBrain.kt`、`pet/memory/PetMemoryRepository.kt`；测试 `app/src/test/java/com/jev/probe/pet/core/PetModelTest.kt`、`fixtures/PetFixtures.kt`。仅在缺依赖时改 `app/build.gradle.kts`。

- [x] 先写 RED：`RuntimeContextKey` 完整携带 Plan 02 原值，分析事件不允许空 requestId；`EventId/ActionRequestId` 类型不可混用；`ActionRequest` 只有 ID 与动作，没有可伪造的权限/预算/risk/origin；`PetState.normalized()` 处理 NaN/Infinity、负值；恢复快照的 LRU 长度至多 256。
- [x] 定义 `PetContext.source: RuntimeContextKey?`，其余只保留敏感/风险、反馈 streak 与结构化失败；不重复存 conversationId/generationId/requestId，也不镜像真实位置存储。事件保持 `ChatObserved/AnalysisStarted/AnalysisCompleted/AnalysisFailed/PetTapped/BubbleDismissed/ModeChanged`。删除公共 `RuntimeRestored` 和没有生产事件源/消费者的未来空壳。
- [x] `PetAction` 保留实际 UI 行为：`PlayAnimation/ShowPetBubble/HidePetBubble/SetOverlayPresence/OpenReplyPanel/ShowReplyCandidates/RequestConfirmation`；删除重复存储路径的 `PersistState/NoAction`。`ShowReplyCandidates` 直接携带 `RuntimeContextKey` 作为候选来源，不增设 `CandidateSource`；Plan 05 adapter 从 Plan 02 token/window/epoch 原值构造，Plan 04 的按钮回调必须继续交给 Plan 02 `FillRequest` 门禁。
- [x] 白名单 `SafeEventRecord/SafeReceiptRecord` 由纯 Kotlin mapper 生成，排除 summary、候选、自由 message/evidence；repository 只接收这些安全记录。RED 用哨兵正文、候选、密钥与错误文本验证任何持久化输入都不含它们。
- [x] 运行 `PetModelTest`，确认先因缺类型失败、实现后通过；检查 Plan 01 已有依赖，避免重复声明；本任务只暂存自己的模型/测试文件，中文提交由主 Agent 审核。

## Task 2：纯 reducer、恢复与关系

**Files:** `pet/core/PetReducer.kt`、`pet/personality/RelationshipState.kt`；测试 `PetReducerTest.kt`、`RelationshipStateTest.kt`。

- [x] 先写 RED：相同初始状态与事件序列逐字段相同；重复 ID 在 runtime 才去重，reducer 本身不读时钟/随机；`AnalysisCompleted/Failed` 在 source 不匹配时不得被 runtime 送进 reducer；`BubbleDismissed(USER_CLOSED)` 降接受度，TIMEOUT 不降；`PetTapped` 恢复互动意愿但不绕权限。
- [x] reducer 只处理事件值，不做 gate、I/O 或模型调用。它从当前 `PetContext.source` 转移状态，分析开始绑定非空 requestId，完成/失败只负责当前请求的结果；旧事件过滤由 actor 在调用 reducer 前完成。`RuntimeRestored` 不进入 reducer。
- [x] `RelationshipState.from` 固定 0–24/25–59/60–100 阶段；状态归一化保证非有限浮点回到安全默认值。运行定向测试并复查相同序列复现性。

## Task 3：权限、人格、预算与时间策略

**Files:** `pet/runtime/PetRuntimeDependencies.kt`、`ExecutionReceipt.kt`、`PetActionPolicy.kt`、`pet/personality/PersonalityPolicy.kt`、`PetPromptComposer.kt`；测试 `PetActionPolicyTest.kt`、`PersonalityPolicyTest.kt`、`PetPromptComposerTest.kt`。

- [x] 先写 RED：空权限/零成本/SAFE/USER_INITIATED 的伪造主动气泡不能影响 policy；缺权限的确认动作不展示；敏感场景/用户反馈/预算/冷却均生效；确认显示成功不等于目标成功；错误 action ID 的成功回执不能扣预算。
- [x] `PetActionPolicy.evaluate(action, trustedOrigin, latestState, now, granted)` 从类型表生成 `ApprovedDispatch` 或结构化拒绝，负成本/负冷却没有外部入口；如内部配置异常则 fail closed。`commitSucceeded` 只接受 runtime 匹配的待处理请求与可信成功回执。预算只在 `today.isAfter(storedDay)` 重置；固定注入 `ZoneId`，回拨日期不发第二份预算。
- [x] 人格 RED：敏感、低落、高风险时，任意 tone 的主动自由文本都降为无台词动画；低置信度静默；无 message 的 SPEAK 不展示旧文本。Prompt 仅包含显式 scene/memory，绝不包含 lastFailure/密钥/完整 state。
- [x] 运行上述三组定向测试，RED/绿灯证据分别记录；不新增固定敏感词表或网络客户端。

## Task 4：单调 gate 与本地 planner

**Files:** `pet/runtime/ActiveConversationGate.kt`、`PetActionPlanner.kt`；测试 `ActiveConversationGateTest.kt`、`PetActionPlannerTest.kt`。

- [x] gate RED：A 事件排队后 Plan 02 先推进 B，actor 处理 A 不回退；同一 generation r1→r2 后 r1 永远无效；HIDE/PARK/禁用 tombstone 后旧请求无效；较小 epoch 不能复活；相同快照重复不会生成新身份。测试调用 Plan 05 薄 adapter 的投影 fixture，字段与 Plan 02 完全一致。
- [x] gate 的推进方法仅供捕获集成入口，actor 只读；`advanceAnalysis` 必须依赖 Plan 02 对 `AnalysisToken` 的当前性验证，不能自己按 requestId 字符排序。gate revision 随有效切换递增，失效也递增。
- [x] planner 只对点击、分析开始/完成、气泡关闭、模式切换和无声 `ChatObserved` 产生本地 UI `ActionRequest`；通过注入 `PetIdGenerator/PetRandom`，不调用 Brain、不访问时钟/存储。候选动作携带原 token/window 来源；点击旧候选时 Plan 02 `FillRequest` 拒绝写节点。运行定向测试。

## Task 5：单 Channel runtime、异步回队列、关闭与恢复

**Files:** `pet/runtime/PetActionDispatcher.kt`、`PetRuntime.kt`、必要的 runtime 内部命令/安全记录文件；测试 `PetRuntimeTest.kt`、`fixtures/FakePetRuntimeDependencies.kt`。

- [x] RED 1：挂起 A 的 effect 与存储，B 会话事件仍完成 reducer；A 迟到回执不能改 B。用 `runCurrent()` 与可控 `CompletableDeferred` 放行，不对永不释放的 fake 调 `advanceUntilIdle()`。
- [x] RED 2：同 generation r1/r2，迟到 `AnalysisCompleted/Failed` 与模型提案被拒；Plan 02 HIDE/PARK 后旧候选动作失效；持有旧 gate revision 的回执即使 key 字段相同也不能提交。
- [x] RED 3：相同 `EventId/ActionRequestId` 在队列前、in-flight、恢复后只影响一次；错误 ID/未知证据/重复 Succeeded 不扣两次预算。测试 LRU 256 上限和超出窗口不自动重放的约定。
- [x] RED 4：慢回执订阅者、64 容量用尽、相同快照合并、dispatcher 抛错、repository 失败、并发 start/stop、等待者取消、重复 stop 均不会挂 actor；已受理提交都有确定结局。effect 由单 worker 顺序派发但 actor 不等其结束。
- [x] RED 5：预算动作必须等安全预留的持久化 ack 才派发；挂起/失败 ack 时零派发。存储成功批次 `version` 单调，失败进入 `STORAGE_DEGRADED` 并阻断新主动动作；旧 `PersistFinished` 不覆盖新状态；重启只加载最后成功快照与未决预留、当天不超额且绝不重派发旧动作；安全记录中无原文。
- [x] 实现仅一个有界 Channel actor、一个 effect worker、一个 IO writer；只通过内部 `DispatchFinished/PersistFinished` 回队列。提交方法语义按上文；可取消的 scope 用 `SupervisorJob` 隔离单个外部失败，关闭时使所有 pending `done` 完成或失败。运行 `PetRuntimeTest` 和 `com.jev.probe.pet.*`。

## Task 6：终检与跨计划交付

**Files:** Review `app/src/main/java/com/jev/probe/pet/`、`app/src/test/java/com/jev/probe/pet/`、`app/build.gradle.kts`。

- [x] 检查纯 Kotlin 依赖方向、系统时间/随机/ID 旁路、阻塞等待、无用 `PersistState/NoAction`、日志原文；确认所有动作只从 runtime 已批准的 dispatcher 入口执行。
- [x] Plan 02/05 联合契约测试：`WindowIdentity/windowEpoch/AnalysisToken` 投影无额外计数；新导航先 gate 后入队；同代次新 request 失效旧 Brain；Plan 04 候选按钮延续 FillRequest 的 token/window 检查；Plan 06 原子保存安全记录、快照和有界 ID 窗口。
- [x] 运行 `.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`、`git diff --check`；缺 SDK/真机如实记录。Plan 04/05/06 消费端按冻结接口同步前，不宣称跨计划闭环完成。
- [x] 仅主 Agent 审核真实代码、测试与验证证据后冻结接口并创建中文提交；本计划修订不包含产品实现，也不授权推送/部署。

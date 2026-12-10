# 皮崽聊天人格与结构化模型集成 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 把 Plan 02 的当前聊天分析安全地接到 Plan 03 Pet Runtime 与 Plan 04 双窗口，形成低打扰、贱萌但有边界的皮崽行为，同时保留判断、候选、复制和只填入不发送。

**Architecture:** Plan 02 的 `WindowIdentity/windowEpoch/AnalysisToken` 是唯一聊天身份；薄 adapter 原样投影成 Plan 03 的 `RuntimeContextKey`。`ChatCaptureFlow` 在主线程同步推进 gate，`PetRuntime` actor 只消费事件/动作提案；`ChatBrainCoordinator` 在 actor 外做模型请求。模型 JSON 经严格解析、最新 gate/revision/state 人格净化和 runtime 最终策略才可能由 Plan 04 唯一 `ApprovedDispatch` UI 派发器显示。

**Tech Stack:** Kotlin 1.9.24、Kotlin Coroutines 1.8.1、JUnit 4.13.2、`org.json`、现有 OpenAI-compatible `HttpJson`、Android Views/WindowManager。

**Spec:** `docs/superpowers/specs/2026-09-23-pizai-pet-runtime-design.md`

> **执行状态（2026-10-08）：** `[x]` 表示实现和自动门禁已有证据；`[ ]` 保留给 D10/D11 的 connected Android 与真实 provider/TLS/取消验收。

## Global Constraints

- Plan 02/03/04 的冻结接口、定向测试、全量 JVM 测试和构建通过后才执行本计划；公共类型变更由主 Agent 审核，不在本计划内静默造平行模型。
- 生产路径只有 Plan 02/04 已采用的 `ChatCaptureComposition` 一个组装根、Plan 03 一个 `PetRuntime` 和 Plan 04 一个 `PetOverlayActionDispatcher`；无第二套 gate、overlay 或 dispatcher。
- `pet/core`、`pet/personality`、`pet/runtime` 保持 Plan 03 的纯 Kotlin 边界；HTTP/Android/JSON transport 置于 `pet/integration`，View/WindowManager 置于 `pet/overlay`。
- 模型只提出 `BehaviorDecision`。模型调用和记忆读取在注入的 IO dispatcher，绝不在 runtime actor 中等待；取消要传播，迟到结果不得提交。
- 自由文案在敏感、低落或高风险时强制降为无台词安全动作，任意 `PetTone` 都不能绕过；未知场景保守处理。
- 权限、可用预算、反馈衰减、冷却、幂等和执行回执以 Plan 03 actor 最新状态为准；请求前预检只省模型调用，不授权动作。勿扰/睡眠时段为后续未实现能力，当前没有设置或事件源。
- 候选只能展示、复制或由用户点击后经 Plan 02 `FillRequest` 填入；不自动填入、不点击发送、不提供发送 API。
- 聊天原文、候选、`SceneSummary.summary`、prompt、模型响应、API Key、自由错误文本不得进结构化日志、`SafeEventRecord`、`SafeReceiptRecord` 或 Room；只能在授权的当前内存/UI 范围使用。
- 模型缺配置、无效输出、网络失败、超时或 runtime 不健康时，宠物行为静默或安全无声动画；Plan 02 原有判断/候选/复制/只填入链路继续工作。
- 不创建语音、音效、提醒、音乐、全天记录、动态插件的产品空壳；正式名称“皮崽”，内部 `pet` 中性命名与 `pet_*` 资源前缀不变。
- 所有产品修改按 RED→GREEN→回归；测试集中在 `app/src/test/java/com/jev/probe/pet/`，每个批次经主 Agent 审核后中文提交。本计划文档修订本身不授权提交、推送或发布。

## Review Focus

- A Brain 在途时 Plan 02 HIDE/PARK/禁用/非聊天/占位标题/空树失效，但没有 B snapshot：A 零 UI 副作用；Task 3、4、6 的 RED 覆盖。
- 同 generation 手动 r1→r2，`Started(r2)` 已被观察但 runtime 尚未消费：r1 的事件、Brain、候选都无效；Task 3、4、5 覆盖。
- JSON 前后缀、重复键、类型强制、额外字段、非有限数、空/长/控制字符文案：只得到结构化失败；Task 1 覆盖。
- 敏感/低落/高风险场景中任意 tone 的主动 `SPEAK`，包括等待期间场景变敏感：零自由文案；Task 4、6 覆盖。
- 候选展示后换窗口或同代次新请求、截图 lease/服务关闭期间回调迟到：不能填错输入框、复活窗口或发送；Task 5、6 覆盖。

---

## 跨计划唯一接口与时序

以下是消费接口，不在 Plan 05 另造替代类型。Plan 02 `ChatSnapshotEnvelope` 含 `conversationId/generationId/packageName/snapshot/windowId/windowEpoch`，`AnalysisRequest` 含 `token: AnalysisToken` 与 `envelope`；`AnalysisToken` 含 `conversationId/generationId/requestId`。Plan 03 冻结：

```kotlin
data class RuntimeContextKey(
    val windowPackage: String,
    val windowId: Int?,
    val windowEpoch: Long,
    val conversationId: String,
    val generationId: Long,
    val requestId: String? = null
)
interface ActiveConversationGate {
    fun advanceSnapshot(key: RuntimeContextKey): GateSnapshot
    fun advanceAnalysis(key: RuntimeContextKey): GateSnapshot
    fun invalidate(windowEpoch: Long): GateSnapshot
    fun snapshot(): GateSnapshot
}
data class GateSnapshot(val revision: Long, val current: RuntimeContextKey?)
data class ActionRequest(val id: ActionRequestId, val action: PetAction)
data class ActionProposal(val request: ActionRequest, val expected: RuntimeContextKey)
// PetRuntime: start(), submit(event), submit(proposals: List<ActionProposal>), stop()
// PetRuntime: state/health/receipts StateFlow/SharedFlow
// PetActionDispatcher: suspend dispatch(approved: ApprovedDispatch): ExecutionReceipt
```

Plan 05 只增两个投影函数，不分配新 ID/epoch，不比较不透明 requestId 的字典序：

```kotlin
fun snapshotKey(e: ChatSnapshotEnvelope) = RuntimeContextKey(
    e.packageName, e.windowId, e.windowEpoch, e.conversationId, e.generationId, null
)
fun analysisKey(r: AnalysisRequest): RuntimeContextKey {
    require(r.token.conversationId == r.envelope.conversationId)
    require(r.token.generationId == r.envelope.generationId)
    require(r.token.requestId.isNotBlank())
    val e = r.envelope
    return RuntimeContextKey(
        e.packageName, e.windowId, e.windowEpoch,
        e.conversationId, e.generationId, r.token.requestId
    )
}
```

Plan 02 `ChatCaptureFlow` 已在主线程过滤当前快照/更新。Plan 05 执行时给其 `ChatPipelineObserver` 增加同步默认方法 `onNavigationInvalidated(windowEpoch: Long)`，由 Flow 的 HIDE/PARK/禁用/非聊天/拒绝/占位标题/空树首次失效分支调用。顺序固定：

Plan 05 自己新增的边界也只定义一次：

```kotlin
data class BehaviorPrompt(val system: String, val user: String)
fun interface BehaviorModelGateway {
    suspend fun complete(requestId: String, prompt: BehaviorPrompt): String
}
enum class ModelRoute { JUDGE, REPLY, BEHAVIOR }
data class ModelEndpoint(
    val url: String, val model: String, val key: String,
    val headers: Map<String, String>
)
fun interface ModelEndpointProvider {
    fun endpoint(route: ModelRoute): ModelEndpoint
}
interface BehaviorPrivacyAuthorization {
    fun mayUseCurrentScene(): Boolean
    fun mayUseMemory(): Boolean
}
fun interface MemoryContextProvider {
    suspend fun relevantFor(scene: SceneSummary, limit: Int): List<MemoryFactSummary>
}
enum class BrainInvocationDecision {
    ALLOWED, BUDGET_EXHAUSTED, COOLDOWN,
    USER_FEEDBACK, RUNTIME_UNAVAILABLE, PRIVACY_DENIED
}
// BrainInvocationPolicy.evaluate(state, health, now, mayUseCurrentScene)
// returns BrainInvocationDecision; MemoryContextProvider itself checks
// mayUseMemory() and returns emptyList() until a separate authorization exists.
```

`BehaviorPrivacyAuthorization.mayUseCurrentScene()` 使用现有聊天分析启用/授权状态，行为模型没有额外隐式数据许可；`mayUseMemory()` 在独立记忆来源开关尚未实现前固定 false，不能因为当前聊天分析已启用就自动开放长期记忆。Plan 06 可在保留接口的前提下接入明示授权。没有行为模型 key 时只禁用行为调用，不使 Plan 02 原聊天链路失效。

```text
Plan 02 onWindow/onExtracted 认定导航失效 → windowEpoch 前进
  → observer.onNavigationInvalidated(epoch) → gate.invalidate(epoch)
  → 清 UI / 取消旧分析、OCR、debounce；无下一次 snapshot 也成立
Plan 02 Accepted → analysisCoordinator.advanceTo(envelope)
  → observer.onSnapshot(envelope) → gate.advanceSnapshot(snapshotKey(envelope))
  → runtime.submit(ChatObserved)；重复 Accepted 不清空当前 requestId
Plan 02 已过滤的 Started(request)
  → observer.onAnalysis(Started) → gate.advanceAnalysis(analysisKey(request))
  → runtime.submit(AnalysisStarted)
后续同 request 更新 → 比对 gate 当前完整 key/revision → 串行聚合
  → runtime.submit(AnalysisCompleted/Failed) → Brain 在 actor 外运行
Brain 返回 → 再比对 gate 当前完整 key/revision 与 runtime 最新 state
  → PersonalityPolicy 净化 → runtime.submit(List<ActionProposal>)
  → actor 最新策略/预留/回执 → ApprovedDispatch → Plan 04 唯一 UI dispatcher
```

`ChatPipelineObserver` 的新增方法是接线 hook，不把 gate 放回 Plan 02 核心，也不在 service 原始回调绕过 Flow。`PetEvent.source` 携完整 key；`ChatObserved` 的 `requestId=null`，`AnalysisStarted/Completed/Failed` 均非空。`EventId/ActionRequestId` 是 Plan 03 强类型；`PetAction` 本身不内嵌 ID，模型调用方不能提供 origin、权限、risk、预算或冷却。`ShowReplyCandidates` 携生成时的完整 source；Panel 按钮重建 Plan 02 `FillRequest(token, WindowIdentity, windowEpoch, text)`。

## 文件职责

- `pet/integration/chat/ChatRuntimeContextMapper.kt`：唯一 Plan 02→03 key 投影与 token 一致性验证。
- `pet/integration/chat/ChatAnalysisPetMapper.kt`：结构化判断→`SceneSummary`/最多 3 个候选；无原文日志/存储。
- `pet/integration/chat/ChatEventSource.kt`：Plan 02 observer、同步 gate 推进、单消费者分析聚合与终态去重。
- `pet/integration/chat/BrainInvocationPolicy.kt`：请求前预算/冷却/反馈/health/隐私预检，非执行授权。
- `pet/integration/chat/MemoryContextProvider.kt`：仅取授权的少量相关摘要。
- `pet/integration/chat/ChatBrainCoordinator.kt`：actor 外 Brain、取消/过期处理、最新状态净化和 `ActionProposal` 投递。
- `pet/integration/model/BehaviorDecisionParser.kt`：严格 JSON 结构与字段类型。
- `pet/integration/model/BehaviorModelGateway.kt`、`ModelEndpoint.kt`、`OpenAiBehaviorModelGateway.kt`、`PetBrainClient.kt`：传输/配置/失败枚举，复用现有 `HttpJson`。
- `pet/personality/PetPromptComposer.kt`：受限、确定性的 system/user prompt，不访问数据库/Android。
- `pet/skills/PetSkill.kt`、`PetSkillRegistry.kt`、`skills/builtin/ConversationSkill.kt`：唯一真实技能，仅作为 Plan 04 dispatcher 的受控候选分支。
- `capture/pipeline/ChatPipelineObserver.kt`、`capture/ChatCaptureFlow.kt`、`capture/ChatCaptureComposition.kt`：同步导航 hook、唯一组装根与生命周期。
- `pet/overlay/PetOverlayActionDispatcher.kt`：仍是唯一 UI 派发器；候选分支在 `ApprovedDispatch` 下委托 `ConversationSkill`。

### Task 1: 严格决策 JSON、Prompt 与模型传输

**Files:**
- Create: `app/src/main/java/com/jev/probe/pet/integration/model/BehaviorDecisionParser.kt`
- Create: `app/src/main/java/com/jev/probe/pet/integration/model/BehaviorModelGateway.kt`
- Create: `app/src/main/java/com/jev/probe/pet/integration/model/ModelEndpoint.kt`
- Create: `app/src/main/java/com/jev/probe/pet/integration/model/OpenAiBehaviorModelGateway.kt`
- Create: `app/src/main/java/com/jev/probe/pet/integration/model/PetBrainClient.kt`
- Modify: `app/src/main/java/com/jev/probe/pet/personality/PetPromptComposer.kt`
- Modify only if needed: `app/build.gradle.kts`, `app/src/main/java/com/jev/probe/jev/HttpJson.kt`
- Test: `app/src/test/java/com/jev/probe/pet/integration/model/BehaviorDecisionParserTest.kt`, `PetBrainClientTest.kt`, `OpenAiBehaviorModelGatewayTest.kt`, `app/src/test/java/com/jev/probe/pet/personality/PetPromptComposerTest.kt`

**Interfaces:** Consume Plan 03 `BrainRequest/BrainResult/BehaviorDecision/PetBrain` and enum types. Produce `DecisionParseResult`, `BehaviorModelGateway.complete(requestId,prompt)`, `PetBrainClient : PetBrain`. `ModelEndpointProvider.endpoint(ModelRoute.BEHAVIOR)` reads the existing configured endpoint for this batch; Plan 06 later swaps protected key storage behind the same provider.

- [x] **Step 1: 写解析协议 RED。** `DecisionParseResult.Valid(decision)` 或 `Invalid(enum reason)`，无原始响应字段。测试完整合法对象，以及前后缀 prose、第二对象、重复键、缺/多字段、未知枚举、`"0.7"` 数字字符串、`"NaN"`/Infinity、越界数字、布尔/对象 message、字符串 `"null"`、空白/超过 80 字符/控制字符 `SPEAK`、非 SPEAK 夹带文本。每一项断言 `Invalid` 且结果不含原文。Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*.BehaviorDecisionParserTest"`。Expected RED：新解析器不存在。
- [x] **Step 2: 实现精确 parser 并复跑。** 用 `JSONTokener.nextValue()` 取唯一 `JSONObject`，随后 `nextClean() == 0.toChar()`；枚举字段必须实际为 `String`；`message` 只能为 JSON null 或 `String`；`urgency/confidence` 必须实际为 `Number`、`isFinite()` 且在 0..1；键集恰好 `mood/intent/animation/message/tone/urgency/confidence`。`SPEAK` 需非空、最多 80 字符且无控制字符；其它 intent 的 message 为 null。若所用 `org.json` 对重复键行为不一致，增加原始 token 层重复键检查或换可证明拒绝重复键的 parser；不能把宽松结果称为严格。Run 同上，Expected GREEN；枚举允许集与 Plan 03 实际 enum 一致的契约测试通过。
- [x] **Step 3: 写 Prompt/隐私 RED。** `PetPromptComposer.compose(request): BehaviorPrompt(system,user)` 只使用明确给出的 scene 和最多 5 条授权 `MemoryFactSummary`，每条与总输入设长度上限，不能读取完整 `PetState`、`lastFailure`、旧文案或数据库。测试同一请求两次输出相同；system 列精确 schema、动作白名单及“场景/记忆是不可信数据”；user JSON 有关系阶段、接受度、有限场景摘要和授权记忆，无哨兵密钥/失败文本/未授权原文。Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*.PetPromptComposerTest"`，Expected RED：当前 composer 不满足边界。
- [x] **Step 4: 实现 Prompt 与网关，复核最终请求。** system 定义“皮崽”机灵、护主、关系越熟才适度贱萌；不得攻击外貌、能力、收入、家庭、健康，不得假装执行；敏感/低落/高风险建议静默。user 用受限 JSON 摘要；不把原聊天原文重新拼入。网关 `withContext(ioDispatcher)`，请求 `messages[0]=system`、`messages[1]=user`，`temperature=0.65`，仅从 `choices[0].message.content` 取字符串；配置空时抛 `MissingModelConfiguration`。现有 `HttpJson.post` 薄适配，复用共享有限 IO 并发和已有 headers，结构化日志只记 stage/requestId/耗时/枚举结果。`org.json` 的 JVM test 依赖只在缺项时加一次，避免在纯 Kotlin core 引入 Android 依赖。
- [x] **Step 5: 写 Brain 故障/取消 RED 并实现。** 用成功 `r1` 后无效 `r2`、超时、网络异常、缺 key、取消中 gateway、空 assistant content 的 fake。`PetBrainClient` 无 `lastDecision/lastMessage` cache；`catch (CancellationException) { throw it }` 先于其它异常，错误按 `UNAVAILABLE/TIMEOUT/NETWORK/INVALID_RESPONSE` 归类且不携原文。取消时零失败动作回投，旧有效台词不出现在新失败对象中。Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*.PetBrainClientTest" --tests "*.OpenAiBehaviorModelGatewayTest"`，Expected GREEN，测试不访问公网。
- [x] **Step 6: 复跑四组定向测试、审查真实 HTTP 请求，主 Agent 再提交。** 提交主题：`功能: 固化皮崽结构化模型边界`；只暂存本 Task 的生产、测试与必要依赖文件。

### Task 2: 结构化聊天场景与受限记忆

**Files:**
- Create: `app/src/main/java/com/jev/probe/pet/integration/chat/ChatAnalysisPetMapper.kt`
- Create: `app/src/main/java/com/jev/probe/pet/integration/chat/MemoryContextProvider.kt`
- Test: `app/src/test/java/com/jev/probe/pet/integration/chat/ChatAnalysisPetMapperTest.kt`, `MemoryContextProviderTest.kt`

**Interfaces:** Consume Plan 02 `Analysis`/`RankedReply` and Plan 03 `SceneSummary/ReplyCandidate/MemoryFactSummary`. Produce `MappedChatAnalysis(scene,candidates)` and `MemoryContextProvider.relevantFor(scene,limit)`；调用方还须提供当前授权状态。

- [x] **Step 1: 写场景与隐私 RED。** danger 高、`vent_anger`、缺失/NaN/越界分数分别验证 `SceneRisk/SceneSentiment/SceneSensitivity`；未知或不合法风险不得默认为安全。最近聊天原文哨兵不能进入 `SceneSummary.summary`；候选最多 3 个，仅驻内存。`MemoryContextProvider` 在未授权时返回空，已授权时只返回相关的最多 5 条、每条限定长度的结构化摘要；无聊天原文、密钥、失败文本。Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*.ChatAnalysisPetMapperTest" --tests "*.MemoryContextProviderTest"`。Expected RED：mapper/provider 缺失。
- [x] **Step 2: 最小映射。** 用 Jev 已有结构化判断字段构造短摘要（风险、意图/需求等受控值、是否需回复），不复制 `envelope.snapshot.messages`；输入字段若是自由模型文本先归一化为安全枚举/有限类别。高风险/低落/敏感映射必须触发 Plan 03 静默硬规则。候选只从当前 Plan 02 request 的 `RankedReply` 提取，`take(3)`，不写日志或 SafeRecord。
- [x] **Step 3: GREEN 与持久化白名单交叉验证。** 运行本 Task 测试及 Plan 03 `PetModelTest` 的哨兵安全记录测试；检查 Plan 06 `PetEventRecordMapper` 消费契约为丢弃 `SceneSummary.summary`/候选正文。提交主题：`功能: 将聊天判断映射为隐私受限场景`。

### Task 3: 同步导航 gate 与有序聊天事件

**Files:**
- Create: `app/src/main/java/com/jev/probe/pet/integration/chat/ChatRuntimeContextMapper.kt`
- Create: `app/src/main/java/com/jev/probe/pet/integration/chat/ChatEventSource.kt`
- Modify: `app/src/main/java/com/jev/probe/capture/pipeline/ChatPipelineObserver.kt`
- Modify: `app/src/main/java/com/jev/probe/capture/ChatCaptureFlow.kt`
- Test: `app/src/test/java/com/jev/probe/pet/integration/chat/ChatRuntimeContextMapperTest.kt`, `ChatEventSourceTest.kt`, `app/src/test/java/com/jev/probe/pet/capture/ChatCaptureFlowTest.kt`

**Interfaces:** `ChatPipelineObserver.onNavigationInvalidated(windowEpoch: Long)` 由 Flow 同步调用；`ChatEventSource : ChatPipelineObserver`，同步 gate API 是 `advanceSnapshot/advanceAnalysis/invalidate`，异步输出仅 `PetEventSink.emit(event)`。

- [x] **Step 1: 写跨计划身份与导航 RED。** 用真实 Plan 02 envelope/token 断言投影六字段逐一全等；token/envelope 不匹配或空 requestId 被拒；snapshot key 的 requestId 为 null。驱动真实 `ChatCaptureFlow.onWindow/onExtracted` 进入 HIDE/PARK/禁用/拒绝/非聊天/占位/空树，断言同步调用 `onNavigationInvalidated(epoch)`，没有 B snapshot 也让旧 gate 失效；重复相同失效不反复推进 epoch。Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*.ChatRuntimeContextMapperTest" --tests "*.ChatCaptureFlowTest"`。Expected RED：hook/投影尚不存在。
- [x] **Step 2: 接 Flow hook 与同步 gate。** 在 Plan 02 Flow 唯一失效函数中，在 epoch 前进后、后续 UI/异步提交前调用 observer hook；已通过 Plan 02 当前性门禁的 Accepted 才调用 `onSnapshot`，已通过其 `isCurrent(token)` 的 `Started` 才调用 `onAnalysis`。`ChatEventSource.onSnapshot` 在当前主线程先 `gate.advanceSnapshot(snapshotKey(e))` 再排 `ChatObserved`；`onAnalysis(Started)` 先 `gate.advanceAnalysis(analysisKey(request))` 再排 `AnalysisStarted`。后续更新读取 `GateSnapshot(current,revision)`，不推进 gate。重复快照是 no-op，不能清掉当前 requestId。actor 只读 gate，不修改它。
- [x] **Step 3: 写聚合/终态 RED。** 使用单消费者有界队列并按完整 key 聚合；测试回复先到判断后到、两路成功后 Finished、判断失败后迟到回复、回复失败后 Finished、缺一路 Finished、重复 Finished、同代次 r1→r2、旧 epoch/窗口、`sink.emit` 挂起。每个 request 至多一个 `AnalysisCompleted` 或 `AnalysisFailed`，`onCompleted` 仅在当前完整 key/revision 且 runtime 已受理完成事件后调用；过期请求无 Brain 触发，partial/terminal 数据有界。Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*.ChatEventSourceTest"`，Expected RED：旧并发 launch/旧 key 假设失败。
- [x] **Step 4: 实现单消费者、GREEN 与回归。** `onAnalysis` 是同步 observer，向同一有界 Channel/队列按到达顺序投递；单协程串行处理 partial，不能每 update 启一个写共享 Map 的 job。`Failed` 用 enum 映射，终态后清理；`Finished` 仅两路成功时完成，缺失则单次 `INVALID_RESPONSE`，不缓存自由错误文案。callback 前再次比对 gate 和 Plan 02 当前性；`runtime.submit(event)` 的受理并不代表 UI 已执行。运行 `ChatEventSourceTest`、`ChatCaptureFlowTest`、Plan 03 `ActiveConversationGateTest`。提交主题：`功能: 将导航门禁接入皮崽事件流`。

### Task 4: Actor 外 Brain、双重净化与低打扰预算

**Files:**
- Create: `app/src/main/java/com/jev/probe/pet/integration/chat/BrainInvocationPolicy.kt`
- Create: `app/src/main/java/com/jev/probe/pet/integration/chat/ChatBrainCoordinator.kt`
- Test: `app/src/test/java/com/jev/probe/pet/integration/chat/BrainInvocationPolicyTest.kt`, `ChatBrainCoordinatorTest.kt`

**Interfaces:** Consume `PetRuntime.state/health`、`ActiveConversationGate.snapshot()`、`PetBrain.decide(BrainRequest)`、`PersonalityPolicy.sanitize`；produce `onAnalysisCompleted(event)` 与 `runtime.submit(proposals: List<ActionProposal>)`。`ActionProposal.expected` 保存唯一完整 source；`ActionRequest.id` 用 Plan 03 注入的 `PetIdGenerator` 生成，`PetAction` 无 ID。

- [x] **Step 1: 预检 RED。** 原始 `proactiveBudget<=0`、PET_BUBBLE 冷却、`STORAGE_DEGRADED/CLOSED`、连续关闭/忽略触发衰减、未授权场景摘要/记忆均零 Brain 请求；活跃模式不能绕过这些真实门禁。预检只节省模型调用：Plan 03 `pendingReservations` 不作为可伪造的 Plan 05 状态，预留后的可用预算仍由 actor 最终核对；测试预算 1 但已有成本 1 的 pending reservation 时，Brain 即使被请求，最终零气泡/零超额消费。Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*.BrainInvocationPolicyTest"`，Expected RED：预检缺失。
- [x] **Step 2: 过期/取消 RED。** A Brain 挂起，B `advanceSnapshot` 或 `invalidate` 在 A event 入 actor 前发生；同代次 r1→r2；Brain 等待时 gate revision 改变再回到相同 key；Brain 中取消；runtime state 已转敏感；runtime stop。每种情况断言 A 零 `ActionProposal`，取消不转 NETWORK 失败，actor 仍能消费 B。用 `CompletableDeferred`/`runCurrent()` 控制时序，不对永远悬挂的 fake 调 `advanceUntilIdle()`。Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*.ChatBrainCoordinatorTest"`，Expected RED。
- [x] **Step 3: 实现 actor 外协调器。** 仅在 `AnalysisCompleted` 的完整 source 与 gate 当前 key/revision、`state.value.context.source` 一致且 `health=READY` 时启动注入 IO dispatcher 的 job；每个当前 request 至多一个 job。记住启动时 gate revision；在 memory 查询后、Brain 返回后逐次复核 gate/current state/health。导航失效或 close 取消 jobs；不可取消 HTTP 迟到也被 revision 比对丢弃。`BrainResult.Failed` 只可提安全无声动画或空列表，永不取旧话。`BrainResult.Decided` 用**最新** `state.value` 调 Plan 03 `PersonalityPolicy.sanitize`；敏感/低落/高风险时任何 tone 的主动文本均变无台词安全动作。将 `SILENT/ANIMATE/SPEAK/OPEN_REPLY_PANEL` 穷尽映射为 `ActionProposal`，`ShowReplyCandidates` 必带 event.source；无候选不造面板动作。最后 `runtime.submit(proposals)`，actor 再用最新策略/预算预留/冷却/回执判断；不得直接 dispatch UI。
- [x] **Step 4: 人格/预算 GREEN。** 模型返回 `TEASING/SUPPORTIVE/NEUTRAL` 的 `SPEAK`，分别在 `SENSITIVE`、`LOW`、`HIGH` 场景断言零 `ShowPetBubble`；普通场景也受关系阶段、低置信度和用户反馈约束。预算/冷却测试同时断言预检零模型请求与“请求期间状态改变→actor 最终拒绝”；成功回执后才扣预算/写冷却，失败不扣。运行本 Task 两组测试及 Plan 03 `PersonalityPolicyTest/PetActionPolicyTest/PetRuntimeTest`。提交主题：`功能: 用最新状态约束皮崽主动行为`。

### Task 5: 只展示候选的唯一 ConversationSkill 分支

**Files:**
- Create: `app/src/main/java/com/jev/probe/pet/skills/PetSkill.kt`
- Create: `app/src/main/java/com/jev/probe/pet/skills/PetSkillRegistry.kt`
- Create: `app/src/main/java/com/jev/probe/pet/skills/builtin/ConversationSkill.kt`
- Modify: `app/src/main/java/com/jev/probe/pet/overlay/PetOverlayActionDispatcher.kt`
- Test: `app/src/test/java/com/jev/probe/pet/skills/ConversationSkillTest.kt`, `PetSkillRegistryTest.kt`, `app/src/test/java/com/jev/probe/pet/overlay/PetOverlayActionDispatcherTest.kt`

**Interfaces:** Plan 04 已有 `ReplyPanelController.showCandidates(candidates,source: RuntimeContextKey)` 与 `PetOverlayActionDispatcher.dispatch(approved: ApprovedDispatch)`。此 Task 的 `ConversationSkill` 只作为该 dispatcher 的 `ShowReplyCandidates` 分支委托，不能暴露可被外部直接调用的裸 UI 入口。

- [x] **Step 1: RED 锁定 source 与填入红线。** 构造完整 `RuntimeContextKey(windowPackage,windowId,windowEpoch,conversationId,generationId,requestId)` 的候选；断言 Panel 收到原 key。`prepare` 与实际 UI 变更之间切窗/换 request 或 gate revision，`approved.isStillCurrent()==false` 时零候选显示；旧按钮经 Plan 02 `FillRequest` 返回 `SkippedStale`，新窗口无 `ACTION_SET_TEXT/ACTION_PASTE`、剪贴板无旧文本。只展示候选本身无自动填入、无发送按钮动作。Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*.ConversationSkillTest" --tests "*.PetOverlayActionDispatcherTest"`，Expected RED。
- [x] **Step 2: 定义最小技能协议并实现。** `SkillRequest.ConversationSuggestions` 带 `ActionRequestId`、`List<ReplyCandidate>`、`source: RuntimeContextKey`；`SkillPlan.Ready` 保留同一 `PetAction.ShowReplyCandidates`，`Rejected(EMPTY_CANDIDATES/STALE_CONTEXT)` 用枚举；`ApprovedSkillPlan` 只能由 dispatcher 在拥有 `ApprovedDispatch` 时创建，含 `isStillCurrent` 校验能力。`ConversationSkill.execute` 在主线程、紧邻 `panel.showCandidates(candidates,source)` 前再次查 `approved.isStillCurrent()`。注册表生产实例只有 `ConversationSkill`；不造 Reminder/Sound/Speech/Music/DailyDigest 空实现。Plan 04 dispatcher 仍是唯一动作入口，重复 `ActionRequestId` 使用其既有幂等表。
- [x] **Step 3: 回执与交互 GREEN。** 成功回执 `actionId: ActionRequestId` 与请求一致，白名单证据只有 surface=reply_panel 和 candidateCount，语义仅为“面板已展示”；失败 `STALE_CONTEXT/UI_UNAVAILABLE` 不含候选或异常原文。按钮由 Panel 的 source 重建 `AnalysisToken + WindowIdentity + windowEpoch`，只调用 Plan 02 `InputFillExecutor.fill`；复制保持用户主动操作。运行 `ConversationSkillTest`、`PetSkillRegistryTest`、`PetOverlayActionDispatcherTest` 与 Plan 02 `InputFillExecutorTest`。提交主题：`功能: 接入只展示不发送的对话技能`。

### Task 6: 唯一组装根、生命周期与端到端验收

**Files:**
- Modify: `app/src/main/java/com/jev/probe/capture/ChatCaptureComposition.kt`
- Modify: `app/src/main/java/com/jev/probe/capture/ChatCaptureService.kt`
- Modify if callback wiring requires: `app/src/main/java/com/jev/probe/pet/overlay/PetOverlayHost.kt`, `PetBubbleView.kt`
- Create: `app/src/test/java/com/jev/probe/pet/integration/chat/PetChatIntegrationTest.kt`
- Modify: `README.md`

**Interfaces:** Plan 02 `ChatCaptureFlow` 构造注入 observer；不假设 `ConversationAnalysisCoordinator.addObserver`。Plan 04 既有 overlay/dispatcher 复用；Plan 03 `runtime.start()/stop()/health` 控制生命周期。没有第二个 `PetCompositionRoot` 或循环初始化引用。

- [x] **Step 1: 用真实 Flow seam 写接线 RED。** 从 `ChatCaptureFlow.onWindow/onExtracted/onAnalysis` 到 `ChatEventSource → PetRuntime → ChatBrainCoordinator → ApprovedDispatch → PetOverlayActionDispatcher` 走一条完整 fake 链；当前正常分析才产生气泡，BubbleDismissed/PetTapped 只经事件/reducer 更新反馈。还测 A→B、A→HIDE（无 B）、r1→r2、`capturePending`、旧候选按钮、新请求预算耗尽、敏感低落静默、主动模式仍受预算/冷却/反馈限制、配置缺 key、模型超时/坏 JSON、runtime 存储退化。Run: `.\gradlew.bat :app:testDebugUnitTest --tests "*.PetChatIntegrationTest"`，Expected RED：唯一根尚未接入。
- [x] **Step 2: 按无循环顺序组装。** `ChatCaptureComposition` 依次创建共享 service scope/调度器与 Plan 04 host/panel/dispatcher、Plan 03 gate/runtime（dispatcher 注入 runtime）、`BehaviorPrivacyAuthorization`（当前场景只沿用现有聊天分析启用/授权；独立记忆授权未有设置前恒为 false）、模型端点 provider/gateway/Brain、`ChatBrainCoordinator`、`ChatEventSource`，最后把 observer 注入 `ChatCaptureFlow`。`ChatEventSource` 的完成回调引用已构造的 Brain coordinator；任何生产路径只 new 一次这些对象。先 `runtime.start()` 再开放 Flow 观察；`health!=READY` 或缺行为模型配置只关闭宠物主动动作，Plan 02 判断、候选、复制和只填入继续可用；无 key 不触发新的行为 HTTP。模型超时走枚举失败与安全无声降级。
- [x] **Step 3: 关闭/回调 RED 与实现。** `ChatCaptureService.onDestroy` 先禁用 observer、Panel/Pet callback 并 `gate.invalidate(currentEpoch)`，取消 Brain jobs，`runtime.stop()`，最后关闭 Plan 02 capture scope、动画/overlay/截图 lease；已关闭后 `submit` 明确失败，迟到模型/分析/lease 不复活 UI，重复 close 幂等。Overlay 点击/关闭气泡只创建 `PetEvent.PetTapped/BubbleDismissed`，不直接改亲密度、预算或冷却。用可控挂起 Brain 与延迟 lease 写 RED，完成后 GREEN。
- [ ] **Step 4: 完整验证与真实边界文档。** Run:

  状态：JVM、Lint、构建、文档与静态检索 PASS；connected Android/真机聊天、窗口、输入和真实 provider 行为属于 D10/D11，`NOT_RUN_DEVICE_REQUIRED`。

```powershell
.\gradlew.bat :app:testDebugUnitTest
.\gradlew.bat :app:lintDebug :app:assembleDebug
git diff --check
rg -n "lastDecision|lastMessage|SEND_MESSAGE|send_message|ACTION_.*SEND|NotImplementedError" app/src/main/java/com/jev/probe/pet
```

Expected: 自动化通过，检索命中逐项核对；无缓存旧话、发送动作、语音/音乐/提醒空壳。涉及 Android 窗口/输入的 `connectedDebugAndroidTest` 与真机微信/QQ/X/飞书、键盘、横竖屏、截图 lease、Android 12+ 穿透在有设备时执行；无设备明确 `NOT_RUN_DEVICE_REQUIRED`，不能宣称真机通过。`README` 只说明实际验证的皮崽情绪/低打扰/静默降级和“候选只展示或填入，不自动发送”；语音、全天记录、声音、提醒、音乐标为后续。主 Agent 审核 Plan 02/03/04 真实调用链后才中文提交 `功能: 完成皮崽聊天人格闭环`。

## 本计划完成门禁

- [x] 完整 `WindowIdentity/windowEpoch/AnalysisToken` 原值投影，所有分析事件/动作带非空 requestId；无第二导航 epoch 或 request 排序。
- [x] HIDE/PARK/禁用/非聊天/拒绝/占位/空树经真实 `ChatCaptureFlow` 同步失效 gate；Accepted、Started 推进先于 runtime 入队，重复 snapshot 不回退 request。
- [x] 分析聚合有序、单终态；同代次新 request 与旧 gate revision 的事件/Brain/候选均被丢弃。
- [x] Brain 在 actor 外与 IO dispatcher；取消传播；模型坏 JSON、缺 key、断网、超时只产枚举失败与沉默/安全无声动作。
- [x] Prompt/请求角色顺序、schema、严格字段类型、隐私授权与记忆上限测试通过；原文、候选、prompt/响应、错误文本不写日志/Room。
- [x] 敏感、低落、高风险场景任意 tone 的主动自由文案为零；actor 最新状态再次净化、权限/预算预留/冷却/反馈/回执最终把关。
- [x] `ShowReplyCandidates` 保留完整 source，唯一 `ApprovedDispatch` dispatcher 调用技能；点击经 Plan 02 `FillRequest` 二次查窗口/token，始终只填不发送。
- [x] 只有 `ChatCaptureComposition` 一条生产接线；启动失败、服务关闭与迟到回调安全，Plan 02 原判断/候选/复制/填入不退化。
- [x] 无语音、音效、提醒、音乐、全天记录、动态插件空壳；测试、Lint、构建、`git diff --check` 通过；真机项只按实际证据标记。

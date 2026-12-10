# 皮崽 Pet Runtime 架构设计

- 日期：2026-09-23
- 状态：用户已确认，进入 TDD 实施计划
- 目标仓库：`jev-chat-jarvis`
- 角色名称：皮崽
- 默认唤醒词：皮崽皮崽
- 目标版本：皮崽宠物核心第一阶段

## 1. 目标

把现有“Jev 对话副驾”演进为可扩展的聊天助理电子宠物“皮崽”，同时保留现有聊天分析、候选回复和只填入不发送的能力。

第一阶段交付一个完整、可测试的宠物核心闭环：

1. 修复现有分析链路的异步竞态和服务稳定性问题。
2. 用皮崽素材替换现有蓝色悬浮球，解决遮挡消息和触摸区域过大的问题。
3. 建立情绪、关系、主动行为、人格和动作执行框架。
4. 建立 `PetEvent → PetBrain → PetAction → PetSkill` 扩展骨架。
5. 保存第一阶段必要的本地状态和少量记忆。
6. 为全天行为摘要、提醒、声音、语音唤醒、主动聊天和音乐预留稳定接口，但不在第一阶段假装完成这些能力。

## 2. 用户体验原则

### 2.1 默认存在模式

默认使用“低打扰、场景触发、随叫随到”：

- 皮崽缩在屏幕边缘，只露出部分身体。
- 无声微动作可以正常发生，文字和声音受到严格频率控制。
- 检测到相关聊天、提醒或用户主动触摸时才完整出现。
- 用户可以切换为“活跃陪伴”，获得完整显示、更丰富动作和更高主动频率。
- 勿扰、睡眠和静音属于后续未实现能力；接入后优先级必须高于活跃模式。当前 V1 只用主动预算、冷却和用户反馈衰减控制频率。

### 2.2 人格边界

皮崽的核心性格是“嘴欠但护主，越熟越贱萌”：

- 可以吐槽拖延、熬夜、刷手机过久和忽略提醒。
- 会邀功、得意、小委屈，也会在用户需要时安静陪伴。
- 不攻击外貌、能力、收入、家庭、健康等敏感点。
- 低落、健康风险和紧急场景强制禁用吐槽。
- 用户明确不喜欢某句话或连续关闭气泡后，主动频率与吐槽强度必须下降。
- 主动发言必须基于真实事件或已授权记忆，不得假装知道未记录的事情。

### 2.3 行动权限

| 权限级别 | 行为 | 规则 |
|---|---|---|
| 自动执行 | 表情、动作、探头、短气泡、本地摘要展示 | 当前受敏感场景、用户反馈、冷却和每日预算限制；后续音效/勿扰另行设计 |
| 授权后执行 | 创建提醒、播放或暂停音乐、打开指定应用 | 首次授权后仍校验当前能力和参数 |
| 每次确认 | 发送消息、删除记录、修改系统设置、付费或其它对外操作 | 未确认不得执行 |

模型只能提出动作，程序负责权限、参数、真实状态、幂等和执行证据。

### 2.4 名称与唤醒词

- 用户可见名称固定为“皮崽”。
- 默认语音唤醒词为“皮崽皮崽”，使用四音节降低短词误唤醒。
- 内部包名、接口和数据库继续使用中性的 `pet`，不把品牌名耦合进核心协议。
- 现有素材包名 `xiaoban_v2_assets` 只作为源文件历史标识；导入 Android 后统一使用 `pet_*` 资源前缀。
- 本设计明确语音事件与能力边界；第一阶段产品代码不创建语音空壳，也不占用麦克风。

## 3. 非目标

第一阶段不实现：

- 全天 `UsageStats` 与通知数据采集。
- 每日 AI 总结。
- 精确提醒调度。
- TTS 与完整角色音效系统。
- 持续麦克风监听、唤醒词检测和系统默认助理接管。
- Media3 音乐播放和第三方音乐平台点播。
- 动态安装第三方插件。
- 自动发送聊天消息。
- 连续保存截图、聊天原文或键盘输入。

这些能力后续通过稳定的事件、记忆和技能接口接入，不再改变宠物核心的职责边界。

## 4. 现状与问题

仓库当前没有 JVM 或 Android 测试目录。关键文件规模和职责如下：

| 文件 | 行数 | 主要问题 |
|---|---:|---|
| `capture/ChatCaptureService.kt` | 591 | 生命周期、页面解析、OCR、去重、模型调用、UI 和输入填写混合 |
| `overlay/OverlayController.kt` | 561 | 窗口、手势、业务状态和分析面板混合 |
| `capture/ChatAppAdapter.kt` | 510 | 四个平台适配器混在一个文件 |
| `core/kb/KbStore.kt` | 539 | JSON 存储、联系人、日志、去重和原子写入混合 |
| `SettingsActivity.kt` | 617 | 配置、接口测试和程序化 UI 混合 |
| `core/Prefs.kt` | 286 | 设置、迁移、地址构建和敏感凭据混合 |

已确认的风险：

- 判断与回复异步返回时缺少统一的会话代次隔离，旧结果可能影响新会话。
- 访问节点树、截图、OCR 和部分等待逻辑与主线程边界不清晰。
- `OverlayController` 使用一个根窗口承载宠物入口和大面板，透明区域仍可能占用触摸范围。
- API 密钥使用普通私有偏好设置存储，仍是明文落盘。
- `VisionClient` 主要用于设置页连通测试，未进入运行时 OCR 链路。
- `KeepAliveService` 的真实收益缺少可复现实机证据。
- 无障碍服务使用系统式类名并声明 `isAccessibilityTool=true`，兼容性收益与发布风险被混在一个实现中。

## 5. 无障碍与微信兼容门禁

### 5.1 已知事实

- Android 不要求自定义无障碍服务使用系统类名。标准服务只需继承 `AccessibilityService`，在 Manifest 中声明 intent、`BIND_ACCESSIBILITY_SERVICE` 和配置 metadata。
- `isAccessibilityTool` 默认是 `false`，表示服务是否专门帮助残障人士，不是启用无障碍服务的必要条件。
- 当前项目声称在微信 8.0.78 真机上，普通类名只能得到空根节点，而 `com.google.android.accessibility.selecttospeak.SelectToSpeakService` 可以读取完整聊天节点。
- 仓库保留了测试规格、代码注释和 README 结论，但没有提交原始 A/B dump、logcat 和完整实验报告。

官方参考：

- [Create your own accessibility service](https://developer.android.com/guide/topics/ui/accessibility/views/service)
- [`isAccessibilityTool`](https://developer.android.com/reference/android/R.attr#isAccessibilityTool)
- [Google Play AccessibilityService policy](https://support.google.com/googleplay/android-developer/answer/10964491)

### 5.2 四组实验

第一阶段的第一个真机门禁必须分别控制两个变量：服务类名和 `isAccessibilityTool`。

| 组 | 服务类名 | `isAccessibilityTool` |
|---|---|---:|
| A | 普通项目类名 | `false` |
| B | 普通项目类名 | `true` |
| C | 当前兼容类名 | `false` |
| D | 当前兼容类名 | `true` |

每组使用相同代码、相同 flags 和相同测试页面，并记录：

- 微信版本、设备型号、ROM 和 Android 版本。
- 根节点是否为空、节点总数、有文字节点数。
- 是否可获得会话标题、消息正文、发送方向和输入框。
- `takeScreenshot()` 是否成功。
- OCR 耗时、文字准确率和我方/对方分边准确率。
- 系统设置等普通 App 的基线结果。

测试产物不得包含真实隐私内容。使用专用测试会话，并将文本替换为固定测试句。报告只保留统计和脱敏样例。

### 5.3 决策矩阵

- A 可读：删除兼容类名，使用标准服务和 `isAccessibilityTool=false`。
- A 不可读、C 可读：保留兼容类名，使用 `isAccessibilityTool=false`，并如实披露服务用途。
- 只有 B 或 D 可读：停止自动决定，提交兼容性、隐私和发布风险给用户审核。
- 普通类名只能 OCR：用准确率、延迟、耗电和发布目标进行人工取舍。

在实验完成前保留当前服务，不提前删除兼容路径。测试变体只存在于 debug/probe 配置，正式包不得同时暴露四个服务。

## 6. 总体架构

```text
聊天 / 时间 / 用户交互 / 后续语音、通知与使用情况
                      │
                      ▼
                  PetEvent
                      │
                      ▼
        ┌─────────────────────────┐
        │       PetRuntime        │
        │                         │
        │ PetReducer              │
        │ PetBrain                │
        │ PersonalityPolicy       │
        │ PetActionPolicy         │
        └────────────┬────────────┘
                     │
                     ▼
                 PetAction
                     │
          ┌──────────┼──────────┐
          ▼          ▼          ▼
       宠物 UI     对话面板    PetSkill
                             对话/声音/提醒/音乐
```

依赖方向：

```text
Android integration ──────┐
UI and skills ────────────┼──▶ pet/core interfaces
model and persistence ────┘

pet/core 不反向依赖 Android、WindowManager、网络客户端或数据库实现。
```

## 7. 包结构与职责

```text
com.jev.probe.pet/
├── core/
│   ├── PetEvent.kt
│   ├── PetState.kt
│   ├── PetAction.kt
│   ├── PetReducer.kt
│   └── PetBrain.kt
├── personality/
│   ├── PersonalityPolicy.kt
│   ├── RelationshipState.kt
│   └── PetPromptComposer.kt
├── runtime/
│   ├── PetRuntime.kt
│   ├── PetActionPolicy.kt
│   ├── PetActionDispatcher.kt
│   └── ExecutionReceipt.kt
├── overlay/
│   ├── PetOverlayHost.kt
│   ├── PetSpriteView.kt
│   ├── PetBubbleView.kt
│   └── ReplyPanelController.kt
├── skills/
│   ├── PetSkill.kt
│   ├── PetSkillRegistry.kt
│   └── builtin/
├── memory/
│   ├── PetMemoryRepository.kt
│   └── model/
└── integration/
    └── chat/
        └── ChatEventSource.kt
```

语音阶段开始时再增加 `integration/voice/VoiceSession.kt` 和 `integration/voice/WakeWordEngine.kt`；第一阶段不创建未使用的空文件或占位实现。

核心原则：

- `pet/core` 是纯 Kotlin，可用 JVM 单元测试验证。
- 不引入大型依赖注入框架，由小型 `PetCompositionRoot` 手动组装。
- 单个类只有一个明确职责；发现文件不断增长时优先拆边界，不以工具类继续堆积。
- 第一阶段的技能是类型安全的内置注册表，不提前制造动态插件平台。

## 8. 核心模型

### 8.1 PetEvent

事件是所有外部输入的唯一入口：

```kotlin
sealed interface PetEvent {
    val eventId: String
    val occurredAt: Instant
    val sessionId: String?
    val generationId: Long?
}
```

第一阶段事件包括：

- `ChatObserved`
- `AnalysisStarted`
- `AnalysisCompleted`
- `AnalysisFailed`
- `PetTapped`
- `BubbleDismissed`
- `ModeChanged`

最终 V1 只保留以上七种真实输入；恢复只在 `start()` 内加载快照，不提供可任意覆盖状态的公共事件。真实拖动由 `PetPositionStore` 持久化，不向 runtime 写第二份锚点；勿扰/睡眠时段和前台 App 语义没有产品定义或唯一事件源，均为后续未实现能力，不保留空事件。

后续语音阶段增加 `WakeWordDetected`、`VoiceSessionStarted`、`VoiceTranscriptReady`、`VoiceSessionFailed` 和 `VoiceSessionStopped`。事件来源只产生事件，不直接控制 UI 或执行技能。

### 8.2 PetState

```kotlin
data class PetState(
    val presenceMode: PresenceMode,
    val mood: PetMood,
    val energy: Float,
    val intimacy: Int,
    val activity: PetActivity,
    val lastInteractionAt: Instant?,
    val proactiveBudget: Int,
    val cooldowns: Map<ActionType, Instant>,
    val context: PetContext
)
```

`PetState` 是不可变值。`PetReducer` 对同一事件序列必须得到可复现结果。时间和随机数通过接口注入。

### 8.3 PetAction

第一阶段动作包括：

- `PlayAnimation`
- `ShowPetBubble`
- `HidePetBubble`
- `SetOverlayPresence`
- `OpenReplyPanel`
- `ShowReplyCandidates`
- `RequestConfirmation`
- `PersistState`
- `NoAction`

后续声音、提醒和音乐仍通过同一动作协议进入技能执行器。

### 8.4 ExecutionReceipt

所有外部动作必须返回执行回执：

```kotlin
sealed interface ExecutionReceipt {
    val actionId: String

    data class Succeeded(
        override val actionId: String,
        val evidence: Map<String, String>
    ) : ExecutionReceipt

    data class Failed(
        override val actionId: String,
        val reason: FailureReason,
        val retryable: Boolean
    ) : ExecutionReceipt
}
```

只有 `Succeeded` 可以把“已执行”写入记忆。模型文本、按钮点击意图和待执行计划都不是成功证据。

## 9. 事件处理与并发

`PetRuntime` 使用单一顺序事件队列处理状态变更，避免多个回调同时改状态。

聊天分析流程：

```text
ChatSnapshot
   │ 分配 conversationId + generationId + requestId
   ▼
ConversationAnalysisCoordinator
   ├── 判断请求
   └── 回复候选请求
            │
            ▼
仅当前 conversationId/generationId 可提交结果
            │
            ▼
AnalysisCompleted / AnalysisFailed
```

规则：

- 新会话出现时增加 `generationId`，取消可取消的旧任务。
- 无法取消的旧请求可以返回，但提交前必须再次校验代次。
- 判断和回复可以并行，但 UI 只消费同一代次的数据。
- 失败以结构化状态保存，不把失败文案放回模型历史。
- Android 主线程只更新 View 和 WindowManager；节点遍历、OCR、数据库和网络在专用调度器执行。

## 10. 行为与人格决策

```text
PetEvent
   ↓
PetReducer 更新确定性状态
   ↓
PetActionPolicy 判断权限、敏感场景、用户反馈、冷却、预算
   ↓
需要语义时调用 PetBrain
   ↓
结构化 BehaviorDecision
   ↓
校验后生成 PetAction
```

模型负责：

- 理解聊天语义和当前场景。
- 在允许范围内选择表达意图。
- 生成自然、贱萌但有分寸的文案。
- 建议动作，不直接执行。

程序负责：

- 会话代次、权限、敏感场景、用户反馈、冷却和每日预算。
- 低落与敏感场景禁用吐槽。
- 动作参数、真实对象、幂等和执行证据。
- 模型输出 schema 校验与失败降级。

模型响应使用结构化协议：

```json
{
  "mood": "MISCHIEVOUS",
  "action": "SPEAK",
  "animation": "proud",
  "message": "提醒是我叫的，完成是你蒙的，配合得不错。",
  "urgency": 0.25,
  "confidence": 0.88
}
```

模型不可用时只执行安全动画或保持安静，不复用上一轮台词。

## 11. 主动行为控制

主动行为由三个门共同约束：

1. 每日主动预算。
2. 行为分类冷却时间。
3. 用户反馈衰减。

低打扰和活跃陪伴使用相同逻辑，只切换参数：

| 行为 | 低打扰 | 活跃陪伴 |
|---|---:|---:|
| 主动文字 | 较少 | 较多 |
| 无声微动作 | 正常 | 丰富 |
| 主动声音 | 默认关闭或极少 | 用户可开启 |
| 冷却时间 | 较长 | 较短 |
| 边缘缩进 | 默认 | 可完整显示 |
| 夜间行为 | 尚未实现 | 尚未实现；后续接入勿扰/睡眠设置后再定义 |

连续关闭、明确不喜欢或长时间无回应都会降低主动强度。用户主动点击皮崽会恢复互动意愿，但不会绕过权限。

## 12. 动画与素材

角色素材从 `xiaoban_v2_assets` 导入 Android 资源，并保持独立文件。素材映射集中在 `PetAnimationCatalog`，状态机不得直接拼接资源名。

示例映射：

```text
IDLE          → emotions/idle.png
CURIOUS       → emotions/notice.png
THINKING      → actions/think/*
MISCHIEVOUS   → emotions/gossip.png
PROUD         → emotions/proud.png
CONCERNED     → emotions/warning.png
SLEEPING      → actions/sleep/*
```

规则：

- 角色统一以脚底锚点定位，切帧不能上下跳动。
- 动作播放器只负责帧、时序、循环和完成回调，不判断业务情绪。
- 无动作时使用静态情绪图，避免持续动画耗电。
- 资源导入后程序化校验尺寸、透明通道、缺失文件和 manifest 映射。

## 13. 悬浮窗设计

现有单根窗口拆成两个独立窗口：

### 13.1 PetOverlayHost

- 只承载宠物图片和紧贴角色的触摸区域。
- 支持拖动、边缘吸附、部分缩进、完整显示和位置持久化。
- 不用透明大容器占据聊天区域。
- 截图前可暂时隐藏，截图完成或失败后必须恢复。

### 13.2 ReplyPanelController

- 用户点击或明确分析场景时才展开。
- 展示判断、风险、候选回复和填入操作。
- 面板关闭后释放大面积窗口区域。
- 不保存宠物情绪状态，只渲染传入的 UI model。

横竖屏、软键盘、系统手势区和可用屏幕变化都通过统一的 `OverlayBoundsResolver` 计算，不在手势回调中散落常量。

## 14. 记忆与隐私边界

### 14.1 默认边界

- 不持续保存屏幕截图。
- 不记录键盘输入。
- 不默认保存聊天原文。
- 默认只保存本地结构化摘要。
- 每类来源都有独立开关和清除入口。
- 默认不上传全天记录；只有用户明确允许的摘要可以进入模型上下文。

### 14.2 分层记忆

```text
WorkingMemory  当前聊天、当前情绪和最近事件
EpisodicMemory 最近互动、提醒执行和结构化事件
DailyDigest    当日统计与摘要（后续阶段）
ProfileMemory  称呼、偏好、作息、吐槽接受度和长期目标
```

`PetBrain` 只能通过 `MemoryContextProvider` 按意图读取少量相关上下文，不能直接查询整个数据库。

### 14.3 未来活动账本

后续统一使用：

```kotlin
data class ActivityEvent(
    val id: EventId,
    val type: ActivityEventType,
    val source: EventSource,
    val occurredAt: Instant,
    val duration: Duration?,
    val summary: String?,
    val sensitivity: Sensitivity,
    val retention: RetentionPolicy,
    val evidence: EventEvidence
)
```

数据进入顺序固定为 `EventNormalizer → PrivacyFilter → PetMemoryRepository`。删除明细时必须同步处理由它派生的摘要和长期事实。

### 14.4 存储方案

第一阶段引入一个 Room `AppDatabase`，统一承载现有知识库数据和宠物状态，避免形成两个长期并存的数据系统。

初始表包括：

- `knowledge_note`
- `contact`
- `chat_log`
- `pet_state`
- `pet_event`
- `memory_fact`

现有 JSON 数据通过 `LegacyKbImporter` 一次性导入：

1. 先复制原文件为迁移备份。
2. 在事务中导入。
3. 校验笔记、联系人和日志数量。
4. 成功后切换读取路径。
5. 迁移失败继续使用旧数据并向用户显示可恢复错误。

`LegacyKbImporter` 在仍需支持旧版本升级期间属于有效兼容代码，不按死代码删除；支持窗口结束后连同旧格式测试一起移除。

敏感凭据从普通偏好设置迁移到由 Android Keystore 保护的 `SecretStore`。普通设置继续使用轻量设置存储，不与密钥接口混合。

## 15. PetSkill 扩展

```kotlin
interface PetSkill {
    val descriptor: SkillDescriptor

    suspend fun prepare(
        request: SkillRequest,
        context: SkillContext
    ): SkillPlan

    suspend fun execute(
        plan: ApprovedSkillPlan
    ): ExecutionReceipt
}
```

技能必须声明：

- 能力和简短工具描述。
- 所需权限。
- 是否需要每次确认。
- 是否支持取消与重试。
- 成功和失败证据。

`PetSkillRegistry` 根据当前意图、授权和设备能力只向模型暴露少量候选技能，避免一次性塞入全部工具。

规划中的内置技能：

- `ConversationSkill`
- `ReminderSkill`
- `SoundSkill`
- `SpeechSkill`
- `MusicSkill`
- `DailyDigestSkill`

第一阶段只实现宠物核心需要的最小 `ConversationSkill` 桥接，其余保留接口与验收定义，不创建空壳实现。

## 16. 后续语音、提醒、声音和音乐边界

### 16.1 提醒

- 普通周期任务和每日摘要使用 WorkManager。
- 真正需要精确时间的用户提醒使用 AlarmManager，并在执行前检查特殊访问权限。
- 触发时系统通知是可靠入口；皮崽当前可显示且不在勿扰状态时再同步表现。
- 重启、权限变化和升级后从数据库恢复有效任务。

### 16.2 语音输入与唤醒

语音能力分为三级，逐级启用：

1. **点击说话**：用户点击或长按皮崽后启动一次 `VoiceSession`。这是默认语音入口，结束后立即释放麦克风。
2. **本地持续唤醒**：用户在可见界面主动开启后，麦克风前台服务只在本地检测“皮崽皮崽”。命中后才启动完整语音识别。
3. **系统默认助理模式**：实现 `VoiceInteractionService`，仅供愿意把皮崽设为系统默认数字助理的用户启用；不能静默替换现有默认助理。

统一流程：

```text
WakeWordEngine（本地）
        ↓
VoiceSession
        ↓
ASR
        ↓
PetEvent.VoiceTranscriptReady
        ↓
PetBrain → PetSkill
```

约束：

- 持续唤醒默认关闭，首次开启时单独解释耗电、麦克风和前台通知。
- Android 14 及以上使用麦克风前台服务时声明 `microphone` 类型、`FOREGROUND_SERVICE_MICROPHONE` 和 `RECORD_AUDIO`，并从用户可见状态启动。
- 麦克风使用期间始终显示系统前台通知和 App 内状态，提供一键暂停。
- 唤醒词检测在本地完成；唤醒前音频只存在于内存环形缓冲区，不保存、不上传。
- 唤醒后的转写若使用云端 ASR，必须在设置中单独说明并获得授权；本地 ASR 与云端 ASR 实现同一接口。
- 勿扰模式可以限制语音播报，但用户主动唤醒仍可得到无声气泡反馈。
- 麦克风权限撤销、服务终止、通话占用或音频初始化失败都必须关闭会话并产生结构化失败事件。
- 本文只规定语音事件和接口契约；第一阶段产品代码不创建语音空壳，也不选择或引入唤醒词 SDK。实现唤醒能力前必须完成独立设计、基准测试和隐私评审。

官方约束参考：

- [VoiceInteractionService](https://developer.android.com/reference/android/service/voice/VoiceInteractionService)
- [Android 14 microphone foreground service](https://developer.android.com/about/versions/14/changes/fgs-types-required)
- [Background foreground-service restrictions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)

### 16.3 声音输出

- `SoundSkill` 使用 SoundPool 播放极短角色音效。
- `SpeechSkill` 使用系统 TextToSpeech。
- 所有声音经过 `AudioPolicy`，服从勿扰、静音、音频焦点和主动预算。

### 16.4 音乐

- 控制其它 App 已公开的活动媒体会话时使用 `MediaSessionManager`。
- 播放皮崽拥有的本地或授权音频时使用 Media3。
- 指定平台歌曲点播必须使用该平台真实可用的公开 API、深链或适配器，不声明不存在的通用能力。

## 17. 现有代码迁移

### 17.1 聊天捕获

`ChatCaptureService` 最终缩减为生命周期和 Android API 入口。业务迁移到：

```text
capture/source/AccessibilityEventSource
capture/pipeline/ChatSnapshotPipeline
capture/pipeline/ConversationAnalysisCoordinator
capture/input/InputFillExecutor
capture/ocr/OcrCaptureCoordinator
```

微信、QQ、飞书和 X 适配器拆成独立文件。新链路通过测试后删除旧方法，不保留两套流程。

### 17.2 悬浮窗口

新窗口通过回归与真机测试后删除 `OverlayController.kt`，不采用改名保留旧实现的方式。

### 17.3 设置与客户端

- `Prefs` 拆成普通设置、密钥存储和端点配置。
- `JevClient` 若重构后只剩无状态转发，则删除并直接依赖职责明确的接口。
- `VisionClient` 要么进入正式能力并获得测试，要么删除运行时无效设置和代码。
- `KeepAliveService` 通过目标 ROM 的前后台存活实验决定去留，不能凭感觉删除，也不能无证据长期保留。

## 18. TDD 与测试组织

测试统一放在：

```text
app/src/test/java/com/jev/probe/pet/
├── core/
├── personality/
├── runtime/
├── skills/
└── fixtures/

app/src/androidTest/java/com/jev/probe/pet/
```

有效回归测试是产品代码的一部分，不在开发结束后删除。被删除功能对应的测试和 fixture 同步删除。

关键测试：

- 同一事件序列产生相同状态。
- 新代次使旧判断和旧回复失效。
- 主动预算、冷却和连续忽略能阻止过度主动发言；勿扰时段属于后续阶段，接入后需另补边界测试。
- 连续忽略降低主动频率。
- 低落场景不允许贱萌吐槽。
- 活跃模式不能绕过权限。
- 执行失败不能记成成功。
- 模型失败不能复用旧台词。
- 数据迁移前后数量和关联一致。
- 悬浮窗口关闭后不再占据大面积触摸区域。
- 截图成功、失败和超时都恢复宠物窗口。

后续语音阶段增加：

- 点击说话结束后立即释放麦克风。
- 未命中唤醒词时不创建语音会话。
- 唤醒前音频不写入文件、不进入网络客户端。
- 同一次唤醒只创建一个 `VoiceSession`。
- 麦克风权限撤销和前台服务启动失败时安全停止并给出可操作提示。
- 勿扰状态下主动唤醒默认使用无声气泡反馈。

每一批遵循：

1. 写出能复现目标或缺陷的失败测试。
2. 运行并确认测试因正确原因失败。
3. 写最小正确实现。
4. 运行定向测试。
5. 重构并运行完整回归。

## 19. 日志与错误处理

关键流程使用结构化字段：

- `stage`
- `requestId`
- `conversationId`
- `generationId`
- `eventId`
- `actionId`
- `durationMs`
- `result`
- `failureReason`

日志不得包含聊天原文、完整 API Key、通知正文或未脱敏个人数据。生产环境默认关闭详细调试日志。

用户错误提示只说明可采取的动作，不暴露内部类名、模型供应商、堆栈和路径。可重试失败进入结构化状态，不把旧失败文本注入下一轮模型上下文。

## 20. 实施批次

每批形成独立中文提交，可单独构建和回滚。

### 批次 A：兼容探针与测试基线

- 建立 JVM/Android 测试基础。
- 完成四组无障碍真机实验工具和脱敏报告格式。
- 为聊天签名、OCR 分组、上下文和回复流程补回归测试。
- 不改变正式包用户行为。

### 批次 B：聊天链路拆分

- 拆分捕获、OCR、分析协调器和输入填写。
- 加入 `conversationId/generationId/requestId`。
- 明确主线程与后台调度边界。
- 保持只填入、不发送。

### 批次 C：Pet Runtime

- 先实现纯 Kotlin 测试。
- 完成事件、状态、Reducer、权限策略、运行时、回执和人格规则。
- 不依赖悬浮 UI 即可完整验证。

### 批次 D：宠物窗口与素材

- 导入并验证独立 PNG。
- 实现动作播放器、边缘缩进、拖动和双窗口结构。
- 设置低打扰与活跃陪伴。
- 新窗口稳定后删除旧 `OverlayController`。

### 批次 E：聊天与人格集成

- 把聊天分析转换为宠物事件。
- 用结构化决策驱动情绪、动作和气泡。
- 接入关系阶段、主动预算、冷却与反馈衰减。

### 批次 F：存储、安全与清理

- 建立 Room 数据库并迁移知识库。
- 拆分设置与密钥存储。
- 审核 `VisionClient`、`KeepAliveService`、旧设置和资源。
- 删除确认被替代的代码和无引用资源。

## 21. Subagent 协作边界

进入实施后可以并行：

- Pet Runtime 与纯 Kotlin 测试。
- 宠物窗口、素材和动作播放器。
- 聊天链路拆分及竞态测试。

主 Agent 负责：

- 公共接口和任务边界。
- 审阅每个 subagent 的 diff。
- 重新运行测试和检查真实调用链。
- 处理冲突与集成。
- 最终验收与交付结论。

Subagent 的完成声明不作为验收证据。

## 22. 清洁规则

- 临时脚本、接触表、实验素材和调试日志不提交。
- 中间文件放在仓库外或 `build/`，完成后清理。
- 新实现通过后删除被替代旧实现，不保留长期双路径。
- 删除前检查调用点、资源、Manifest、数据迁移和回归测试。
- 不创建空壳接口实现、未使用抽象层和“以后可能有用”的工具类。
- 提交前检查 Git 未跟踪文件、Android Lint 未使用资源和调试开关。

## 23. 验收标准

第一阶段必须同时满足：

1. 四组无障碍实验产出可审计的脱敏报告，并按决策矩阵确定正式方案。
2. 皮崽默认缩在边缘，不覆盖聊天消息的大面积区域。
3. 可切换完整显示与活跃陪伴模式。
4. 16 个情绪和 6 组动作按状态正确显示，无拉伸、跳锚点和透明杂边。
5. 新旧会话连续切换时，旧模型结果不能覆盖新会话。
6. OCR、数据库、模型请求和动画不阻塞主线程。
7. 现有聊天分析、候选回复、复制和填入保持可用。
8. 主动文字受每日预算、冷却和用户反馈衰减约束。
9. 连续忽略后主动频率下降。
10. 高风险动作不能绕过确认。
11. App 或服务重启后模式和必要状态可以恢复。
12. 数据迁移前后记录数量和关联一致，失败可恢复。
13. 单元测试、Android 测试、构建、Lint 和 `git diff --check` 通过。
14. 仓库没有一次性中间文件、确认无用资源或重复旧实现。
15. 有真机证据时完成微信页面、键盘、横竖屏、锁屏恢复和长时间运行检查；没有真机证据时不得宣称真机验收完成。

## 24. 回滚

- 每批是独立可构建提交，优先回退单批。
- 删除旧窗口或旧流程前，替代链路必须通过回归和真机检查。
- 数据迁移先备份，再导入和校验；失败继续读取旧数据。
- 无障碍正式方案只有在四组实验后切换。
- 不推送远端、不发布 APK，除非用户完成审核并明确要求。

## 25. 后续阶段

宠物核心稳定后，按独立设计与实施周期依次增加：

1. 点击说话与一次性语音会话。
2. 本地唤醒词“皮崽皮崽”，再评估系统默认助理模式。
3. 本地活动账本与分类权限开关。
4. 每日摘要和可编辑长期记忆。
5. 提醒与任务闭环。
6. 短音效、TTS 和声音人格。
7. 媒体控制和皮崽自有音乐播放。
8. 在真实第三方扩展需求出现后评估动态插件机制。

每一阶段复用现有 `PetEvent`、`PetMemoryRepository`、`PetActionPolicy` 和 `PetSkill`，不得绕过权限与执行回执。

# 皮崽持久化、安全迁移与代码清理 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 用单一 Room 数据库原子保存知识库和 Plan 03 运行时快照，把三类模型密钥安全迁入 Android Keystore，并依据引用和真机证据清理旧路径。

**Architecture:** 知识库在 `LEGACY/MIGRATING/ROOM/RECOVERY` 四种独占模式中运行。迁移先锁住旧写入，在 `noBackupFilesDir` 生成不可变、逐文件哈希的备份，再从该备份解析；六表 Room 事务同时写数据、关系校验结果与完成标记，启动时只以库内标记决定来源。宠物持久化仅实现 Plan 03 的 `load()/commit(SafeCommitBatch)`。端点和三份 Keystore 密文共用一个原子模型配置快照，旧 SharedPreferences 明文仅在三密钥回读成功后一次提交删除。

**Tech Stack:** Kotlin 1.9.24、Android SDK 35（minSdk 30）、Room 2.6.1、Kotlin Coroutines 1.8.1、Android Keystore AES-GCM、Android `AtomicFile`、JUnit 4.13.2、AndroidX Test、现有 `org.json`。

**Spec:** `docs/superpowers/specs/2026-09-23-pizai-pet-runtime-design.md`

> **执行状态（2026-10-08）：** `[x]` 表示实现和自动/静态门禁已有证据；`[ ]` 保留给 D02–D09/D12 的真机、OEM 恢复、Keystore/进程死亡或安装升级验收。D1 HTTPS 策略和 D3 发布集成仍待用户决定。

## Global Constraints

- 只在 Plan 01–05 的接口、回归和集成冻结后执行；Plan 02 当前未跟踪文件属于其它工作，不纳入本计划清理或提交。
- Room 产品表恰好 `knowledge_note/contact/chat_log/pet_state/pet_event/memory_fact` 六张；Room 自带元数据表不计作产品表；导出并提交由编译器生成的 `app/schemas/`。
- 不使用 `fallbackToDestructiveMigration` 或 `allowMainThreadQueries`；已完成迁移的 Room 损坏时进入恢复态，绝不读过期 JSON。
- Plan 03 `PetMemoryRepository` 是唯一宠物写入口：`load(): RuntimeSnapshot?` 与 `commit(SafeCommitBatch): PersistResult`。不得增加 `saveRuntimeState/appendEvent/appendReceipt` 旁路。
- 不默认保存新聊天原文、截图、键盘输入、模型请求/输出或通知文本。既有 opt-in 聊天历史可迁移；新 `chat_log` 写入仍服从 `contextEnabled`。
- `SafeEventRecord/SafeReceiptRecord` 只由 Plan 03 白名单 mapper 产生；Room 不接受原始 `PetEvent`、`ExecutionReceipt.evidence` 或任意自由 payload。
- 备份和密文位于应用私有 `noBackupFilesDir`；Manifest 保持 `allowBackup=false`，审查 Android 12+ 设备传输规则；`noBackup` 不等于加密。
- 旧 JSON 损坏时不得调用会重命名文件的当前 `KbStore.readJsonArray`；失败不修改源文件、不双写、不以空数据覆盖。
- 模型配置迁移涵盖 `judge_key/reply_key/vision_key`，`openrouter_key` 为 judge 旧回退。三份配置值加密、写入、解密回读全部成功后，才在同一个 legacy prefs `Editor.commit()` 中删除四个明文 key 并写完成 marker。
- 数据库、文件、Keystore 和网络都在后台；Activity/Service 的 scope 生命周期结束须取消。生产日志按级别只写结构化阶段、opaque ID、计数、耗时和安全原因。
- 删除代码/资源/依赖前先核对调用、迁移需求和回归。无真机 A/B 证据时保留 `KeepAliveService`；无四组兼容证据时保留当前 `SelectToSpeakService` 与 `config_disguised`。
- 不推送、不发布 APK。迁移备份是恢复资产；只清理由本任务创建且确认无用的 staging、scratch、测试数据库、实验日志。

## 冻结接口与状态机

```kotlin
// 来自 Plan 03；Plan 06 只实现，不能重定义。
interface PetMemoryRepository {
    suspend fun load(): RuntimeSnapshot?
    suspend fun commit(batch: SafeCommitBatch): PersistResult
}
data class SafeCommitBatch(
    val version: Long,
    val snapshot: RuntimeSnapshot,
    val events: List<SafeEventRecord>,
    val receipts: List<SafeReceiptRecord>
)
// RuntimeSnapshot 必须往返 state/version/recentEventIds[<=256]/
// recentActionIds[<=256]/pendingReservations。

enum class KnowledgeMode { LEGACY, MIGRATING, ROOM, RECOVERY }
sealed interface KnowledgeAvailability {
    data object ReadyLegacy : KnowledgeAvailability
    data object ReadyRoom : KnowledgeAvailability
    data class RecoverableFailure(val reason: MigrationFailure) : KnowledgeAvailability
}
interface KnowledgeRepository {
    suspend fun notes(): List<Note>
    suspend fun note(id: String): Note?
    suspend fun saveNote(note: Note): Boolean
    suspend fun deleteNote(id: String): Boolean
    suspend fun contacts(): List<Contact>
    suspend fun contact(id: String): Contact?
    suspend fun saveContact(contact: Contact): Boolean
    suspend fun deleteContact(id: String): Boolean
    suspend fun findContact(title: String, appPackage: String): Contact?
    suspend fun saveOrMergeContact(title: String, appPackage: String): String
    suspend fun appendLog(contactId: String, entries: List<LogEntry>, screenBatch: Boolean): Boolean
    suspend fun recentLog(contactId: String, limit: Int): List<LogEntry>
    suspend fun logSize(contactId: String): Int
    suspend fun clearLog(contactId: String): Boolean
    suspend fun counts(): KbCounts
}
interface KnowledgeRouter : KnowledgeRepository {
    val availability: StateFlow<KnowledgeAvailability>
    suspend fun migrateIfNeeded(): MigrationResult
}
```

`KnowledgeRouter` 为应用范围唯一实例。业务操作在模式读锁中固定一个 repository；迁移持写锁等待在途 legacy 操作结束，期间拒绝/挂起新写入。Room 与 legacy 任一时刻仅一个可写，切换前不向外暴露 `ROOM`。当前应用单进程；若加入独立进程，必须先加跨进程锁再启用该路径。

| 启动/迁移状态 | 唯一可写来源 | 下一步 |
|---|---|---|
| Room 标记已完成且库可校验 | Room | `ROOM`，绝不回退 JSON |
| 未完成、源有效 | legacy | 锁写入→备份→从备份解析→同一 Room 事务导入并标记→`ROOM` |
| 未完成、源损坏/备份失败 | 安全 legacy adapter 的可读部分 | `RECOVERY`，拒绝会覆盖损坏数据的写入，保留原件 |
| Room 事务已提交、进程死于 UI 切换前 | Room | 重启由库内 marker 直接判定 `ROOM` |
| Room 文件存在但无法打开、已完成库损坏或降级 | 无写入 | `RECOVERY`，保全 DB/WAL/SHM；即使 marker 因损坏不可读也不能用旧 JSON 复活数据 |

`pet_state` singleton 同时保存独立列 `knowledgeImportVersion/knowledgeImportHash/knowledgeImportSchemaVersion`、`wipePhase` 与可空的运行时快照列。知识导入事务只更新 import 列；Plan 03 `commit` 只更新 runtime 列，二者不得 `REPLACE` 整行覆盖对方。完成 marker 与导入行在同一个 Room `withTransaction` 中提交；不再使用 SharedPreferences `knowledge_migration_version`。schema v1 之后的结构变化仅经显式 Room `Migration`。

## Review Focus

- 第二/第三个密钥写入失败、别名丢失或进程终止：三个旧原值仍可读、marker 未完成，新配置不会半生效；Task 4 RED。
- JSON 复制期间旧写入、源变化、损坏/孤儿/同总数换关联：备份与导入一致，失败保留每个源文件 hash；Task 2 RED。
- marker 提交前后进程终止、两处入口同时读写：重启只选一个来源，不重复日志、不丢新写入；Task 2/3 RED。
- Plan 03 预留 ack 前崩溃或写回执失败：批次整体回滚、旧版本不覆盖新版本、预算不超发；Task 1 RED。
- 清空中途进程终止、残留 backup 或存储 worker 迟到：数据不复活，未清完时不报成功；Task 6 RED。

---

### Task 1: 六表 Room schema 与 Plan 03 原子批次

**Files:**
- Modify: `build.gradle.kts`、`app/build.gradle.kts`
- Create: `app/src/main/java/com/jev/probe/pet/memory/db/AppDatabase.kt`、`KnowledgeDao.kt`、`PetMemoryDao.kt`、`SafeSnapshotCodec.kt`
- Create: `app/src/main/java/com/jev/probe/pet/memory/db/entity/{KnowledgeNoteEntity,ContactEntity,ChatLogEntity,PetStateEntity,PetEventEntity,MemoryFactEntity}.kt`
- Create: `app/src/main/java/com/jev/probe/pet/memory/RoomPetMemoryRepository.kt`
- Test: `app/src/androidTest/java/com/jev/probe/pet/memory/db/{AppDatabaseTest,RoomPetMemoryRepositoryTest}.kt`
- Generated: `app/schemas/com.jev.probe.pet.memory.db.AppDatabase/1.json`

**Interfaces:** 消费 Plan 03 的 `RuntimeSnapshot/SafeCommitBatch/PersistResult` 和白名单记录；产出唯一 `RoomPetMemoryRepository : PetMemoryRepository`。与旧计划样例不同，不定义 `saveRuntimeState`、`appendEvent(PetEvent)`、`appendReceipt(ExecutionReceipt)`。

- [x] **Step 1: 写 RED 并运行。** `AppDatabaseTest` 断言六产品表、`chat_log.contactId` 外键、`ON DELETE CASCADE`、索引、`PRAGMA foreign_key_check`；`RoomPetMemoryRepositoryTest` 用测试 DB 注入第 2 条安全回执插入异常，比较事务前后 state/version/预留/两 ID 窗口/事件和回执完全相同。再写 v2 成功后 v1 拒绝、同 v2 重试幂等、256 上限、损坏 enum/JSON 返回结构化失败、含聊天正文/候选/Key/错误正文的哨兵永不出现在六表或 DB 文件。执行 `./gradlew.bat :app:compileDebugAndroidTestKotlin`，预期因类型/DB 缺失而失败；设备可用后执行定向 `connectedDebugAndroidTest`，设备缺失记录 `NOT_RUN_DEVICE_REQUIRED`。
- [x] **Step 2: 增加 Room 依赖与精确 schema。** 根插件增加 `org.jetbrains.kotlin.kapt` 1.9.24；App 加 `room-runtime/room-ktx/room-compiler/room-testing` 2.6.1，设置 `room.schemaLocation=$projectDir/schemas`。实体保留旧 Note/Contact/LogEntry 每个字段（含 `lastScreenKeysJson`、日志原文仅用于已授权历史）、`memory_fact` 最小字段。安全事件实体采用 `recordKind/eventOrActionId/eventType/actionType/result/failureReason/occurredAt/opaqueSourceId/safePayloadJson`，主键为 `(recordKind,eventOrActionId)`，避免 EventId 与 ActionRequestId 同值碰撞；`safePayloadJson` 仅由固定字段 codec 生成，不接收调用方字符串。PetState 实体保存 nullable runtime snapshot、单调版本、两个最多 256 ID 列表及 pending reservations，另有独立 import/wipe 元数据列。引用 Plan 03 原枚举，不复制完整 `PetEvent` 或自由 evidence。
- [x] **Step 3: 实现一个事务。** `commit(batch)` 先校验 `batch.version == batch.snapshot.version`、ID 长度/唯一性、白名单记录和预留字段；在 `database.withTransaction` 中读取旧版本，只有新版本严格更大才写 runtime 列并插入安全事件/回执；同版本相同内容可返回 `AlreadyCommitted`，不同内容返回冲突，旧版本返回 `StaleVersion`。最后读取回验同一事务内版本与记录数；抛错整体回滚。 `load()` 严格解码并归一化 Plan 03 允许的数值，未知 enum/损坏 JSON 不写默认状态覆盖。Room DAO 仅 repository 内使用，生产组合根不暴露裸 DAO。
- [ ] **Step 4: 运行定向及生成 schema。** `./gradlew.bat :app:compileDebugKotlin :app:compileDebugAndroidTestKotlin`；有设备时运行上述两个 Android tests；确认生成的 `1.json` 非空且只含六产品表。审查 `git diff --check`，只提交 Task 1 的代码、测试和生成 schema，中文提交由主 Agent 审核。
  - 状态：编译、schema 与 Git 门禁 PASS；Room Android 测试为 D06 `NOT_RUN_DEVICE_REQUIRED`。

### Task 2: 不可变旧 JSON 备份与可恢复事务导入

**Files:**
- Create: `app/src/main/java/com/jev/probe/pet/memory/migration/{LegacyKbReader,LegacyBackupStore,LegacyKbImporter,LegacyMigrationTypes}.kt`
- Test: `app/src/test/java/com/jev/probe/pet/memory/migration/LegacyKbReaderTest.kt`
- Test: `app/src/androidTest/java/com/jev/probe/pet/memory/migration/LegacyKbImporterTest.kt`

**Interfaces:** 消费 `filesDir/kb/{notes.json,contacts.json,logs/*.json,logs/*.screen.json}`；产出 `LegacyKbImporter.migrateIfNeeded(): MigrationResult`。它只读取 legacy 源，从 `VerifiedBackup.root` 解析；`VerifiedBackup` 持有 manifest hash 和每个文件的 size/SHA-256。

- [x] **Step 1: 先写 parser RED。** 有文件则必须为 JSON array 且每一项类型/必需 ID 正确；重复 note/contact ID、空 ID、非法路径名、孤儿 log/screen 文件、重复 log index、损坏 JSON 均返回枚举失败。逐字段与当前 `KbStore.kt` 序列化格式核对：Note `id/title/content/tags/alwaysOn/enabled/updatedAt`，Contact `id/name/aliases/apps/relationship/notes/autoSummary/updatedAt`，LogEntry `side/text/ts/app`，screen key 顺序保留。测试失败前后源目录逐文件 SHA-256 和路径集合完全一致；parser 不能调用 `KbStore`。执行 `./gradlew.bat :app:testDebugUnitTest --tests "*.LegacyKbReaderTest"`，先因缺类型 RED。
- [x] **Step 2: 写 backup/事务 RED。** 使用可控 hook 在复制中、manifest 写前、原子 rename 后、Room 事务插入中、事务 commit 后但内存路由切换前中断；重启最多一个可验证备份，原 JSON 原样，Room 要么零导入要么完整带 marker。构造“总日志数相同但联系人归属交换”“同 ID 文本替换”“screen key 丢失”“备份完成后源变化”“marker 前 legacy 新增/删除”，断言校验拦截或最新独占快照完整重试。备份目录缺页/改一字节必须失败，不能覆盖旧恢复证据。
- [x] **Step 3: 实现冻结源与内容寻址备份。** importer 与旧 repository 共用 `KnowledgeRouter` 写锁；锁内枚举固定文件集合、拒绝符号链接和 `..` 路径、计算源 manifest，复制到 `noBackupFilesDir/pet-migration/kb-json-v1/<manifestHash>.staging`，逐文件重算 hash，写 `complete.json`（清单本身不自引用），同目录原子 rename 为 `<manifestHash>`，再次验证；已存在同 hash 备份只读验证。源再算 manifest 必须相同。导入**仅从备份**解析，绝不读变化中的源。下次启动只清理本计划精确命名且不完整的 staging；已完成备份永不作为临时文件删除。manifest 只存相对路径/大小/hash，不存正文。
- [x] **Step 4: 单 Room 事务导入。** 固定 log 主键为 `legacy:<escaped-contact-id>:<zeroBasedIndex>`，编码不可碰撞；在 `withTransaction` 中完整替换迁移命名空间，再逐类比较 ID 集和内容规范 hash、逐联系人日志数量/顺序/关系、screen key、总数、`PRAGMA foreign_key_check`，最后在同一 `pet_state` 行写 `knowledgeImportVersion=1`、备份 hash、Room schema version。任何异常回滚数据和 marker；不能用 `REPLACE` 逐条留陈旧行。事务已提交但 UI 尚未切换时进程死亡，重启读取 DB marker 直接选 Room；无第二个 prefs marker。源不存在时在同一事务标记空快照导入，避免后来残留 JSON 被导入。原 JSON 保留至用户明确清空/恢复流程。
- [x] **Step 5: 跑测试与审查。** 执行 reader JVM 测试、有设备时 `LegacyKbImporterTest`；无设备只把 Android 项标记未执行。逐项核对失败前后 source hash、备份 hash、六表行、marker；`git diff --check`。中文提交只含本 Task 文件。

### Task 3: 独占知识库 router 与既有行为接线

**Files:**
- Create: `app/src/main/java/com/jev/probe/pet/memory/{KnowledgeRepository,RoomKnowledgeRepository,LegacyKnowledgeRepository,MigratingKnowledgeRepository,RoomMemoryContextProvider}.kt`
- Modify: `app/src/main/java/com/jev/probe/core/kb/{ContextBuilder,KbStore}.kt`、`app/src/main/java/com/jev/probe/{KnowledgeActivity,SettingsActivity}.kt`
- Test: `app/src/androidTest/java/com/jev/probe/pet/memory/{MigratingKnowledgeRepositoryTest,RoomKnowledgeRepositoryTest}.kt`

**Interfaces:** `MigratingKnowledgeRepository : KnowledgeRouter` 对外提供唯一入口；Room adapter 消费 Task 1 DAO；legacy adapter 只服务未完成迁移及恢复。Plan 05 `MemoryContextProvider` 由受限 Room 查询实现，`limit.coerceIn(0,5)`。

- [x] **Step 1: 写独占路由 RED。** 用屏障 fake 让 legacy 写入卡住，同时触发迁移与另一个读/写；迁移必须等待旧写，切换后新写只到 Room，所有调用只选一次 backend，`legacyCalls + roomCalls` 对单次操作为 1。模拟导入失败、marker 完成但 Room 损坏、旧 JSON 损坏：只给出可恢复状态，不读过期或被重命名的源。测试进程重建路由后沿 DB marker 选 Room。
- [x] **Step 2: 写既有行为 RED。** 对同一 fixture 比较旧实现与 Room：note/contact 列表稳定顺序、`findContact`、`saveOrMergeContact`、`MAX_LOG=300`、同屏重复/滚动 overlap、`lastScreenKeys`、`recentLog` 旧到新、`clearLog/logSize`、跨 App 别名；`contextEnabled=false` 时零新增聊天日志。 `KnowledgeActivity` 的新 ID 生成改为共享 ID 入口，不再依赖 `KbStore.newId()`。
- [x] **Step 3: 接线且保护损坏源。** `LegacyKnowledgeRepository` 只经安全读层操作；如果任一 JSON 损坏，保留文件并拒绝可能覆盖该数据集的写入。若现有 `KbStore` 会在读时 rename，先改其损坏策略并由回归证明不再 rename，才允许 adapter 调用；否则 adapter 自己使用安全 codec/原子写，`KbStore` 只留待兼容读写但不参与失败 fallback。Room adapter 用事务实现 log 去重和上限。Activity 用 `SupervisorJob()+Dispatchers.Main.immediate` scope 并在 `onDestroy` cancel；数据库任务在 IO；设置页提供“本地知识库升级失败，已继续使用旧数据。原数据和迁移备份都还在，可在这里重试。”及重试按钮，损坏源的写受限状态须另给不暴露路径的提示。
- [x] **Step 4: 运行测试与引用审计。** 有设备运行上述 Android tests，JVM 运行 `com.jev.probe.pet.*`；`rg -n "KbStore\\.get|saveOrMergeContact|ContextBuilder\\.build" app/src/main`，逐项确认生产路径只从 router 进入；`git diff --check`。本 Task 只形成知识库接线提交。

### Task 4: 三密钥 Keystore 迁移与原子模型设置

**Files:**
- Create: `app/src/main/java/com/jev/probe/security/{SecretCodec,AndroidKeystoreSecretCodec,LegacySecretMigrator}.kt`
- Create: `app/src/main/java/com/jev/probe/settings/{AppSettings,ModelSettingsStore,SettingsDraft,SettingsSaver}.kt`
- Create: `app/src/main/java/com/jev/probe/model/StoredModelEndpointProvider.kt`
- Modify: `app/src/main/java/com/jev/probe/jev/{JudgeClient,ReplyClient}.kt`、`app/src/main/java/com/jev/probe/SettingsActivity.kt`、`app/src/main/java/com/jev/probe/pet/PetCompositionRoot.kt`
- Test: `app/src/test/java/com/jev/probe/security/LegacySecretMigratorTest.kt`、`app/src/test/java/com/jev/probe/settings/SettingsSaverTest.kt`
- Test: `app/src/androidTest/java/com/jev/probe/security/AndroidKeystoreSecretCodecTest.kt`

**Interfaces:**
```kotlin
enum class SecretId { JUDGE_API_KEY, REPLY_API_KEY, VISION_API_KEY }
interface SecretCodec {
    fun seal(id: SecretId, plaintext: String): String
    fun open(id: SecretId, blob: String): String
}
data class StoredModelSettings(
    val version: Long,
    val judge: EndpointSettings,
    val reply: EndpointSettings,
    val vision: EndpointSettings,
    val encryptedKeys: Map<SecretId, String>
)
interface ModelSettingsStore {
    suspend fun load(): StoredModelSettings
    suspend fun replaceValidated(draft: SettingsDraft): SettingsSaveResult
}
```
`ModelSettingsStore` 把 endpoint 与三份密文作为**一个** `AtomicFile` 快照放在 `noBackupFilesDir/pet-model-settings-v1`；普通 `AppSettings` 留在非敏感 prefs。三个模型客户端只从同一已提交快照派生 `ModelEndpoint`；Vision 功能删掉后保留已保护凭据供回滚，直到用户执行明确的全量清除或另行决定保留期，不再暴露无效运行入口。`SettingsSaver` 先执行/确认 legacy 迁移，再允许修改；不能在 marker 未完成时保存新草稿。

- [x] **Step 1: 写 RED。** JVM fake 让第二/第三 `seal` 或 `open` 失败、旧 prefs `commit` 失败、`AtomicFile.finishWrite` 失败；每种都保留四个旧 key 和未完成 marker，新配置不半生效。覆盖只有 `openrouter_key`、独立 `vision_key`、空 reply/vision、两实例同时迁移与设置保存、旧值与新值竞争。用断点模拟每个密钥 seal 后、配置文件完成后、明文删除前死亡，再重建并重试；最终总是旧完整配置或新完整配置。 `SettingsSaverTest` 让 endpoint/模型校验失败或文件提交失败，断言 provider 仍返回上一个完整快照，设置页不能显示“已保存”。
- [x] **Step 2: 实现 Keystore codec。** AES/GCM/NoPadding，随机 12-byte IV、128-bit tag；密文格式带版本、SecretId AAD、IV 和 ciphertext，交换 judge/reply blob 必须验签失败。应用范围锁串行 alias 检查/创建和模型配置更新；生产 alias 固定 `pet_model_secrets_v1`，测试 alias/prefs/目录独立且 teardown 只删测试别名。若磁盘已有密文但 alias 缺失或解密失败，返回 `KEY_UNAVAILABLE/CORRUPT_CIPHERTEXT`，不生成新 alias 覆盖；并发生成冲突要重新读取已建 key。Keystore 操作在 IO，不把异常 message 写日志或 UI。
- [x] **Step 3: 实现迁移协议。** 从 legacy prefs 一次快照读取 `judge_key.ifBlank { openrouter_key }`、`reply_key`、`vision_key` 的**原始独立值**；可空值使用明确空值编码，运行时 fallback 在 provider 中计算，不能把 fallback 复制成用户原始配置。锁内封装三份密文与端点到临时 `AtomicFile`，`finishWrite` 后重新 load 并逐项 `open` 比较；只有完全匹配才用同一个 legacy `Editor` 的 `putInt(secret_migration_version,1)` 与四个 `remove` 一次 `commit()`。提交失败保留明文及未完成标记，已写密文快照供幂等重试且不对外生效；`marker==1` 时只读密文。进程死亡恢复优先检查 marker/密文一致性，marker 完成但密文不可解只进入安全恢复态，不回退残余明文。锁禁止迁移与设置页保存交错。
- [x] **Step 4: 原子保存与接线。** `replaceValidated` 对 URL/provider/model 做完整验证，在 IO 下读取上一版、构造下一版三密文/端点原子快照，`AtomicFile.startWrite/finishWrite/failWrite` 确保旧或新完整版本可读；写后回读三 key、端点和版本才返回 `Saved`。独立 `AppSettings` 保存失败不能让模型配置提示成功；UI 对两组保存分别显示真实结果。Judge/Reply/Plan 05 behavior 和当前 Vision 测试统一从 provider 获得 endpoint；连通测试直接使用内存 draft，不创建 `SCRATCH_JUDGE/REPLY/VISION` prefs。
- [ ] **Step 5: 验证。** 跑两组 JVM 测试、有设备跑 Keystore Android test（含双实例并发、别名丢失、密文 bit-flip、AAD 互换与进程恢复）；`rg -n "judge_key|reply_key|vision_key|openrouter_key|SCRATCH_" app/src/main` 应仅有迁移常量及尚待 Task 5 删除的旧代码，逐项记录直至零活路径；`git diff --check`。本 Task 删除已验证的旧 Vision 明文键，但保留迁入密文的 Vision 凭据供现有设置入口与回滚使用。
  - 状态：JVM 与静态门禁 PASS；真实 Android Keystore/进程重建为 D07 `NOT_RUN_DEVICE_REQUIRED`。

### Task 5: 有证据的旧路径、资源与依赖清理

**Files:** 条件删除 `jev/VisionClient.kt`、`jev/JevClient.kt`、`core/Prefs.kt`、`core/kb/KbSelfCheck.kt`；条件修改 `HttpJson.kt`、`SettingsActivity.kt`、`MainActivity.kt`、`KnowledgeActivity.kt`、`ChatCaptureService.kt`、`AndroidManifest.xml`、`strings.xml`、`app/build.gradle.kts` 及对应测试/资源。保留 `KeepAliveService.kt` 和兼容服务直至 Task 7 真机门禁。

**Interfaces:** 只消费 Task 1–4 已通过的替代链路；每删除一项先证明运行入口、设置入口、迁移 fallback 和测试都不再引用。

- [x] **Step 1: 建立引用清单和 RED。** `rg -n "VisionClient|JevClient|Prefs\\(|\\bPrefs\\b|KbSelfCheck|KbStore\\.get|KeepAliveService|SelectToSpeakService|config_disguised" app/src/main app/src/test app/src/androidTest`。当前事实：Vision 仍是设置页测试入口；Jev 仍被捕获服务调用；Prefs 被多个 Activity/客户端使用；KbSelfCheck 仍是设置页入口。针对替换后的分析、候选、复制、只填入不发送、KB 编辑/自检移除、设置连通分别先写回归测试；不能仅靠零文本命中删除。
- [x] **Step 2: 按替代路径逐项删除。** Vision 运行 OCR 已由本地 ML Kit 承担，只有设置页入口/自身引用归零且密钥迁移保全后删除类、视觉设置卡片、`Route.VISION`、相关资源；Jev facade 在直接调用职责明确的 judge/reply coordinator 后删除；Prefs 所有 app/endpoint/secret/位置调用替换后删除；KbSelfCheck 的真实库写入式自检被自动化测试覆盖、设置入口移除后删除。旧 JSON `KbStore` 在升级窗口和安全 fallback 仍有用途，不按无引用误删。删一项同步清测试、导入、Manifest/资源与确实不再使用的依赖。 `HttpJson.ApiException` 不能把响应 snippet 或未识别异常原文传给用户/Log；保留可诊断的 HTTP status 与安全 reason 枚举。
- [x] **Step 3: 验证调用链和清洁。** `./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`；`rg -n "VisionClient|JevClient|class Prefs|KbSelfCheck|SCRATCH_(JUDGE|REPLY|VISION)" app/src/main` 对已删项零结果；`KbStore.get` 只可达 legacy adapter；静态搜索和 APK/merged Manifest 核对资源/依赖。不要删 Plan 02/04 的当前文件、56 张皮崽素材或用户构建基线；仅清本任务临时 staging/scratch。 `git diff --check`，中文提交限定本 Task 已证实的删除。

### Task 6: 用户清空、备份与防复活恢复

**Files:** Modify `pet/memory/MigratingKnowledgeRepository.kt`、`pet/memory/db/{KnowledgeDao,PetMemoryDao}.kt`、`SettingsActivity.kt`、`pet/PetCompositionRoot.kt`、`security/LegacySecretMigrator.kt`；Test `app/src/androidTest/java/com/jev/probe/pet/memory/LocalDataWipeTest.kt`。

**Interfaces:** 两个明确的用户动作：`clearKnowledgeAndHistory()` 清 Room/legacy/备份/runtime cache，但保留模型密钥与普通设置；`clearAllLocalData()` 在前者成功后再清三份密文、Keystore alias、旧四 key 与普通设置。全量清除必须在确认框明确列出密钥也会删除，不能悄悄改变既有“清空知识库与历史”含义。

- [x] **Step 1: 写 RED。** 设置页确认框列 note/contact/log/memory fact/event 数量；清除与 Plan 03 IO writer/legacy 写并发时，迟到提交不能复活状态。模拟 Room 删除事务后但 legacy/备份删除前进程死亡、备份删除失败、密文删除前死亡、alias 删除后密文文件残留：重启先继续清除，不导入 JSON，不让旧模型配置可用；未清完只显示部分失败与重试。密钥保留动作断言三密钥完整不变；全量清除动作断言密文/旧明文/alias/设置均已清或保持待清状态。
- [x] **Step 2: 实现停写与持久墓碑。** 获取 router 独占锁，停止 PetRuntime 接收并等待/取消 IO writer；在一个事务内清 `knowledge_note/contact/chat_log/pet_event/memory_fact` 五表用户行，更新而不删除 `pet_state` singleton：置 `wipePhase=PENDING`、清 runtime snapshot/ID/预留、保留 import marker 防止旧 JSON 重导。文件删除限定 `filesDir/kb` 和 `noBackupFilesDir/pet-migration/kb-json-v1`，逐路径检查结果；失败保持 `PENDING` 并阻止业务读写，重启继续。文件清毕在同一 DB 中置 `wipePhase=NONE`、`knowledgeImportVersion=1` 且 hash 为明确空快照，防后续扫描遗留备份。重建 runtime 内存为默认状态，旧 worker 的版本不得再提交。全量清除阶段继续写 `SECRET_PENDING`，清配置文件/legacy key 后再删该用途 alias；途中失败保持墓碑，重启继续，全部完成才给成功回执。
- [ ] **Step 3: 运行设备测试和恢复演练。** 有设备运行 `LocalDataWipeTest`；手工用专用测试数据模拟上述中断，检查下一启动 Room/legacy/备份/runtime/secret 均不复活；无设备标记未执行。 `git diff --check` 后中文提交限定清空相关文件。
  - 状态：`NOT_RUN_DEVICE_REQUIRED`（D07–D09）；自动化 failure/retry 状态机已通过，但没有设备 kill/restart 证据。

### Task 7: KeepAlive/兼容证据、升级与整体验收

**Files:** Review `KeepAliveService.kt`、`ChatCaptureService.kt`、`AndroidManifest.xml`、`app/src/main/res/**`、`app/build.gradle.kts`；Create `docs/compatibility/pet-keepalive-ab-report.md`、`docs/pizai-storage-migration.md`；Update `README.md`、`CHANGELOG.md`；Test `app/src/androidTest/java/com/jev/probe/pet/memory/db/AppDatabaseMigrationTest.kt`。

**Interfaces:** 消费 Tasks 1–6 真实结果；只形成可供用户审核的本地构建与迁移/回滚说明，不推送、不发布。

- [x] **Step 1: 先写升级/损坏/降级 RED。** 使用 Room `MigrationTestHelper` 加载已提交 v1 schema；将来引入 v2 时必须提供真实 `Migration(1,2)` 并核对六表数据与 import/runtime marker，当前 v1 不凭空新增生产 v2。构造 user_version/identity hash 比当前版本更新的数据库，断言降级打开明确失败、原 DB/WAL 文件 hash 不变；损坏 SQLite、损坏 `pet_state` JSON、Keystore 不可解时，均保全原件并进入恢复态，绝不 `fallbackToDestructiveMigration` 或重读旧 JSON。确认安装升级旧 JSON→v1 后重启及失败重试符合 Task 2 状态机。
- [ ] **Step 2: 固定 KeepAlive A/B。** 同目标 HyperOS/MIUI ROM、相同 debug APK/权限/脚本，A 启动 `KeepAliveService`、B 不启动；每组至少三轮，每轮启动→测试聊天→熄屏 30 分钟→解锁→固定测试句→60 秒内记录无障碍恢复/第一事件延迟/进程存活/电量差值。A 至少 2/3 恢复且 B 至少 2/3 不恢复，并且 Android 14/15 无 FGS 启动异常，才据此保留；否则有完整实验后可删除服务、调用、Manifest permission/property 与文案。无设备时保留并报告 `NOT_RUN_DEVICE_REQUIRED`，不勾选实验完成。服务类名和 `isAccessibilityTool` 仍按 Plan 01 四组真机结论处理，不能由此任务推断并删除 `SelectToSpeakService/config_disguised`。报告只写设备/ROM/版本、组别、轮次、计数、耗时和 PASS/FAIL，不保存真实聊天、截图或 logcat 全文。
  - 状态：`NOT_RUN_DEVICE_REQUIRED`（D02–D04）；保守保留现有 KeepAlive 与兼容服务。
- [ ] **Step 3: 核对备份/日志/Manifest。** `allowBackup=false` 保持；核对 Android 12+ `dataExtractionRules` 与 merged Manifest，确认 DB、`noBackupFilesDir` 备份和密文不会随云备份/设备迁移单独转移，若系统仍复制则增加精确 exclusion 并做设备恢复测试。审计 `HttpJson`/设置页/迁移/结构化日志，不能输出聊天正文、候选、模型响应、通知、Key 或响应 snippet；生产 debug 日志按配置降级。审查六表、Room schema JSON、无破坏性 fallback、无主线程 IO、无未使用依赖/资源、56 张素材及旧兼容资源的实际用途。只清本任务临时文件，不触碰来源不明或其它计划的未跟踪文件。
  - 状态：静态 backup XML、merged Manifest、日志与资源审计 PASS；OEM 恢复/D2D 为 D05 `NOT_RUN_DEVICE_REQUIRED`。
- [ ] **Step 4: 全量验证并写回滚文档。** `./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`，有设备 `./gradlew.bat :app:connectedDebugAndroidTest`；`git diff --check`、`git status --short`、`rg -n "fallbackToDestructiveMigration|allowMainThreadQueries|SCRATCH_(JUDGE|REPLY|VISION)" app/src/main`。 `docs/pizai-storage-migration.md` 写明备份位置、Room 标记、失败/重试、已完成库损坏时恢复、两种清空范围、密钥失锁处理、回滚和不支持无损数据库降级的事实。README/CHANGELOG 只写已验证能力，未跑真机/迁移时明确未验收；中文提交由主 Agent 复审后创建。
  - 状态：自动门禁与回滚文档 PASS；connected Android 为 D05–D09/D12 `NOT_RUN_DEVICE_REQUIRED`。

## 本计划完成门禁

- [x] Plan 03 `SafeCommitBatch` 经一个 Room 事务保存版本、完整快照、两类安全记录、256 ID 窗口与预留；失败整体回滚、旧版本不能覆盖新版本。
- [ ] 六表 schema v1 由 Room 生成并提交；升级测试基于真实 schema，未知降级/损坏库保全原文件且不切旧 JSON。
  - 状态：schema 与 AndroidTest fixture 已生成/编译；设备执行为 D06 `NOT_RUN_DEVICE_REQUIRED`。
- [x] 旧 JSON 在独占锁内先形成不可变 hash 备份，再从备份解析、校验逐 ID/逐联系人关系/内容和外键，同事务导入并标记；失败源文件字节不变。
- [x] 每个业务操作只写 legacy 或 Room；marker 完成后只读 Room，进程死亡后由库内状态恢复；损坏源/库不静默清空或双写。
- [ ] judge/reply/vision 三密钥都由 Keystore AES-GCM 保护，三份回读后一次删除四旧明文 key；并发、失锁、密文损坏、进程死亡和设置保存中断均有测试。
  - 状态：实现、JVM 模拟与 AndroidTest 编译 PASS；真实 Keystore/进程死亡为 D07 `NOT_RUN_DEVICE_REQUIRED`。
- [x] `noBackup`/Manifest/日志/Room/备份隐私经过审计；新聊天日志继续默认关闭，用户提示不泄露内部路径、供应商或上游响应。
- [x] 两种清空范围明确，全量清空覆盖 Room、legacy、备份、runtime cache 与 secrets；中断后的墓碑阻止数据复活。
- [x] Vision/Jev/Prefs/KbSelfCheck、依赖和资源仅在实际引用归零且替代行为测试通过后删除；KeepAlive 和兼容服务未获真机证据时保留并标未验收。
- [ ] JVM、Lint、构建、`git diff --check` 通过；有设备时 instrumentation/KeepAlive/兼容性真机项目通过，缺设备的项目明确标 `NOT_RUN_DEVICE_REQUIRED`；没有临时 staging/scratch/测试数据库/私密 dump 混入提交。
  - 状态：自动与仓库卫生门禁 PASS；instrumentation/KeepAlive/兼容性真机项目仍为 `NOT_RUN_DEVICE_REQUIRED`。

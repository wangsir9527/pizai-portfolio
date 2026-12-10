# 皮崽 V1 存储、迁移与清除边界

本文描述当前源码分支的实现，不代表仓库中的旧 `v1.3` APK。它给维护者一份可以核对代码、恢复故障和解释隐私边界的事实清单。

## 1. 数据在哪里

| 数据 | 当前位置 | 保护与用途 |
|---|---|---|
| 知识笔记、联系人、可选聊天历史、皮崽运行状态与安全记录 | `no_backup/pet-database/pizai-v1.db`（Room v1，含 WAL/SHM） | App 私有；不做 destructive migration |
| 数据库隔离校验副本 | `no_backup/pet-database/.pizai-schema-check/` | 只用于在真实库首次可写打开前，对可丢弃副本执行 Room 打开、`quick_check` 与外键检查；启动、正常收尾和两级清除都会清理精确 owned root |
| 旧版知识库 | `files/kb/` | 仅供旧 JSON → Room v1 迁移；迁移前仍是唯一旧数据源 |
| 旧版迁移备份 | `no_backup/pet-migration/kb-json-v1/` | 按内容哈希命名的不可变备份；导入只读取已验证的备份，而非变化中的源目录 |
| 三路旧凭据迁移后的模型快照 | `no_backup/pet-model-settings-v1` | API Key 逐项用 Android Keystore 中的 AES-GCM 密钥加密；文件用 `AtomicFile` 原子替换并回读验证 |
| 普通设置 | `SharedPreferences`：`jev_assistant` | 关系、白名单、分析/OCR 开关、历史开关、悬浮窗设置、皮崽显示模式等；不含迁移完成后的明文 API Key |

`no_backup` 的含义只是 Android 备份属性，**不是加密**。应用同时保留 `android:allowBackup="false"`，并用 `backup_rules.xml` 与 `data_extraction_rules.xml` 显式排除云备份和设备迁移的全部域。OEM 真机恢复尚未执行，状态见 [兼容性证据表](compatibility/pet-keepalive-ab-report.md)。

## 2. 旧 JSON → Room v1

迁移由单一知识库路由锁串行化，整次调用固定到同一个后端，避免迁移中途一半写 JSON、一半写 Room。

1. 严格、无副作用地读取 `files/kb/`，拒绝损坏 JSON、非法路径、符号链接、超限文件和读取期间发生变化的文件。
2. 冻结旧写入，生成规范清单；把源文件复制到 staging，逐文件校验大小和 SHA-256，再发布为内容寻址的不可变备份。
3. 只从已验证备份导入 Room；笔记、联系人、每个联系人的日志及 screen key 都按稳定 ID/关联关系核对。
4. 数据导入与 `knowledgeImportVersion/hash/schemaVersion` marker 在同一个 Room 事务内提交。
5. 事务完成并重新检查启动状态后，路由才切换到 Room。完成 marker 存在后，Room 损坏也不会回退到旧 JSON。

任何一步失败都会保留旧源和已发布备份。可安全继续旧读写的失败会留在 legacy；源损坏、未来 schema、Room 完整性失败等情况进入只读或不可用的恢复态，采用 **fail closed**：不把空数据伪装成成功，不覆盖证据，也不做无损数据库降级。

## 3. 模型配置迁移

旧版 `SharedPreferences` 中的 judge/reply/vision 凭据由同一进程锁迁移：

1. 读取一份完整旧快照；
2. 每个 API Key 分别绑定 `SecretId`，用 Android Keystore AES-GCM 封装并立即解密核验；
3. 将 endpoint、模型名和密文写入 `AtomicFile`，再逐字节回读；
4. 只有密文快照可验证后，才一次提交删除旧明文 key 并写迁移 marker；
5. 进程重建时只激活完整、可解密且版本受支持的快照。

Keystore alias 丢失、密文损坏、版本未知或提交结果不确定时进入恢复态，不生成新密钥覆盖旧密文，也不把失败配置激活给网络请求。

## 4. 两级清除

设置页提供两个互斥入口。执行前会停止并阻断采集/皮崽运行时，写入持久 pending phase，随后才删除各层数据；失败保持 pending，下一次启动先恢复清除，不重新导入或复活旧数据。

### 清空知识库与历史

- 清空 Room 中的笔记、联系人、聊天历史、memory fact、皮崽安全事件/回执和运行时快照；
- 删除 `files/kb/`、不可变迁移备份和数据库隔离校验临时 root；
- 写入规范的 empty import marker，证明“已清空”不是“尚未迁移”；
- 保留模型密钥、接口配置、白名单、悬浮窗和其它普通设置。

### 清空所有本地数据

先完成上面的知识层清除，再：

- 把模型 `AtomicFile` 替换成精确 `CLEARED` tombstone；
- 清除普通设置和旧明文 key，只留下迁移版本 marker；
- 删除 Android Keystore 的生产 alias，并验证 alias 已不存在；
- 在重新配置完整且回读验证成功前保持模型与相关运行时 blocked。

### 可恢复状态机

| phase | 含义 | 成功后的下一步 |
|---|---|---|
| `KNOWLEDGE_PENDING` | 仅知识/历史清除已持久化 | 写 empty marker → `NONE` |
| `ALL_KNOWLEDGE_PENDING` | 全量清除的知识层已持久化 | 写 empty marker → `SECRET_PENDING` |
| `SECRET_PENDING` | 等待密文、prefs 和 Keystore 清除 | 验证 `CLEARED` → `NONE` |

未知 phase、删除失败、marker 不匹配或校验失败都不会报告成功。运行时保持暂停，用户可以重试。

## 5. 删除保证与非目标

本项目承诺的是**逻辑删除 + 防业务复活**：应用后续不能再读取目标记录，旧 JSON/迁移备份/临时副本不会重新导入，模型 alias 被删除后旧密文不能再由应用解密。

这不是取证级安全擦除。SQLite free pages、WAL 历史页、文件系统日志、NAND 闪存磨损均衡、root 设备或系统级镜像仍可能保留底层痕迹。若将来要求取证擦除，需要单独建立威胁模型并评估数据库重建、checkpoint/`secure_delete` 和平台存储限制，不能把当前按钮描述成“物理删净”。

## 6. 升级与回滚规则

- Room 当前只有 schema v1；真实 `app/schemas/.../1.json` 由 `MigrationTestHelper` 消费，但没有虚构 v2 migration。
- future `user_version`、损坏 SQLite、损坏 runtime JSON 均保全原 main/WAL/SHM 证据并 fail closed；不回退旧 JSON。
- 不要删除或改写已发布 schema JSON，也不要使用 `fallbackToDestructiveMigration`。
- 回滚文档时必须和对应实现一起回滚；不得保留比代码更强的隐私或删除承诺。

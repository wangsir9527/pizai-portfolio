# Pizai V1 最终验收记录（Plan 01–06 / Task 01–07）

记录日期：2026-10-08。

## 基线与证据边界

- 产品代码基线：`b1663f43bc247df8a2dc9f47649c90ae6692a854`（短哈希 `b1663f4`）。
- 本验收收口提交晚于该产品代码基线；基线之后只更新验收文档、计划状态与文档契约测试，不修改生产代码、Room schema、版本号或 HTTP 策略。
- App 配置仍为 `versionName=1.3`、`versionCode=4`；当前分支是未签名、未发布候选，不等于仓库中的旧版 v1.3 APK。
- `adb devices -l` 无连接设备。编译、JVM 测试、Lint 或 APK 打包都不能替代真机结论。

| 判定 | 状态 | 结论 |
|---|---|---|
| Automated Ready | **YES** | 固定产品代码基线上的 JVM、AndroidTest 源码编译、Lint、debug/release/probe 构建与静态成品门禁通过。 |
| Device Ready | **NO** | D01–D12 均为 `NOT_RUN_DEVICE_REQUIRED`。 |
| Release Ready | **NO** | 缺真机证据；release APK 未签名；D1 产品策略待确认；D13–D15 未授权/未执行。 |

## Task 01–07 范围

| Task | 已完成的实现与自动证据 | 仍未完成 |
|---|---|---|
| 01 兼容探针与基线 | 四个隔离 probe 变体、脱敏报告模型、正式包隔离、merged Manifest 与构建门禁 | D01 四组真机矩阵 |
| 02 聊天捕获管线 | 会话/窗口代次、旧结果丢弃、OCR latest-wins、截图 lease、只填入不发送、未知 App 手动 OCR 入口 | D10、D11 真实窗口/网络/输入行为 |
| 03 Pet Runtime | 纯 Kotlin reducer、gate、预算、冷却、反馈衰减、异步 actor、白名单持久化记录 | 无独立发布结论；随 D09/D10 验收 |
| 04 悬浮窗与素材 | 双窗口、脚底锚点、吸边、播放器、唯一 UI dispatcher；56 张 PNG 完整打包 | D10 真机触摸、IME、DPI、动画与截图恢复 |
| 05 聊天人格闭环 | 严格 JSON、受限 prompt、actor 外 Brain、敏感场景降级、候选只展示/填入、唯一组装根 | D11 真实 provider/TLS/取消 |
| 06 存储、安全与清理 | Room v1、旧 JSON 原子迁移、Keystore/AtomicFile、两级 wipe、恢复墓碑、废弃路径清理 | D05–D09 的 OEM/Keystore/进程死亡真机证据 |
| 07 最终加固与门禁 | 备份规则、隐私披露、Room schema fixture、隔离校验残留清理、总开关生命周期、未知 App OCR 可达性、无 producer 空壳删除 | D01–D15 与 D1–D3 |

## 自动化结果

### JVM、Lint 与构建

- 六个 JVM 变体原始 XML 合计：**634 XML suites / 4268 tests / 0 failures / 0 errors / 0 skipped**。同一测试源码会在 debug、release、probe A–D 重复执行，4268 不是互不相同的测试逻辑数。
- 完整 Gradle 门禁执行 **307 tasks**；Lint 为 **18 issues / 0 errors**。
- `:app:compileDebugAndroidTestKotlin`、`:app:assembleDebugAndroidTest`：PASS；这只证明 Android 测试可编译/打包，不代表已在设备执行。
- `:app:assembleDebug`、`:app:assembleRelease`、`:app:assembleProbeA` 至 `:app:assembleProbeD`：PASS。
- 已生成 **7 个 APK**：debug、unsigned release、AndroidTest 与 probe A–D。`app-release-unsigned.apk` 明确未签名，不能写作发布包。
- 本轮关键自动回归覆盖：startup retry 保持同一 ticket，取消后回收迟到会话；悬浮权限撤销后封锁联网行为；请求按真实序列化载荷执行真实出站硬上限；Unicode code point 边界；节点异常枚举时回收已取得节点。这些是 JVM/构建证据，不替代 D01–D12 真机验收。
- `git diff --check` clean；危险 API/日志/密钥/APK 静态扫描与 tracked 临时产物检查通过。

### 资源、Room、备份与隐私

- 56 张 `pet_*` PNG 精确组成：4 base + 16 emotion + 7 effect + 5 bubble + 24 action；尺寸、RGBA、透明角与资源表通过。运行时使用 action/emotion/bubble；4 base + 7 effect 共 11 张仅为 catalog 预留。
- Room v1 固定为六张产品表，schema asset 只有 `AppDatabase/1.json`；SHA-256 为 `92654D7161BBA7D98EF09FF28116071D44DB9BC88706457F04CB238A7AAEA283`。schema 进入 AndroidTest APK，不进入产品 APK。
- Manifest 保持 `allowBackup=false`，Android 11- `backup_rules.xml` 与 Android 12+ `data_extraction_rules.xml` 均对 cloud backup/device transfer 全域 exclude；OEM 实效仍属于 D05。
- 旧 JSON→Room 使用内容寻址备份与事务 marker；损坏/未来 schema fail closed，不用 destructive fallback，不回读过期 JSON。
- 模型密钥使用 Android Keystore AES-GCM，endpoint、模型名与三份密文由 `AtomicFile` 原子发布；设备上的 alias/进程死亡恢复仍属于 D07。
- 两级 wipe 使用持久 phase 与重试：知识清除保留模型/普通设置，全量清除继续处理密文、旧 key、alias 与普通设置；失败保持 blocked，防业务数据复活。
- `memory_fact` 表与 DAO 只是为用户明确提出的后续“主人长期记忆 / 一天行为”扩展预留的 schema 接缝；当前没有 production writer，生产组合根固定 `mayUseMemory=false`。除清除流程的计数/删除外，当前生产业务不会读取 `memory_fact` 事实内容，也不会向 provider 发送；不能把预留结构冒充成已实现的主人记忆。
- 启用主人记忆前必须另行取得用户明确授权，并确定来源白名单、保留期限、清除/导出能力与 provider 披露；这些仍是后续产品和隐私决策，不属于本次 V1 自动验收通过范围。
- 文档准确区分用户所选模型服务与 ML Kit：截图像素和 OCR 输入/输出不发给 Google；ML Kit 仍可能通过 HTTPS 发送其官方披露的诊断与使用指标。
- 清除承诺是“逻辑删除 + 防业务复活”，不是 SQLite/WAL、文件系统或闪存层面的取证级物理擦除。

## 设备门禁

| 编号 | 项目 | 状态 |
|---|---|---|
| D01 | Plan 01 A/B/C/D 无障碍矩阵；微信与系统设置共八份脱敏报告 | `NOT_RUN_DEVICE_REQUIRED` |
| D02 | HyperOS/MIUI KeepAlive A/B；同机同包每组至少三轮 | `NOT_RUN_DEVICE_REQUIRED` |
| D03 | Android 14 `specialUse` FGS 启动、通知、后台限制 | `NOT_RUN_DEVICE_REQUIRED` |
| D04 | Android 15 `specialUse` FGS 启动、通知、后台限制 | `NOT_RUN_DEVICE_REQUIRED` |
| D05 | Android 12+ OEM 云恢复与 D2D 排除 | `NOT_RUN_DEVICE_REQUIRED` |
| D06 | Room v1、旧 JSON→Room、损坏/未来 schema 与重试 | `NOT_RUN_DEVICE_REQUIRED` |
| D07 | Keystore alias、AtomicFile `.new/.bak`、wipe phase kill/restart | `NOT_RUN_DEVICE_REQUIRED` |
| D08 | Room/legacy/backup/runtime/secrets/validation root 两级清除防复活 | `NOT_RUN_DEVICE_REQUIRED` |
| D09 | 无障碍 reconnect、全量清除 blocked、专用重配恢复 | `NOT_RUN_DEVICE_REQUIRED` |
| D10 | overlay、输入法、切窗/换会话、截图 lease、PNG/动画、DPI/边界 | `NOT_RUN_DEVICE_REQUIRED` |
| D11 | 真实网络取消、断网、超时、TLS、大响应与 provider 政策 | `NOT_RUN_DEVICE_REQUIRED` |
| D12 | debug→候选 APK 的真实设备安装升级 | `NOT_RUN_DEVICE_REQUIRED` |
| D13 | release 签名 | `NOT_AUTHORIZED` / `NOT_PERFORMED` |
| D14 | push、合并、远程发布或更新 Release | `NOT_AUTHORIZED` / `NOT_PERFORMED` |
| D15 | 商店 Data safety 表单 | `NOT_AUTHORIZED` / `NOT_PERFORMED` |

## 待用户确认

- **D1 — HTTPS 策略：** 推荐设置校验只允许 HTTPS。当前 validator 接受 `http://`，但 target SDK 35 默认明文网络策略会拦截，形成“保存成功、调用失败”。若确需局域网明文网关，应另做显式高风险 opt-in，而不是全局开启明文流量。
- **D2 — 删除边界：** 推荐 V1 保持当前“逻辑删除 + 防业务复活”。如要追求取证级目标，需单独定义威胁模型；Android/闪存环境也不能承诺绝对物理擦除。
- **D3 — 集成与发布：** 版本号、release 签名、覆盖旧 APK、真机安装、push/merge、Release 与商店填报均待项目所有者明确授权。

## 可陈述边界

可以陈述：产品代码基线的自动门禁通过，源码与本地构建候选已准备进入真实设备验收。

不能陈述：真机兼容已通过、KeepAlive 已被证明有效、OEM 迁移已实测阻断、Keystore/进程死亡恢复已在设备执行、HTTP 已受支持、release 已签名或项目已正式发布。

# 皮崽兼容性与 KeepAlive A/B 证据表

日期：2026-10-07

候选分支：`feature/pizai-v1`

结论：自动化编译/单测不能替代真实设备实验；下表 D01–D12 的设备项目前均为 `NOT_RUN_DEVICE_REQUIRED`。签名、推送和商店填报不是设备实验，分别标为未授权、未执行。

记录环境：Windows 11 Pro `10.0.22621`，JDK `17.0.20.1`，Android platform-tools/ADB `37.0.1`。执行 `adb devices -l` 只有表头、没有设备序列号，因此本报告没有运行任何 connected test、截屏、logcat 或 OEM 恢复实验。

## 1. KeepAlive A/B 方法

目标是在同一台 HyperOS/MIUI 设备、同一 debug APK、同一权限和省电设置下，只改变 `KeepAliveService` 是否运行：

- A：无障碍服务连接后保留 `KeepAliveService` 前台通知；
- B：无障碍服务连接后停止 `KeepAliveService`，其它条件不变；
- 每组至少 3 轮：记录初始进程/服务状态 → 熄屏 30 分钟 → 解锁 → 60 秒内发送固定测试消息；
- 每轮记录进程是否存活、无障碍是否仍连接、首个事件延迟、悬浮宠物恢复时间、异常，以及同时间窗电量变化；
- A/B 顺序交替，使用同一聊天、同一脚本并对记录脱敏。

| 目标 ROM | A 三轮 | B 三轮 | 电量与延迟比较 | 状态 |
|---|---:|---:|---|---|
| HyperOS/MIUI（目标真机待定） | 0/3 | 0/3 | 无数据 | `NOT_RUN_DEVICE_REQUIRED` |

没有 A/B 数据前，保留 `KeepAliveService`、`specialUse` foreground service 声明和启动链路，只把它视为保守兼容措施；不能宣称它已经证明可解决 OEM 冻结。

## 2. 真机证据总表

| 编号 | 验证项 | 方法/判定 | 当前状态 |
|---|---|---|---|
| D01 | Plan 01 A/B/C/D 无障碍矩阵 | 四组分别在微信固定会话与系统设置页运行，形成 8 份脱敏报告后再决定服务类名和 `isAccessibilityTool` | `NOT_RUN_DEVICE_REQUIRED` |
| D02 | KeepAlive HyperOS/MIUI A/B | 按上节同机同包、每组至少 3 轮 | `NOT_RUN_DEVICE_REQUIRED` |
| D03 | Android 14 `specialUse` FGS | 验证启动、通知、后台限制，无 `ForegroundServiceStartNotAllowedException`/`SecurityException` | `NOT_RUN_DEVICE_REQUIRED` |
| D04 | Android 15 `specialUse` FGS | 同 D03 | `NOT_RUN_DEVICE_REQUIRED` |
| D05 | 云备份与设备迁移 | Android 12+ OEM 云恢复和 D2D 后，核对 prefs/files/database/noBackup/密文/迁移备份均未迁移 | `NOT_RUN_DEVICE_REQUIRED` |
| D06 | Room v1 与旧 JSON 升级 | 在真实 APK 升级路径执行 schema、旧 JSON→Room、失败重试、损坏/未来 schema 保全 | `NOT_RUN_DEVICE_REQUIRED` |
| D07 | Android Keystore 与进程死亡 | alias 删除/丢失/重建、`AtomicFile` `.new/.bak`、三种 wipe phase 逐点 kill/restart | `NOT_RUN_DEVICE_REQUIRED` |
| D08 | 两级清除防复活 | Room/legacy/backup/runtime/secrets/validation root 清除与失败重试 | `NOT_RUN_DEVICE_REQUIRED` |
| D09 | runtime 重建与重配 | 无障碍 reconnect、全量清除后 blocked、专用重配后恢复且无需 reconnect | `NOT_RUN_DEVICE_REQUIRED` |
| D10 | overlay 与输入链路 | 输入法/切窗/换会话、旧候选拒绝、截图 lease、真实 PNG/动画、不同 DPI 与屏幕边界 | `NOT_RUN_DEVICE_REQUIRED` |
| D11 | 真实网络 | 取消、断网、超时、TLS、大响应及用户所选 provider 的服务端政策 | `NOT_RUN_DEVICE_REQUIRED` |
| D12 | 安装升级候选 | debug→未签名候选 APK 的真实设备安装与升级 | `NOT_RUN_DEVICE_REQUIRED` |
| D13 | release 签名 | 需要项目所有者授权并使用正式签名材料；本任务不签名 | `NOT_AUTHORIZED` / `NOT_PERFORMED` |
| D14 | 远程推送或发布 | 需要项目所有者明确授权；本任务不 push、不创建或更新发布 | `NOT_AUTHORIZED` / `NOT_PERFORMED` |
| D15 | 商店 Data safety 表单 | 需要发布者账号、商店配置与最终政策复核；本任务不填报 | `NOT_AUTHORIZED` / `NOT_PERFORMED` |

## 3. 当前可陈述的自动化事实

- Manifest 已同时指向 Android 11- `fullBackupContent` 和 Android 12+ `dataExtractionRules`，规则显式排除 cloud backup 与 device transfer；这是静态配置证据，不是 OEM 恢复实测。
- Room v1 schema、迁移测试源码、JVM 测试和 AndroidTest 编译可以在无设备环境验证；`connectedDebugAndroidTest` 不能据此写成 PASS。
- 56 张 PNG 已受路径、哈希、尺寸、RGBA/透明通道和打包测试保护；其中 4 张 base 与 7 张 effect（共 11 张）目前只进入 catalog/打包，尚未由运行时展示。
- 自定义明文 HTTP 地址即使通过当前设置校验，也会被 target SDK 35 的默认网络安全策略拦截；目前只能把 HTTPS 端点视为实际可达路径，是否在校验层强制 HTTPS 待产品确认。

# 微信无障碍兼容探针规格

正式 `debug`/`release` 包仍保留当前服务，探针不决定正式兼容配置。下方四组表格与截图步骤是已完成的历史对照；目前 D 的 UI 已改为下述无截图多窗口实验，不能再用当前 D 包重现旧的截图对照。

## 当前实验：多窗口统计，不截图

问题：旧探针只取 `rootInActiveWindow`；需要核对其他系统允许访问的微信窗口是否含固定测试文字。当前 D 保持原服务类名、tool flag 和无障碍配置，UI 仅提供“多窗口检测（不截图）”。正式宠物行为不改。

- 只由用户在检测页手动触发；8 秒后一次采集，切回“皮崽探针会话”，停留约 15 秒。实验包没有猫或分析结果。
- 新路径先完成并返回，不调用截图、OCR 或模型。D 不再自动记录事件来源包名。
- 比较活动根与至多 16 个可访问窗口，整个采集合计最多尝试读取 6000 个节点；失败读取也占预算。活动根与列表中的同一窗口会各自统计，并共同消耗预算。
- 必须确认活动根属于微信才枚举；非微信或包名未知的节点子树不读内容。排除节点数量单列，不冒充完整空树。
- 结束时再次核对活动包和窗口 id；切换应用、切到另一个微信窗口、根不可得或读取失败，报告均作无效或不完整标记。系统报告存在子节点但获取返回 `null` 时标记读取失败，不当作不存在或空内容。
- 窗口扫描新增字段只保存数字、布尔值和固定枚举：窗口 id/type/layer/active/focused、根可得/目标包匹配、节点/文字数量、三句固定文字命中、尝试数、排除数、截断及失败状态。报告保留既有设备和构建元数据（设备厂商/型号、服务类名等），没有窗口标题、原文、陌生应用包名、异常消息、截图或完整树。
- 新报告 `schemaVersion=2`、`targetKind=WECHAT_WINDOWS`、`captureMode=WINDOW_NODES_ONLY`。`windowScan` 含活动根和逐窗对照；`metrics=null` 表示该窗未完成统计，不等于 0 个节点。`listedWindowCount=null` 表示未枚举或枚举失败；不能解释为没有窗口。

判定：活动根无命中而其他完整微信窗口有命中，才支持“旧流程选错窗口”；所有窗口都不可得或均空，只能进一步缩小排查范围，不能宣称已证实微信或 ROM 的具体原因。前景变化、窗口/节点截断、读取失败或存在排除子树的报告不能当作完整阴性结果。

USB 操作前需用户批准并手动关闭当前无障碍；同包名同签名临时覆盖，不卸载、不清数据。检测结束恢复当前提示修复版 `JevAssistant-1.3-unread-feedback.apk`（不是更早的 USB 修复基线），重新启用仍由用户操作。覆盖前后只比对模型配置与普通偏好的 SHA-256，不查看密钥内容。

## 历史实验：四组配置对照

| 组 | 服务类名 | `isAccessibilityTool` |
|---|---|---:|
| A | `com.jev.probe.probe.PlainAccessibilityService` | `false` |
| B | `com.jev.probe.probe.PlainAccessibilityService` | `true` |
| C | `com.google.android.accessibility.selecttospeak.SelectToSpeakService` | `false` |
| D | `com.google.android.accessibility.selecttospeak.SelectToSpeakService` | `true` |

四组代码、无障碍 flags、`notificationTimeout=100` 与测试页面相同。APK 使用同一 application id `com.jev.probe`，安装时互相覆盖。每组都只含一个实验无障碍服务和一个 probe launcher，不运行产品聊天服务。需要用户手动关闭旧服务、安装下一组 APK 并重新启用当前服务。

## 固定测试会话

将专用微信会话命名为“皮崽探针会话”，仅在这个会话中发送三句固定文本，按顺序：

1. 对方发送“探针甲一号”。
2. 本机发送“探针乙二号”。
3. 对方发送“探针丙三号”。

每组分别在该聊天页和系统设置的“无障碍”页面采集一次。标题指标仅当顶部节点与固定会话标题、或设置页固定标题“无障碍”/“Accessibility”在内存中精确相同，且当前包名分别为 `com.tencent.mm` 或 `com.android.settings` 时为 `true`；不能确认即为 `false`，报告不保存标题原文。

采集只从 probe UI 手动发起。每组操作：

1. 安装对应 APK，手动开启该组唯一的无障碍服务。
2. 打开 probe UI；若提示服务未连接，返回无障碍设置确认已启用，再回到 probe UI。
3. 点“采集 WECHAT_CHAT 统计”，界面显示 8 秒倒计时提示后立即切回固定微信会话；等待 `capture_complete`。
4. 回到 probe UI，点“采集 SYSTEM_SETTINGS 统计”，立即切到系统设置的“无障碍”页面；等待第二条 `capture_complete`。
5. 用以下命令只读检查两份应用私有报告与统计日志：

```powershell
adb shell run-as com.jev.probe ls files/probe/reports
adb logcat -d -s JEVPROBE
```

每份报告记录组别、服务类名、tool flag、设备与 Android API、当前包名、根节点、节点和有文字节点数量、固定句精确命中数、方向正确数、标题和输入框是否可得、截图成功与失败码、OCR 耗时和固定句及方向命中数。检查 `targetPackage` 确实是所选目标；若 8 秒内未切换成功，该份报告作废并在 UI 再次手动采集。另人工记录微信、ROM 版本。原始屏幕内容只在本机内存里完成比对；报告只写入应用私有目录 `files/probe/reports`，不含聊天原文、节点原文、OCR 原文、hash、节点树或截图文件。服务不执行任何点击、输入、滑动或自动采集；事件回调只记录事件类型和来源包名。不存在可由其他应用或 adb 广播触发的采集入口。

## 判定

- A 能读取微信聊天节点：正式服务可切为普通类名且 `isAccessibilityTool=false`。
- A 不可读、C 可读：正式服务保留兼容类名，可设 `isAccessibilityTool=false`。
- 只有 B 或 D 可读：停止自动选择，提交兼容、隐私和发布风险给用户审核。
- 普通类名只能靠 OCR：汇总准确率、耗时与分边正确率，由用户按发布目标取舍。

任何正式配置修改都以八份脱敏报告和用户批准的决策为前提。没有真机证据时，兼容门禁保持未完成。

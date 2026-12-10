# 皮崽拖动吸边：交付与验收

本批只实现已确认设计的 A 批：跟手拖动、平滑左右停靠、低打扰临时展开及交互计时。B 批自然动作/自由走动、C 批本地猫叫未取消，也不计为本批完成。

## 行为规范

- 64dp 独立猫窗口；拖动超过 6dp 才进入拖动态，500ms 长按。
- LOW 松手到最近左右边缘，显示 40dp；ACTIVE 中间停留，距边缘不超过 48dp 才完整停靠，完整边距 8dp。
- 位置以 240ms、16ms 步长减速插值；只在稳定拖动/缩回结束后保存，不逐帧写设置。
- LOW 点按临时展开，与持久 ACTIVE 设置分离；完整展开或最后互动结束后闲置 8 秒缩回，打开面板期间不计时。
- DOWN、取消、多指、截图隐藏、边界变化、detach 和 shutdown 都取消过期运动；不恢复旧路径。
- 迟到展开不能抢走当前按住/拖动的位置；隐藏或退出场景后旧本地动作不得重新显示窗口，新场景的新点击仍可用。
- 触摸/长按中的真实窗口更新、重排或移除异常被收拢并清理手势；移除失败仍保留原窗口所有权，避免重复窗口。
- 键盘或旋转缩小范围时，真实面板/气泡同步重新测量；面板保留滚动容器和按钮回调。
- 猫与面板同用绝对 TOP|LEFT 坐标、不重复应用系统 Insets；只有猫允许越出边缘，面板仍限制在安全区域。没有扩大透明触摸窗口。

## 机器门禁

2026-10-09，本机 JDK 17.0.20.1、Gradle 8.9、compile/target SDK 35。最终修复后 18:36–18:39 使用 `--rerun-tasks` 重新执行完整门禁，3 分 21 秒 BUILD SUCCESSFUL，224 个任务全部实际执行，没有用缓存替代最终测试。

| 变体 | 测试组 | 测试项 | 失败 / 错误 / 跳过 |
|---|---:|---:|---|
| Debug、Release（各） | 111 | 781 | 0 / 0 / 0 |
| Probe A、B、C、D（各） | 120 | 823 | 0 / 0 / 0 |

合计 4854/4854 通过。Lint Debug：20 Warning、0 Error；保留已知静态警告及 Gradle 弃用提示，不声称零警告。Debug APK 和 AndroidTest Kotlin 编译通过；未执行 instrumentation 设备测试。

运行目标：`:app:test :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin --rerun-tasks`。

默认 TEMP 的 Java AF_UNIX 连接失败；只对本构建进程及子 JVM 指定 `JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1` 后，最小 Selector 复现和基线测试通过，退出恢复原环境。没有修改系统防火墙、用户手机或产品配置。可在本工作树下的单独 PowerShell 进程重跑：

```powershell
$pizaiPreviousOptions = [Environment]::GetEnvironmentVariable('JAVA_TOOL_OPTIONS', 'Process')
try {
    $env:JAVA_TOOL_OPTIONS = '-Djdk.net.unixdomain.tmpdir=D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1'
    & 'D:/Codex/android-toolchain/jdk-extracted/jdk-17.0.20.1+1/bin/java.exe' `
        -classpath 'gradle/wrapper/gradle-wrapper.jar' org.gradle.wrapper.GradleWrapperMain `
        :app:test :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin --rerun-tasks --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Gradle gate failed' }
} finally {
    [Environment]::SetEnvironmentVariable('JAVA_TOOL_OPTIONS', $pizaiPreviousOptions, 'Process')
}
```

实际 RED 证据包括：48px 吸附阈值；缺失几何/插值接口；同起终点与时钟回退；面板移除失败与状态通知；临时展开被同模式刷新覆盖；ACTIVE 被未展开动作覆盖；过期边界回调；截图/退出仍残留任务；异步 update 与缩回首帧异常；狭窄终点锚点；两个窗口坐标；取消后 UP、多指、隐藏后长按、起止通知；shutdown 接口。已有正确行为的新增回归没有制造假 RED。

长期动作测试集中保留在 `app/src/test/java/com/jev/probe/pet/overlay/`；复用的关闭服务回归在 `app/src/test/java/com/jev/probe/capture/`，设备夹具位于对应 `androidTest` 子目录。AndroidTest 编译不等于设备执行。

## 独立审查与最终修复

新上下文审查整支 `f7b449d..63057c1`，结论 With fixes：0 Critical、5 Important、0 Minor。主 agent 按用户实际影响接受全部 Important，在一轮修复中复现 RED、实现 GREEN，再跑上述六变体门禁；没有再次派复审。最终修复提交 `af2a579`。

| 已修问题 | RED→GREEN 覆盖 |
|---|---|
| 关闭/移除失败后 screenshot lease 恢复面板 | `shutdown_during_capture_never_restores_the_open_panel`、`failed_panel_removal_during_capture_keeps_ownership_without_late_restore` |
| 迟到展开抢走新按住/拖动 | `delayed_tap_expansion_cannot_move_a_new_hold`、`delayed_tap_expansion_cannot_compete_with_a_new_drag` |
| 真实触摸/长按窗口异常逃逸 | `real_touch_update_failure_is_contained`、`real_touch_reposition_failure_is_contained`、`real_long_press_remove_failure_is_contained`、`callback_failure_clears_active_sequence` |
| 隐藏场景被旧本地动作恢复、初始 mode 未检查场景即 attach | `queued_local_tap_cannot_reopen_a_hidden_scene`、`old_local_tap_stays_stale_after_a_new_allowed_scene`、`mode_change_before_first_allowed_scene_never_attaches` |
| 真实内容窗口未随可用范围缩小 | `open_panel_remeasures_on_smaller_bounds_and_keeps_scroll_and_close_reachable`、`bubble_art_rebuilds_to_the_new_safe_width` |

每项最终 suite 均为 4854/4854。同聊天新消息不误拦本地操作、允许场景的新点击仍可用。`ChatCaptureShutdownTest` 夹具改为明确进入测试计算器场景后检查关闭服务，不能依赖初始模式自动创建窗口。运行时只增加内存中的本地动作场景有效性检查，没有增加持久字段。

Deferred minors：无。

## APK 与回滚

候选 APK：`apk/pizai-motion-a/JevAssistant-1.3-motion-a.apk`，37,607,718 bytes。

SHA-256：`F2EA2EA96300E9D7D068E1836635B48D871FA26D57B018AF575375016F86C5AE`；与最终 fresh build 的 `app-debug.apk` 完全一致。

`aapt dump badging` 核对 `com.jev.probe`、versionCode 4/versionName 1.3、minSdk 30/targetSdk 35、正常 MainActivity（非 probe）。`apksigner verify --print-certs` 对候选和回滚包均成功，签名证书 SHA-256 同为 `7b02aa0b29ec35f77de52c48bb0d3e75722a8c32bc9dde2a57fbd6666c501a46`。

未安装手机、未推送、未合并分支。候选与回滚副本不存放在 Gradle 管理的输出目录，避免重建清理额外文件。

回滚 APK 保留：`apk/pizai-motion-a/JevAssistant-1.3-unread-feedback.apk`，38,066,732 bytes。

SHA-256：`B0ED2AC81E8EBC076409F3B5AB2BB506961DE8C3F7BD68522B28A8D862F77B50`（本轮恢复后与历史完全一致）。完整重建清理了原构建目录的额外命名备份；已向用户披露并获明确授权，通过 USB 只读查询安装包路径并复制旧包恢复。没有重启、安装或读取手机密钥/聊天。本批未迁移 Room schema、密钥存储、OCR/模型协议或无障碍身份。同签名、同包名且另获安装授权后才可覆盖回滚，不需要卸载或清数据；本轮未实测设备安装与回滚。

本工作区原先存在聊天读取反馈和检测修复的未提交差分，已保留。构建使用实际工作树，包含这些既有修复；本批提交没有把它们混入。

## 真机待验（均未验）

- [ ] 授权覆盖安装，不卸载、不清数据；重启前保留未保存输入。
- [ ] 非隐私测试应用核对两边实际 peek 宽度、WindowManager 坐标、View 屏幕坐标和可点击区域。
- [ ] LOW 拖动松手、取消/第二指/新 DOWN、ACTIVE 中间停留和 48dp 近边吸附。
- [ ] 点按展开、闲置 8 秒缩回、长时间打开面板不缩回、关闭后重新计时。
- [ ] 输入法/旋转/锁屏、截图嵌套 lease、关闭服务或移除窗口后无迟到恢复。
- [ ] 始终一只猫；专用微信测试聊天分析及候选复制/填写仍正常，不截取私人聊天。
- [ ] 至少 30 分钟稳定性及耗电观察。

静态 flags 与 Robolectric 的通过不能代替 OEM 窗口布局验收。桌面仍沿用当前隐藏策略，本批没有桌面漫步或猫叫资源。

## 实施裁定

以下为全部实施裁定，按发生顺序记录；每项含判断错误的代价。

1. 构建进程及子 JVM 使用显式 AF_UNIX 临时连接目录，退出恢复原值；默认 TEMP 的失败已隔离复现。若判断错误由实际 Gradle 门禁拒绝，不改产品代码。
2. 紧邻几何接口测试合并，密度/中点的已正确规则只标回归，不声称单独 RED；减少重复编译。代价是隔离失败证据较少，由断言和全套回归补充。
3. 同一插值器边界合并运行，不为已有正确行为制造 RED；保留实际同起终点/时钟回退失败。代价是可能漏边界，由帧播放器及完整回归补充。
4. 复用 fake 增加 update 失败/隐藏取消注入点，以复现异步故障；仅测试用途。代价是 fake 可能遗漏 OEM 行为，最终又补真实 Surface→Host 故障回归，真机仍待验。
5. Host 增加 settling 标记，8 秒从完整展开而非提前 UP 开始；错误遗留可能禁止缩回，由完成/取消用例覆盖。
6. Host 增加 prepareShutdown 终止门禁，在等待 runtime 停止前取消并解绑；代价是多一个生命周期方法，猫/面板/lease 关闭回归覆盖。
7. 计划漏列 AndroidTest 的新构造接线，补共享调度器/时钟；代价是编译证据不能证明真机效果，设备待验。
8. APK 副本改存 `apk/pizai-motion-a/`，不放 Gradle 输出目录；重建误删副本后经授权只读恢复旧包，摘要/签名一致。代价是误清理可能失去交付物，已用独立目录及摘要核验隔离风险。
9. OEM 裁切、实际 40dp、系统栏/RTL/IME 坐标、命中和 30 分钟稳定性仍待真机，不由 JVM 推断。代价是真实裁切、点击或耗电可能不达标，须授权后实测。
10. 微信正文、真实模型网络、设备 Keystore/Room 历史升级和回滚仍待真机；本批不改协议/schema。代价是真实读取、保存或升级仍可能失败，不能以本地通过代替用户验收。
11. B 批步态/漫步与 C 批猫叫、听感/许可属后续已确认范围，不计为 A 完成或删除。代价是用户仍缺走动与声音，后续必须继续交付。
12. 新候选与 fresh build 摘要一致、回滚与历史一致，两包签名一致；只交付本地候选，不声称已安装。代价是 OEM 安装/集成仍可能失败，须另获安装授权验证。

清理未完成：删除本计划 `.superpowers/sdd/2026-10-09-pizai-drag-docking/` 一次性执行目录的命令被系统安全策略拒绝，32 个临时文件仍保留；没有改用其他通道绕过限制。需人工处理该明确目录，不能删除整个 `.superpowers`、工作树或其他计划。既有未提交修改、其他计划证据、长期测试及有效 APK 均保留。

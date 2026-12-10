# 皮崽自然动作本地验收候选

**真机待验，未安装。** 本文记录 B 批本地候选，不代表手机、OEM 悬浮行为、耗电或最终整分支审查通过。真实 HOME 没有可确认的非编辑输入焦点时保持停靠；不能为展示漫步放宽 UNKNOWN 门禁。C 声音尚未接入，候选音源、ASR、提醒、音乐均不算 B 已完成。

## 候选来源与本地结论

2026-10-10，`feature/pizai-v1`，构建源码 HEAD `e85db43de0b2f01b0b04d70c2db3c0becb99b2a0`，另包含既有 17 个 tracked dirty 修复与 2 个 untracked probe tests。不是 clean checkout 构建。本 Task 未改生产代码、Android 测试或绘画资源，仅添加验收、预览与资源校验资料。

| 检查 | 本轮实际结果 | 证据与边界 |
|---|---|---|
| fresh 全套门禁 | exit 0，224 actionable tasks 全部执行 | `:app:test :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin --continue --rerun-tasks --console=plain` |
| 六变体 JUnit XML | 5430 tests，0 failures / errors / skipped | 下表；未把旧 focused 131 或 Task4 full 5406 当本轮结果 |
| Lint Debug | 0 errors，21 warnings | XML：`app/build/reports/lint-results-debug.xml`；不是 pristine |
| runtime PNG / APK | 72/72，源码 bytes 与 APK bytes 及 RGBA 像素一致 | [validation_report.txt](../art/pizai-natural-motion-v1/validation_report.txt) |
| 旧资源 | 60/60 与 `e89504c` 源码 bytes、已验 edge APK 像素一致 | 5 张 bubble 保持 512×256；未改成角色尺寸 |
| 旧 dirty 文件 | 17/17 SHA-256 与 controller 表一致 | 本地 ledger `old-dirty-sha256.txt`；两份 probe tests 保留且未暂存 |
| 新帧人工观察 | 本轮逐张复看 12/12，未改图 | 两方向真实四相、方向站定、闭眼、尾巴变化、脸型/围巾/透明边界 |
| 浏览器 | controller 已补完本轮新预览复核：17/17 加载、七种姿态、64px 左右四相和扒边返回 | 实现进程连接失败后，controller 使用正常可用 Playwright 于02:05复核；唯一错误为favicon 404；工程预览不是手机 |
| 原生图形回归 | 本轮 Debug `PetAmbientRenderingTest` 10/10 | Robolectric SDK35 NATIVE graphics，64px window raster 对比；不是手机 |
| APK 身份与兼容 | 签名验证通过且与 edge 一致，权限差集空，schema 1 不变 | 详见候选信息及回滚；未运行安装或连接手机 |

| JUnit 变体 | classes | tests | failures | errors | skipped |
|---|---:|---:|---:|---:|---:|
| testDebugUnitTest | 121 | 877 | 0 | 0 | 0 |
| testProbeAUnitTest | 130 | 919 | 0 | 0 | 0 |
| testProbeBUnitTest | 130 | 919 | 0 | 0 | 0 |
| testProbeCUnitTest | 130 | 919 | 0 | 0 | 0 |
| testProbeDUnitTest | 130 | 919 | 0 | 0 | 0 |
| testReleaseUnitTest | 121 | 877 | 0 | 0 | 0 |

构建输出还有 KAPT 未识别 `room.schemaLocation` / `kapt.kotlin.generated` 选项（此次捕获的本地化前缀乱码）、Gradle 9 弃用、未使用 `eventPackage` 参数和 OCR `.so` 无法 strip 的提示。Lint 21 项分组为 UnusedAttribute 1、UseCompatLoadingForDrawables 1、ChromeOsAbiSupport 1、ObsoleteSdkInt 4、KaptUsageInsteadOfKsp 1、IconDuplicates 5、ViewConstructor 1、ClickableViewAccessibility 1、SetTextI18n 4、RtlHardcoded 2。本 Task 没有借验收改动这些既存问题。

## 重跑本地验收

在该 worktree 执行，进程级变量在 finally 恢复；不改系统 HOME、签名配置或网络设置，不读私钥。`-Duser.home` 保持既有 debug 签名；若签名不同，停止交付。

```powershell
$pizaiEnv = @{}
foreach ($pizaiKey in @('JAVA_HOME','ANDROID_HOME','GRADLE_USER_HOME','JAVA_TOOL_OPTIONS')) {
    $pizaiEnv[$pizaiKey] = [Environment]::GetEnvironmentVariable($pizaiKey, 'Process')
}
New-Item -ItemType Directory -Force 'app/build/task5' | Out-Null
try {
    $env:JAVA_HOME = 'D:/Codex/android-toolchain/jdk-extracted/jdk-17.0.20.1+1'
    $env:ANDROID_HOME = 'D:/Codex/android-toolchain/sdk'
    $env:GRADLE_USER_HOME = 'C:/Users/Administrator/.gradle'
    $env:JAVA_TOOL_OPTIONS = '-Djdk.net.unixdomain.tmpdir=D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1 -Duser.home=C:/Users/Administrator'
    & "$env:JAVA_HOME/bin/java.exe" -classpath gradle/wrapper/gradle-wrapper.jar org.gradle.wrapper.GradleWrapperMain :app:test :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin --continue --rerun-tasks --console=plain *> 'app/build/task5/fresh-gate.log'
    $pizaiExit = $LASTEXITCODE
    Set-Content 'app/build/task5/fresh-gate.exit' $pizaiExit
    Get-Content 'app/build/task5/fresh-gate.log'
} finally {
    foreach ($pizaiKey in $pizaiEnv.Keys) {
        [Environment]::SetEnvironmentVariable($pizaiKey, $pizaiEnv[$pizaiKey], 'Process')
    }
}
```

仅成功构建后核验和复制候选。资源脚本使用本机 Python 3.13 / Pillow 12.3.0，不进入 Android 依赖；APK 内 PNG 可能被编译器优化，脚本同时检查 bytes 与解码 RGBA8 像素 SHA-256，本轮 byte changes 为 0。

```powershell
python art/pizai-natural-motion-v1/validate.py --apk apk/pizai-natural-motion/JevAssistant-1.3-natural-motion.apk --edge apk/pizai-edge-peek/JevAssistant-1.3-edge-peek.apk
git diff --check
Get-FileHash apk/pizai-natural-motion/JevAssistant-1.3-natural-motion.apk
```

预览：在仓库根运行 `python -m http.server 8765 --bind 127.0.0.1`，打开 `http://127.0.0.1:8765/art/pizai-natural-motion-v1/preview.html`。页面提供左右 64px 循环、128px 四相逐帧、全部七种 ambient catalog 姿态、脚底呼吸和扒边返回工程模拟。有限动作重复只用于审核，页内模拟不证明产品生命周期。结束关闭自己启动的服务，本轮已关闭且 8765 无 listener。

## B 行为证据与尚存事项

继续使用原 `ChatCaptureComposition`、唯一 `PetOverlayHost`、原分析与单 `PetActivityCoordinator`；`applyPlacement` 是位置出口。HOME 使用系统解析；own/SystemUI/未知状态保守拒绝。程序负责安全几何、权限、输入状态和代次取消，不新增模型动作枚举或桌面图标业务推断。

| B 约束 | 本轮 fresh 行为回归（Debug） | 结论 |
|---|---|---|
| 两模式等待与安全路线 | PetActivityPolicyTest 14 | LOW 60–120s、ACTIVE 20–45s；HOME 下半区水平短走、CHAT 原侧 32dp 边带 / 112dp 输入保留，密度换算与非法几何拒绝 |
| 唯一 host / 同步抢占 / 稳定位置 | PetAmbientHostTest 27 | 240ms 转身先于 2–6s 线性走步；终点保存一次；LOW 8s 后返回；触摸/面板/分析/lease/bounds/mode/关闭取消旧回调 |
| 真实帧 / 呼吸 / 渲染失败 | PetAmbientRenderingTest 10 | 左右四相固定矩阵 raster、finite blink/tail、固定脚底小幅呼吸；预检缺帧与异步第2帧失败冻结位移，旧失败不取消新分析 |
| 单计时器 / close fence | PetActivityCoordinatorTest 10 | 重复上下文不推迟活动，重入、迟到回调和 owner 更替取消；hidden 后不继续旧 walk |
| Android 输入/权限/HOME | AndroidPetSceneObserverTest 15 | null/unconfirmed focus 为 UNKNOWN；确认非编辑 focus 才 CLEAR，IME/editable 为 BLOCKED；HOME 切换/查询失败、屏幕锁定、AppOps/接收器释放 |
| 真 composition / 设置 / 单猫 | ChatCaptureAmbientSceneTest 5、PetFixedPositionSettingsTest 1、AndroidOverlayLifecycleTest 11 | 实际接线的 HOME / null focus / 固定模式 / 截图 lease / 撤权与终态取消；窗口重复 attach 不新增窗口；shadow 不是手机 |

ledger 跨任务事项：Task1 默认 inputReserve Int 溢出已由 Task3 long 算术修正，本轮对应行为测试通过；Task2 实际资源与 Task4 场景接线已由上列 fresh native/composition 覆盖；稳定位置、隐藏、lease、render latch 的跨任务证据已归并。Task3 既有单帧 STAND 加载 Exception 仍走 `window_update_failed` 而非异步多帧 `resource_render_failed` latch，是已登记的终审关注，不在本 Task 擅自扩展修复。KAPT/Gradle/Lint 告警留维护记录。B5 独立任务审查和 B+C 末尾整分支最强审查由 controller 执行，本文件仅自审与机器事实。

## 候选包与回滚

| 项目 | B 候选 | 扒边回滚基线 |
|---|---|---|
| 文件 | `apk/pizai-natural-motion/JevAssistant-1.3-natural-motion.apk` | `apk/pizai-edge-peek/JevAssistant-1.3-edge-peek.apk` |
| SHA-256 | `5D982C1D0561C4B2737BFF688B760A97F11A05394D273E37529C7E37BD362594` | `EFC55AE0C058E752FB432C2752C1E22250A6590B4E1FDBE736DBEADCD7F15713` |
| 大小 | 40,186,445 bytes | 38,134,496 bytes |
| package / version | `com.jev.probe` / code 4 / name 1.3 | 相同 |
| SDK | min 30 / target 35 | 相同 |
| signer certificate SHA-256 | `7b02aa0b29ec35f77de52c48bb0d3e75722a8c32bc9dde2a57fbd6666c501a46` | 相同；1 signer，v2 验证通过 |

两包均含 INTERNET、SYSTEM_ALERT_WINDOW、FOREGROUND_SERVICE、FOREGROUND_SERVICE_SPECIAL_USE、POST_NOTIFICATIONS、ACCESS_NETWORK_STATE 与包内 DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION；权限差集为空。HOME `<queries>` 不属于新增权限。所有 6 个 service 声明语义一致，无新增悬浮 service；无障碍身份仍为 `com.google.android.accessibility.selecttospeak.SelectToSpeakService`、BIND_ACCESSIBILITY_SERVICE、既有 `res/xml/config_disguised.xml`。该 APK 内配置 bytes SHA-256 两包均为 `dc9bbf05fb12b6554f07790d7ecb25efc8404de03dbc2637aab1e6939a8b49d5`。

Room schema version 1，identityHash `c420e2f67524e99e0176161f9fe82513`，schema JSON SHA-256 `92654d7161bba7d98ef09ff28116071d44db9bc88706457f04cb238a7aaea283`；源码与 `e89504c` 无差异，无迁移升级。新固定位置是普通 prefs，旧版可忽略，不清数据。回滚时由 controller 保留所有既有已验 APK，待用户现场重新授权后使用已验 edge 包恢复；同签名/包名/schema 是本地兼容证据，实际覆盖安装仍待设备验证。源码回滚只撤销 B 指定提交范围，先核对旧 dirty 修复，不使用整工作区 reset 或覆盖用户数据。

## 设备验收清单

以下全部未运行；需要用户回到现场重新授权。不得把 AndroidTest 编译、native raster 或资源在 APK 中存在勾成设备通过。

- [ ] 真实 HOME 可确认输入状态时的桌面短走、固定位置开关与手动拖动；无可确认 focus 时安静停靠。
- [ ] 聊天 LOW 停靠、ACTIVE 原侧边带、正文与输入区避让。
- [ ] IME、输入焦点、面板、分析与手势打断，关闭后的迟到帧不复活。
- [ ] 旋转、窄屏、density/insets、厂商 HOME 切换与图标遮挡。
- [ ] 锁屏、撤权、截屏 lease 的最终恢复，单猫/单窗口与服务重建。
- [ ] 至少 30 分钟稳定性、后台表现、耗电与默认低打扰体验。

Evidence → Finding → Path：fresh JUnit/Lint/构建和逐 PNG hash → 本地机器门禁通过且候选可追溯 → 用户现场授权后按上述设备项验收；设备验收与 controller 独立审查尚未完成，不能发布通过。

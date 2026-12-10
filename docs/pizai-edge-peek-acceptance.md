# 皮崽扒边探头：实施与验收

状态：本地交付门禁通过；2026-10-09 20:44 已按用户“覆盖安装”授权通过USB安装，安装包身份与基础启动核验通过。实际扒边/触摸/眨眼仍待用户真机确认。

## 本批范围

- 低打扰闲置时，左右分别采用斜探头、双爪扒住竖边的真实角色图，不用旋转站立猫冒充。
- 停稳每 8 秒闭眼 120ms。重复 IDLE/可用边界通知不重置等待；拖动取消眨眼并显示完整身体。
- 复用已有 240ms 位移动画，同步淡入淡出两种姿态；这是运行时过渡，不是逐帧生成式变形。面板保持打开时不自动缩回，关闭后沿用 8 秒计时。
- 扒边只接管 IDLE，分析/互动动作仍按原矩阵、原位置显示。不主动扩大窗口，不改变模型协议、聊天采集、密钥或无障碍身份。
- 唯一 64dp 宠物窗口，40dp 低打扰可见区域，未扩大透明触摸容器。沿用原几何和位置保存方式。
- 复用 `FrameSequencePlayer` 播放眨眼；与全身动作互斥，隐藏暂停，detach 清理。shutdown 在等待 runtime 停止前明确暂停两个播放器。

自由走动、其他自然动作和本地猫叫仍属下一批，不计本批完成或删除。桌面隐藏策略保持不变。

## TDD / 审查

测试集中在 `app/src/test/java/com/jev/probe/pet/overlay/`，无新增生产目录中的测试工具。
以下保留历史 RED 和审查证据，当前结果见“最终本地门禁”。

- 基线 `:app:testDebugUnitTest --rerun-tasks`：111 组，781 项，零失败。
- `PetDockAssetTest` 首次 RED：缺少 `pet_dock_left_open.png`；拷贝后明确因 1254 而不是 512 失败，没有放宽尺寸断言。
- `AndroidPetDockTest` 使用 SDK35 Robolectric NATIVE，在真实 `AndroidPetWindowSurface → PetOverlayHost → PetSpriteView` 上绘制实际像素。资源到位、代码未接入时 5 项中 4 项真实失败，不只用缺文件作为功能 RED。
- 第一轮审查：0 Critical、2 Important、1 Minor。非 IDLE 被吞、shutdown 等待间隙全身帧仍运行，各自补真实 RED 后修复。中间帧改为已知 x=337、扒边占比9/32的精确像素断言，空白/第三帧不能通过。
- 修复后9项 native 通过，覆盖左右、眨眼等待、拖动/模式切换、面板占用、截图隐藏、detach、非 IDLE 优先级及 shutdown 间隙。
- 参考矩阵写成独立 float32 字面值；一次试跑因参考矩阵末位精度差导致像素通道差1，查明后更正测试夹具，不放宽真实像素比较。

全量门禁：`:app:test :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin --continue --rerun-tasks --console=plain`，224任务实际执行，5分18秒，因资源尺寸 BUILD FAILED。Debug/Release各791项，Probe A/B/C/D各833项，共4914项；每变体只有 `PetDockAssetTest` 失败，均为 `pet_dock_left_open.png expected:<512> but was:<1254>`，没有错误/跳过。其余4908项通过。Lint Debug 20 Warning、0 Error；APK与AndroidTest Kotlin编译通过，未运行设备 instrumentation。不能称为完整通过或可安装候选。

该全变体试跑后，自审又补 LOW IDLE shutdown 的晚到动作测试，实测RED：暂停播放器仍不能阻止晚到非IDLE枚举改变绘制姿态。根因是 Host.play 缺少现有终止门禁；已在入口补 `!motionStopped`，没有新增持久字段或另一套取消状态。

末次运行 `:app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin --continue --console=plain`：40秒，792项中791项通过，唯一失败仍为上述尺寸断言，零错误/跳过；其中10项 native 全通过。Lint仍20 Warning、0 Error，APK与AndroidTest Kotlin编译通过。尺寸仍不达标，因此没有复制/命名为最终交付APK，也没有提交代码。最终六变体门禁须在资源规范化后重新运行，不能使用末次修改前的六变体数据代替。

## 素材规范化

四张独立 RGBA 生成母版、来源摘要、逐张审核、实际提示词保存在 `art/pizai-edge-peek-v1/README.md`；生产资源文件名为 `pet_dock_{left,right}_{open,closed}.png`。原有56份资源完整保留，原始文件摘要测试没有修改。

用户明确同意程序整理后，使用 Windows 标准 System.Drawing 等比缩放到 512×512 透明画布；四张母版摘要未变，没有重画或阈值抠图。`normalize.ps1` 保留为复现工具，同侧睁闭眼共用固定变换。

本轮先运行尺寸测试，确认原始1254尺寸的RED；初次按主要可见主体高度缩放，六变体再次真实RED（每变体仅安全下边距失败，合计4920项中6项失败）。排查发现母版存在低透明度散点，不能只用alpha>16的主体包络拟合。改为公共源图y=37..1236范围统一缩放到目标y=32..480，不删像素、不放宽断言。比例448/1200，主要可见角色约372..378px；左/右抓边线x=192/320，与64dp窗口、40dp可见宽度对应。

逐张运行PNG及64px裁切、2倍放大、深浅背景已复查，小尺寸未见明显整体跳动；不声称原始睁闭眼在眼睛之外逐像素相同。浏览器预览和绘制后切帧载入检查通过，原生播放器时序由10项native回归保护；OEM裁切仍需手机确认。逐文件尺寸、RGBA、四角透明、非零alpha安全边距、摘要见 `art/pizai-edge-peek-v1/validation_report.txt`。

## 最终本地门禁

规范化后重新完整执行：

```text
:app:test :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin --continue --rerun-tasks --console=plain
```

JDK17、SDK35；进程内 `JAVA_TOOL_OPTIONS=-Djdk.net.unixdomain.tmpdir=D:/Codex/jev-chat-jarvis/.worktrees/pizai-v1`，未改系统环境变量。

`BUILD SUCCESSFUL`，4分17秒，224任务实际执行。重新读取各变体JUnit XML：

| 变体 | 测试组 | 测试项 | 失败 / 错误 / 跳过 |
| --- | ---: | ---: | --- |
| Debug | 113 | 792 | 0 / 0 / 0 |
| Release | 113 | 792 | 0 / 0 / 0 |
| Probe A/B/C/D（各） | 122 | 834 | 0 / 0 / 0 |

共4920项全部通过，包括Debug的10项 `AndroidPetDockTest` 和资源门禁。原有56份PNG的固定摘要测试通过。Lint Debug 20个既有Warning、0 Error，未新增告警；保留既有未使用参数、kapt处理器选项、Gradle弃用和OCR native库无法strip的构建提示，不把它们称为零警告。APK与AndroidTest Kotlin编译通过，未运行设备instrumentation。

规范化脚本再次执行，四张输出摘要与通过门禁时一致；APK内四张PNG均存在，与源资源逐字节SHA-256一致。与旧运动A包比较，manifest权限列表没有差异。

候选文件：`apk/pizai-edge-peek/JevAssistant-1.3-edge-peek.apk`，38134496字节；SHA-256 `EFC55AE0C058E752FB432C2752C1E22250A6590B4E1FDBE736DBEADCD7F15713`，与fresh构建的 `app-debug.apk`一致。

`apksigner verify --verbose --print-certs`通过，v2签名；证书SHA-256 `7b02aa0b29ec35f77de52c48bb0d3e75722a8c32bc9dde2a57fbd6666c501a46`与旧皮崽一致。`aapt dump badging`确认package=`com.jev.probe`、versionCode=4、versionName=1.3、minSdk=30、targetSdk=35、正常入口 `com.jev.probe.MainActivity`，不是检测包。仅产出本地候选，不表示已经安装或发布。

## 隔离与设备边界

实现工作树 `.worktrees/pizai-v1`，分支 `feature/pizai-v1`，起点 `2fb4303`；本批单独保留在该分支，未合并、未推送。开始时17份既有已跟踪未提交文件的摘要全部保持不变，既有两个未跟踪probe测试也未编辑。本批APK使用完整工作树构建，包含这些既有修复；不能声称它只来自干净HEAD，也不把既有未提交修复混入本批提交。

旧运动A与回滚APK摘要仍分别为 `F2EA2EA96300E9D7D068E1836635B48D871FA26D57B018AF575375016F86C5AE`、`B0ED2AC81E8EBC076409F3B5AB2BB506961DE8C3F7BD68522B28A8D862F77B50`，完整保留。系统显示同为1.3不代表APK内容相同，候选用独立文件名和摘要区分。

用户明确回复“覆盖安装”后，针对唯一已授权USB设备执行 `adb install -r apk/pizai-edge-peek/JevAssistant-1.3-edge-peek.apk`，返回Success、退出码0。安装前手机APK摘要确认与旧运动A备份完全一致，无须额外复制重复备份。安装后重新通过`pm path`定位手机base.apk，再用设备端sha256sum确认其摘要为上述候选的`EFC55AE0...7F15713`，不是只依赖版本号或安装命令回执。

系统包记录lastUpdateTime=2026-10-09 20:44:10；firstInstallTime=2026-10-09 15:55:24及ceDataInode/deDataInode安装前后均未变。没有执行卸载、清数据或修改系统权限。Jev无障碍启用组件安装前后相同。`am start -W -n com.jev.probe/.MainActivity`返回Status: ok，进程存在。未读取密钥、应用私有配置或聊天内容，未截图；配置具体值仍由用户在手机上确认。

只读服务核验：`dumpsys accessibility`的Bound services包含Jev助手，Binding/Crashed services为空；`dumpsys activity services com.jev.probe`存在SelectToSpeakService的ServiceRecord及系统ConnectionRecord，关联当前应用进程；KeepAliveService为foreground。当前进程crash缓冲中无FATAL EXCEPTION标记。这不等同于视觉验收。首次用完整组件名匹配Bound services未命中，是该OEM在这一行只输出服务label；已用实际ServiceRecord/ConnectionRecord核实，不因此重装或修改无障碍开关。

待真机：两边屏幕实际裁切、双爪抓边/头部可见、命中区域、8秒展开缩回、旋转/输入法、始终一只猫、专用微信测试聊天分析不退化、长时间耗电。JVM整体View的像素绘制不能替代OEM屏幕边缘裁切。

本轮7份一次性预览截图/快照/日志已删除（不可从仓库恢复，可用保留的preview页重新生成），本地预览服务已停止、预览浏览器已关闭。新增母版用于溯源，规范化脚本和preview页用于后续素材复查，测试用于长期回归，均保留且不打入APK。前一批被系统拒绝删除的32份一次性文件不属于本批，未改用别的通道重试删除。

# 手机测试修复记录

## 用户批准重新安装皮崽（2026-10-09）

原版当前测试聊天分析验收后，用户要求重新安装皮崽。先说明同包名不同签名无法直接覆盖，卸载会删除原版密钥、设置及本地记录，原版安装包仍保留但当前私有数据不能保证恢复；用户明确答复“保留了，卸载”，批准此切换。

- 执行前重新确认 USB 设备 `7d88c0e1` 已授权、活动 Android user 为 `0`，Jev 仅安装于该用户；手机原版 APK 摘要仍与作者 v1.3 一致。皮崽目标包及作者原版重新安装包均重新校验摘要，未使用探针或旧中间包。
- `adb uninstall com.jev.probe` 返回 `Success`，原版及其本地数据随卸载移除。随后安装 `JevAssistant-1.3-unread-feedback.apk` 返回 `Success`；未操作微信、导出聊天或密钥、恢复旧备份、改生产代码或重新构建。
- 安装后再次读取手机实际 APK 摘要，确认为 `B0ED2AC81E8EBC076409F3B5AB2BB506961DE8C3F7BD68522B28A8D862F77B50`，与核验后的皮崽目标包一致。设备版本 `1.3` / `versionCode=4`，安装及更新时间为 `2026-10-09 15:55:24`。
- 显式启动产品 `.MainActivity` 返回 `Status: ok`，只读活动元数据确认首页已在前台。无障碍当前未启用，悬浮 app-op 为默认状态；未通过 adb 替用户开启权限。用户需重新授权、填写模型设置后再验证宠物显示和微信分析。本次仅确认安装和首页启动，不将它扩大为皮崽微信读取、分析或长期稳定验收通过。

## 作者原版恢复可用的只读对照（2026-10-09）

用户反馈作者原版今天在微信中出现悬浮球并能分析，昨天微信中不显示、其他应用中显示但分析无效。本轮只保留工作现场并核对系统元数据；不换包、不重启应用、不改手机设置、不截图、不读取聊天正文或密钥。

- USB 最初为 `unauthorized`；只核对并刷新电脑端该手机的调试连接，用户重新确认授权后转为 `device`。这只是诊断连接恢复，不是微信分析恢复的证据。
- 手机实际安装包 SHA-256 为 `EF3BBCAF3C639CDE9242ABC328B7A2BD330EBCFDF9E7616284089F524740AD5D`，与作者原版 v1.3 完全相同；`versionCode=4`、非 debuggable，安装及最后更新时间仍为 `2026-10-08 19:36:46`。微信仍为 `8.0.74` / `versionCode=3120`，最后更新时间 `2026-06-15 05:46:10`。本次恢复不能归因于两者升级。
- 原 `SelectToSpeakService` 已启用且绑定，产品进程、采集服务及 `KeepAliveService` 均存在，悬浮窗 app-op 为 `allow`。
- 用户打开能分析的微信聊天后，北京时间 `15:32:19` 的只读窗口检查确认微信在前台：一个微信窗口有 surface、可见且在屏；一个 Jev `APPLICATION_OVERLAY` 窗口有 surface、可见且在屏，没有强制隐藏标记。
- 复核前台微信窗口的完整 `fl` / `pfl` 字段：当前没有 `SECURE` 或 `HIDE_NON_SYSTEM_OVERLAY_WINDOWS`。此前 10 月 8 日保护检查曾确认可见微信窗口含 `SECURE`，探针截图也曾失败码 `6`。这是值得追踪的状态差异，但不是同包、同会话、仅改变一个变量的严格对照，不能据此认定谁施加/取消保护，不能把截图保护等同于文字节点保护，更不能推定当前实际截图必然成功。
- 检查时系统 uptime 约 41.5 天，不支持手机在昨晚到今天期间重启的假设。没有查到足够的应用启动历史解释恢复时点。
- 当前产品进程未取到可用 `JEVASSIST` 日志；计数为零不代表没有读取或没有分析。昨天失败的具体分支、恢复触发因素仍未确认。先请用户只核对已有分析卡片是否有固定 OCR 提示，不要求发送结果正文。
- 用户最初确认当前页面“没有，我还没点分析当前对话”。这不是已完成分析后的阴性 OCR 标记证据，不能由该回答认定使用了控件树。随后用户在专用测试聊天中手动分析，并明确确认结果对应当前测试聊天，且没有“OCR 未分边，把全部消息当作对方所说”的提示。本次当前聊天分析通过用户真机验收，没有读取或导出分析正文。固定原版提交 `971b137cee9fa05a6b40f3c08041ff2bdc84a4a3` 的微信全屏 OCR 快照附带该提示，分析时设置并渲染到结果卡片；因此反馈更符合直接读取无障碍文字的路径，这是源码结合用户反馈的推断，不是运行日志证明。
- 只读比较作者原版与当前皮崽恢复 APK 的实际打包 Manifest 和无障碍 XML：两者服务类名相同，`accessibilityEventTypes=0xffffffff`、`accessibilityFlags=0x52`、`notificationTimeout=100`，读取窗口内容、截图能力及 `isAccessibilityTool` 均启用。作者原版 XML 路径经资源缩名为 `res/FD.xml`，由 Manifest 引用的资源表解析后读取，未将原路径不存在误判为配置缺失。当前皮崽恢复包为 `JevAssistant-1.3-unread-feedback.apk`，并非探针包；未发现这些声明被改造丢失。两者签名、debuggable 和实际运行逻辑仍不同，这个静态比较不能证明真机行为完全相同。

用户对当前专用测试聊天的分析验收与系统“悬浮窗正在显示”的证据分别记录；没有将它们扩大为自动验证分析正文、回复正确或长期稳定通过。原版和皮崽的签名、debuggable、运行逻辑及私有数据有差异，未重装皮崽做同一工作状态下的对照，不能判定改造一定有问题或一定无问题。此前服务类名/tool 四组实验的结论仅适用于当时失败现场，不扩大成永久不兼容或永久无收益。本轮未改生产代码、构建、安装或修改手机设置，继续保留手机上当前可用的作者原版。

## 微信多窗口节点对照（2026-10-08，已采集并恢复）

用户批准节点模式诊断，并明确同意 USB 临时覆盖、结束后恢复当前提示修复版。目标只核对是否旧流程取错窗口，不修复微信保护或更改正式服务配置。操作与判定见 `docs/probe_spec.md` 当前实验段。

- 复核旧探针只有 `rootInActiveWindow`。D 新入口同时统计活动根和最多 16 个可访问窗口，共享 6000 次节点尝试预算；失败不返还额度。逐节点确认微信包名，外包/未知包子树不读内容，系统声明有子节点但获取为 `null` 时明确失败；结束复核前景包和窗口 id。
- D 检测页只有“多窗口检测（不截图）”入口；8 秒延迟、用户手动发起，不调用截图、OCR 或模型，也不自动记录事件来源包名。新增报告字段只有窗口元数据、计数、布尔及固定失败枚举，保留既有设备/构建元数据，不保存原文、完整树、窗口标题或陌生包名。
- 新增 19 项测试统一放在 `app/src/testProbe/java/com/jev/probe/pet/probe/` 的两份测试中。第一批 9 项先因新路径缺失而断言失败，再 GREEN；加强真实 D UI、外包/未知包读取副作用、前景切换、晚期异常预算后，14 项 Android 测试有 7 项按预期 RED，修复后 GREEN。独立审查发现空子节点被当作不存在，新增单项先 RED，再按既有失败路径最小修复。
- 最终完整 `:app:test :app:lintDebug :app:lintProbeD :app:assembleDebug :app:assembleProbeD` 构建成功。Debug/Release 各 105 suite、728 项；Probe A/B/C/D 各 114 suite、770 项，均 0 失败/错误/跳过。同一套测试的不同变体，不是数千项独立新增用例。lint Debug 0 错误/18 警告，Probe D 0 错误/23 警告；注解处理和 Gradle 弃用提示仍存在。独立审查最终没有剩余源码阻断；已收窄文档元数据表述。
- 用户已手动关闭 Jev 无障碍，并只读确认不在已启用列表。安装前手机实际包 SHA-256 与当前恢复基线一致：`B0ED2AC81E8EBC076409F3B5AB2BB506961DE8C3F7BD68522B28A8D862F77B50`。恢复包保留在 `app/build/outputs/apk/debug/JevAssistant-1.3-unread-feedback.apk`，不能误用更早的 USB 基线。
- 已覆盖安装 `app/build/outputs/apk/probeD/JevAssistant-1.3-window-probe.apk`，38,149,957 字节；安装与设备包 SHA-256 均为 `4F93193907FBF17BC704841EFB9C8D432A7C08DE1F8A418709994AB034969AE6`，签名证书与恢复包相同。设备版本为 `1.3-probe-d` / `versionCode=4`，启动入口为 `.probe.ProbeActivity`；实验服务类名/tool/flags 不变，Manifest 未含产品 MainActivity 或 KeepAliveService。已打开检测页，未由 adb 触发采集或开启无障碍。
- 本轮覆盖前后模型文件摘要均为 `392705d470ec7e0ef02cdf621c80b4858a093d331733de4d8df6347b5aad0b48`，普通设置摘要均为 `abc94d9509eb60cca80aafded1b0ce087d0d916bf35490327b90e12c5a19b5bc`；只读摘要，不查看密钥或偏好。普通设置与上一轮结束时不同，不能将本轮安装前后不变扩大成全部诊断期间不变。
- 用户完成手动采集后，取得一份 `D_WECHAT_WINDOWS_1791457123402_32e6ef08-ec2e-4d16-acfc-fdfd36751d3a.json`，时间为北京时间 18:58:43。核对 `schemaVersion=2`、`captureMode=WINDOW_NODES_ONLY`、目标包为微信、失败原因为空；窗口枚举成功、没有窗口/节点截断、排除子树、空子节点或读取错误，首末活动包及窗口 id 一致。用户确认按专用测试聊天采集，但报告不能独立验证不可读取的会话标题。
- 系统向无障碍暴露 2 个窗口：`5702` 为 type=3、非活动/非焦点、目标包不匹配，只记录元数据，不读内容；`5676` 为 type=1、活动且有焦点、目标包匹配微信。后者与活动根 id 相同，两次统计均为 1 节点、0 文字、固定句命中 0/3，标题及输入框不可得，尝试数各 1（总计 2）。未发现另一扇可访问且能读到文字的微信窗口。
- 本样本不支持“只因 rootInActiveWindow 选错窗口”的假设；没有把非微信窗口误算成微信空窗口。此处只覆盖无障碍当前可访问窗口，不能保证系统所有窗口都已暴露，也不能将之前 WindowManager 的四个微信窗口元数据与本次可访问窗口数量等同。仍不能确认微信或 ROM 为什么不提供文字，未恢复微信分析。
- 本次没有请求截图或 OCR，因此 `screenshotSucceeded=false`、失败码/耗时为空表示未执行，不是新的安全截图失败证据。旧四组 secure-window 失败证据仍按原记录保留。
- 采集后模型配置与普通设置摘要仍与本轮安装前一致。用户手动关闭检测服务后，只读确认 Jev 不在启用列表，再覆盖恢复 `JevAssistant-1.3-unread-feedback.apk`，安装返回成功；重新核对手机实际包 SHA-256 为 `B0ED2AC81E8EBC076409F3B5AB2BB506961DE8C3F7BD68522B28A8D862F77B50`，版本恢复为 `1.3` / `versionCode=4`，已成功打开产品 `.MainActivity`。
- 恢复并打开首页后，模型配置与普通设置摘要仍与本轮安装前一致。新诊断报告仍保留在应用私有目录，具有诊断价值，不删除。恢复时无障碍保持用户关闭状态；随后用户手动重新开启，并反馈皮崽“正常出现”。只读确认 Jev 已在启用列表，产品无障碍服务和 `KeepAliveService` 的服务记录均存在。因此本次恢复后的宠物显示验收通过，不扩大为长期重复猫、全部面板路径或微信读取/分析已通过。未卸载、清数据、修改系统保护、运行全套真机测试、提交或推送。

## 微信读取失败反馈与服务身份核对（2026-10-08，后续修复）

用户批准继续只读兼容诊断并修复点击分析时没有说明的问题。此修复不更改服务类名、`isAccessibilityTool` 或系统隐私保护，也不增加聊天采集方式。

### 新证据与身份说明

- GitHub 初始提交 `ea99f43db8522a33e2d5aa79bd807d40b6c28a7b` 的 Manifest 已注册 `com.google.android.accessibility.selecttospeak.SelectToSpeakService`。当前产品的 Gradle 默认声明、生产壳类和手机已启用服务仍使用该类名。实际应用包名为 `com.jev.probe`，类继承项目自己的采集服务；不是 Google 服务，也没有因此获得 Google 的签名或系统权限。
- 原版与当前 `config_disguised.xml` 均声明 `isAccessibilityTool=true`。这是独立的服务用途标记，不等同于 Google 类名。上游报告的微信 8.0.78 可读性不能替代本设备四组实验；当前没有证据表明该名称在此设备上有收益。已将生产壳类的过强注释改为历史兼容说明，运行配置未变。
- 用户将手机停在专用测试聊天后，只读检查窗口元数据：匹配到 4 个微信窗口，其中唯一可见且有 surface 的微信窗口含 `SECURE` 标记；另查显示窗口元数据确认当前焦点属于微信。没有导出窗口标题、聊天文字、节点树或截图。此结果证实当前截图保护存在，不证明保护由微信代码还是 ROM 设置施加，也不能单独解释无障碍文字为空。
- 只读系统版本：Android 16，`PKX110_16.0.10.500(CN01)`，Oplus ROM `V16.1.0`，安全补丁 `2026-08-01`。没有修改应用锁、隐私空间、无障碍开关或截图保护。
- 用户确认微信和分身均未开启应用锁，当前测试使用原微信；可见受保护微信窗口所属 Android user 为 `0`。不能据此把分身认定为原因，也未卸载分身或修改其设置。

### 反馈修复与范围

- `manualAnalyze()` 不再在缺少有效聊天快照时无提示返回：说明“尚未读到当前聊天文字”，提醒先进入具体聊天，不把它误报为缺少知识库、历史或密钥。
- 采集尚未完成时，说明“正在读取当前聊天，请稍后再点分析”，不分析旧快照，不自动新增模型或 OCR 请求。
- 关闭、禁用、悬浮权限不可用或窗口已切换时，不重新打开过期提示。复用现有结果面板，重复的空扫描不会把解释闪掉。
- 独立审查发现等待提示可能保留旧候选；先复现，再在现有错误投影中清除候选、来源与保留候选。保留判断阶段状态与 Flow 的延迟结果，避免同一快照确认后把真正的回复失败吞掉。
- 已批准的旧候选动作可能排队等待 UI 线程；在实际显示前检查面板是否处于读取反馈状态，拒绝过期动作并记录 `Failed(STALE_CONTEXT)`，不伪造成功。正常的新结果清除反馈后仍可展示。没有重写 Runtime 或 Flow 的门禁、排队与延迟结果机制。
- 这只修复用户反馈，不解除微信保护、不恢复聊天可读性。仍未证明微信分析已可用。

### 本地验证

- 在统一 `app/src/test/java/com/jev/probe/pet` 的 `capture` 与 `overlay` 子目录补 8 个回归用例。先运行 33 项定向测试，4 项按预期因静默返回/面板没有解释而失败；最小实现后相同 33 项通过。审查后加强正常/降级两路旧候选用例，并补同一快照确认后延迟回复失败可见性的时序用例；两项定向检查中旧候选按预期 RED，修正错误投影后完整 suite GREEN。
- 再用真实 Runtime、暂停的 UI 队列与实际反馈适配器复现“旧批准动作覆盖等待提示”；新增用例先因旧候选复活而 RED，末端检查修复后 GREEN，且同一用例验证正常新结果仍可显示。
- 最终重新执行全套 `:app:testDebugUnitTest`、`:app:lintDebug` 与 `:app:assembleDebug` 成功。单元测试 105 个 suite、728 项，0 失败/错误/跳过。静态检查 0 错误、18 条警告；构建工具仍提示 SDK XML、注解处理与 Gradle 弃用警告，未将其称作无警告构建。`git diff --check` 通过。
- 独立审查完成复审，无剩余阻断项。未运行可能清除生产偏好的全套 instrumentation，未提交、推送、正式发布或更改无障碍配置。

### USB 覆盖安装与真机验收

- 获用户明确同意后，同签名覆盖安装 `app/build/outputs/apk/debug/JevAssistant-1.3-unread-feedback.apk`，安装返回成功。新包与手机实际安装包 SHA-256 均为 `B0ED2AC81E8EBC076409F3B5AB2BB506961DE8C3F7BD68522B28A8D862F77B50`；签名证书仍为 `7b02aa0b29ec35f77de52c48bb0d3e75722a8c32bc9dde2a57fbd6666c501a46`。命名候选包已更新为最终构建，不是此前 727 项测试时的中间包。
- 包名仍为 `com.jev.probe`，版本仍为 `1.3` / `versionCode=4`；核对原服务类名与 `isAccessibilityTool=true` 均未改变，没有装入普通服务探针。手机中原服务保持启用，原无障碍服务、`KeepAliveService` 的服务记录与产品进程均存在。
- 安装前后模型配置文件摘要均为 `392705d470ec7e0ef02cdf621c80b4858a093d331733de4d8df6347b5aad0b48`，普通设置摘要均为 `11d3bcfc963b0710232f026292c9bef7051c059dc1828390e2c554556aae6c86`。只读取摘要，没有读取密钥或设置内容。普通设置在本轮安装前已与前一轮探针恢复时不同，未将这次安装前后不变扩大为整个排查期间不变。
- 未卸载、清数据、改系统设置、读取聊天原文或截取受保护窗口。用户在本轮验收中反馈已看到“尚未读取当前聊天文字，请先打开具体聊天，若页面限制读取，当前无法直接分析”的提示，随后明确确认“如果不点关闭，它能一直显示”。因此，缺少有效聊天快照时的解释显示与持续停留通过本轮用户真机验收；没有将此结论扩大为全部面板路径均通过，也没有将提示正常当作微信读取或分析恢复。

## 微信聊天读取诊断与检测版恢复（2026-10-08）

用户报告微信聊天页只有“知识库 0 条、历史 0 条”，没有分析结果，同时系统拒绝截图。经用户同意，先临时安装 Probe D 单组检测并恢复；随后获准按 D → A → C → B 完成四组对照。检测包以同包名、同签名、相同 `versionCode=4` 覆盖安装，仅在用户准备的固定测试聊天与系统无障碍页手动采集。没有读取真实密钥、保存聊天原文、导出节点树或绕过受保护截图。

### 证据与边界

- 设备：OnePlus / PKX110，Android API 36；微信版本 `8.0.74` / `versionCode=3120`（前一轮只读检查）。
- Probe D 使用当前产品的兼容服务类名与 `isAccessibilityTool=true`；最初的 D 组单独检测没有 A/B/C 对照，不能据此选择或更改正式无障碍配置。
- 15:28:13 的首份报告实际取得 `com.android.launcher`，不是微信。其节点 67、文字节点 31、截图成功只能说明该次读取返回桌面窗口；作为微信可读性证据无效。
- 15:31:55 的有效报告取得 `com.tencent.mm`：`rootPresent=true`、`nodeCount=1`、`textNodeCount=0`、固定测试句命中 `0/3`、标题与输入框不可得。截图失败码为 `6`（`ERROR_TAKE_SCREENSHOT_SECURE_WINDOW`），没有执行 OCR。
- 用户批准继续四组对照后，15:45:07 补齐 D 组系统页报告：目标为 `com.android.settings`，`rootPresent=true`、`nodeCount=162`、`textNodeCount=41`、`titleAvailable=true`，截图成功、OCR 耗时 254 ms、没有失败原因。系统页不含固定聊天句，命中 0 不是异常。
- D 组已得到微信与系统无障碍页面两份有效报告：同一配置可读系统页，但本次微信页无文字。
- 用户手动关闭 D 组服务后，已覆盖安装 A 组。15:52:58 的 A 组有效微信报告取得 `com.tencent.mm`：普通服务类名、`isAccessibilityTool=false`，`rootPresent=true`、`nodeCount=1`、`textNodeCount=0`、固定测试句命中 `0/3`，标题与输入框不可得；截图失败码 `6`，未执行 OCR。安装前后模型配置和普通设置文件摘要未变。
- 15:57:46 的 A 组系统页报告取得 `com.android.settings`：`rootPresent=true`、`nodeCount=162`、`textNodeCount=41`、`titleAvailable=true`，截图成功、OCR 耗时 227 ms、没有失败原因。A 组与 D 组均可读系统页，但本次微信页无文字且拒绝截图。
- 16:01:52 的 C 组有效微信报告取得 `com.tencent.mm`：兼容服务类名、`isAccessibilityTool=false`，`rootPresent=true`、`nodeCount=1`、`textNodeCount=0`、固定测试句命中 `0/3`，标题与输入框不可得；截图失败码 `6`，未执行 OCR。
- 16:03:44 的 C 组系统页报告取得 `com.android.settings`：`rootPresent=true`、`nodeCount=162`、`textNodeCount=41`、`titleAvailable=true`，截图成功、OCR 耗时 214 ms、没有失败原因。A/C/D 三组均可读系统页，但本次微信页无文字且拒绝截图。C 组采集后模型配置和普通设置文件摘要仍与检测前一致。
- 16:09:03 的 B 组有效微信报告取得 `com.tencent.mm`：普通服务类名、`isAccessibilityTool=true`，`rootPresent=true`、`nodeCount=1`、`textNodeCount=0`、固定测试句命中 `0/3`，标题与输入框不可得；截图失败码 `6`，未执行 OCR。
- 16:11:12 的 B 组系统页报告取得 `com.android.settings`：`rootPresent=true`、`nodeCount=162`、`textNodeCount=41`、`titleAvailable=true`，截图成功、OCR 耗时 247 ms、没有失败原因。八份有效报告已逐一重读，核对组别、服务类名、tool 标记、目标包名、目标类型、schema 与固定测试句数量，没有将初次桌面报告计入。

### 四组对照汇总与判定

| 组 | 服务类名类型 | `isAccessibilityTool` | 微信文字节点；固定句命中 | 微信截图 | 系统文字节点 / 截图 / OCR 耗时 |
| --- | --- | --- | --- | --- | --- |
| A | 普通 | false | 0；0/3 | 拒绝，失败码 6 | 41 / 成功 / 227 ms |
| B | 普通 | true | 0；0/3 | 拒绝，失败码 6 | 41 / 成功 / 247 ms |
| C | 兼容类名 | false | 0；0/3 | 拒绝，失败码 6 | 41 / 成功 / 214 ms |
| D | 兼容类名 | true | 0；0/3 | 拒绝，失败码 6 | 41 / 成功 / 254 ms |

类名与 flags 定义见 `docs/probe_spec.md`。四组微信均只有一个根节点、标题和输入框不可得；四组系统页均有 162 个节点、标题可得、输入框不可得。全部报告的节点分边命中、OCR 固定句命中与 OCR 分边命中均为 0；系统页没有固定聊天句，微信没有取得文字，不能将这些 0 解释为方向判断正确或 OCR 准确率已通过。

- 本设备与微信版本组合中，更换服务类名及 tool 标记均未改善测试聊天的可读性。系统页成功说明采集服务并非全局失效；当前阻断发生在取得微信文字和截图的环节，尚未进入模型分析。
- 八份报告采集完成不等于微信兼容门禁通过。没有配置成功读取该测试聊天，不自动选择或修改正式服务配置，也不宣称微信聊天分析已经修复。
- 有效报告说明本次聊天读取没有取得消息，同时受保护截图阻断了备用 OCR。它不能单独证明限制由微信还是 ROM 设置造成，也不能证明换用其他无障碍配置一定有效。
- 本地知识库与历史条数不是分析前置条件。现有 `manualAnalyze()` 在没有有效会话或仍在采集时直接返回，没有向用户解释；这是已确认的反馈缺口，本次未修改。

### 初次 D 单组检测的验证与恢复（历史过程）

- 检测版定向单元测试 23 项通过，0 失败/错误/跳过，Probe D 构建成功。检测包 SHA-256：`94D813B1F3E62EEE6B340CBBC3D3650CC366939DBDD6ECBBF67A992057AF4C78`。
- 已覆盖恢复 `JevAssistant-1.3-usb-hotfix.apk`；设备安装包 SHA-256 与下方原包一致，版本恢复为 `1.3` / `versionCode=4`。
- 检测前、检测后及恢复后，模型配置与普通设置文件摘要均未改变。未卸载、清除用户数据或重新填写密钥。
- 恢复后无障碍服务与前台保活服务均已运行；系统窗口列表已重新出现应用悬浮窗。未由此宣称聊天分析已恢复。
- 这次只完成诊断与原版恢复；没有修改生产代码、部署新的功能修复或选择无障碍配置。

### 四组对照的最终恢复与未完成项

- 临时切换全部由用户手动关闭旧服务、开启新服务。用户完成 B 组系统采集并关闭服务后，已覆盖恢复检测前的 `JevAssistant-1.3-usb-hotfix.apk`，未卸载、清除用户数据或重新填写密钥。
- 设备恢复包 SHA-256 为 `8EEA8A007870AAD539B4BFB0220BF264D6A1BE9E11866C7108CD12777F5924AC`，与恢复基线相同；版本为 `1.3` / `versionCode=4`，launcher 为 `com.jev.probe/.MainActivity`，已打开产品首页。
- 四组切换前后及最终恢复后，模型配置与普通设置文件摘要均与检测前一致。只读取文件摘要，没有读取密钥或偏好内容。
- 恢复安装时服务保持用户关闭的状态；之后用户重新开启 Jev 无障碍，确认非隐私应用中显示一只猫。只读检查确认 Jev 位于已启用服务列表，原版无障碍服务与 `KeepAliveService` 的服务记录均存在，产品进程运行。此证据只确认恢复后的服务与宠物显示，不代表微信分析已恢复或多只猫长期复现验收已完成。
- 四组各 23 项定向单元测试检查及 APK 构建在采集前完成；它们是同一套探针用例的四个配置，不代表新增 92 项独立测试。采集期间未修改生产代码，没有运行全套真机测试。正式服务配置未改、未推送或发布。
- 脱敏统计报告保留在应用私有 `files/probe/reports` 供追溯；没有生成聊天原文、节点树或截图文件。微信/ROM 保护原因仍未细分；后续配置决策、读取失败提示修复或新增主动输入入口须另行确定范围与验收方式。

## USB 修复：模型保存失败与面板闪退（2026-10-08）

修复包 `app/build/outputs/apk/debug/JevAssistant-1.3-usb-hotfix.apk` 已经用户同意，通过 USB 覆盖安装至 Android 16 / PKX110。未卸载应用、清除用户数据或读取真实密钥、聊天内容。版本仍为 `1.3` / `versionCode=4`，这是用户验收包，不是正式发布。

### 根因与改动

- 保存：真机隔离测试复现 `InvalidAlgorithmParameterException: Caller-provided IV not permitted`。原实现自己生成 IV，再传给 Android Keystore；默认随机加密策略禁止加密时传入 IV。改为由 `Cipher.init(ENCRYPT_MODE, key)` 生成 IV，再读取 `cipher.iv`。保留安全策略、原 alias、AAD、12 字节 IV、128 位 tag、`v1` 密文格式及解密路径。依据：[Android 官方说明](https://developer.android.com/reference/android/security/keystore/KeyGenParameterSpec.Builder#setRandomizedEncryptionRequired(boolean))。
- 网络测试直接使用设置页草稿，所以“接口连通成功”不能证明密钥已经持久化。
- 面板：同一非聊天页面的重复 `PARK_IDLE`、空提取结果和未确认标题会重复调用 `park()`，后者重置并移除用户刚打开的面板。三处现在仅在上下文变化、悬浮权限不可用或宠物窗口未注册时 park。真正导航切换仍清旧候选、失效旧填入授权；没有延长超时或永久保留旧结果。
- 没有改变 `HIDE_OVERLAY`、手动 OCR 早退、模型请求或模式同步路径，没有新增生产依赖。

### 新证据

| 检查 | 结果 | 范围 |
| --- | --- | --- |
| 面板回归 RED → GREEN | 旧实现 11 项中 3 项失败；修复后 11 项全部通过 | 真实 flow/adapter/panel/host，窗口与网络边界为测试替身 |
| 真机保存 RED → GREEN | 两项新增定向测试旧实现均失败；修复后均通过 | UUID 隔离的文件、偏好及 Keystore alias，不使用真实密钥 |
| 真机安全定向检查 | 7 项通过，0 失败/跳过 | 加密 4 项、首次空配置后保存/重建 1 项、窗口参数 1 项、56 张素材解码 1 项 |
| Debug / Release 单元测试 | 各 720 项通过，0 失败/错误/跳过 | 同一套测试的两个变体 |
| Probe A/B/C/D 单元测试 | 各 743 项通过，0 失败/错误/跳过 | 含探针用例，不是数千项独立新增测试 |
| 构建 / lint / diff | Debug 与测试 APK 构建成功；lint 0 错误、18 个既有警告；diff 检查通过 | 设备测试源码编译成功不等于全套设备测试已运行 |
| 覆盖安装与数据保护 | 安装成功，已安装 APK hash 与本地相同；正式模型配置文件测试前后 hash 不变 | 没有读取配置内容 |
| 独立代码审查 | 无生产改动阻断项 | 仅针对本轮改动，不代表全功能验收 |
| 用户面板验收 | 用户在非聊天应用中点猫，观察约 10 秒后确认“能持续显示” | 系统元数据亦观察到宠物与面板两个已显示窗口；不读取面板内容 |
| 用户模型设置验收 | 用户确认“保存成功，重新进入仍在” | 用户自行填写真实密钥；没有读取密钥或再次重启应用 |

测试结束后系统显示 Jev 无障碍服务仍在启用列表，但已列为异常且未绑定；用户关闭再开启该项服务后，确认其他应用可看到猫，并确认点击后的面板能持续显示。异常产生的具体原因仍未确定。用户已自行填写真实密钥，并确认设置保存成功、重新进入仍在；定向隔离保存测试也已通过。

用户确认桌面不显示、其他应用显示。这与既有策略相符：自己的应用、系统界面及 `launcher` / `com.miui.home` 均走 HIDE。本轮未修改该策略，不能将“桌面必须出现猫”算作已达成验收；桌面是否应保留宠物已单独询问用户。

### 复现与安全边界

本地检查沿用下方工具链环境变量：

```powershell
.\gradlew.bat :app:test :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest --no-daemon
git diff --check
```

真机仅执行已审查的白名单（替换 `<serial>`）：

```powershell
adb -s <serial> shell am instrument -w -r -e class 'com.jev.probe.security.AndroidKeystoreSecretCodecTest,com.jev.probe.security.ModelSettingsRecoveryInstrumentedTest#emptyFirstRunThenNonEmptyModelSaveSurvivesRuntimeRebuild,com.jev.probe.pet.overlay.OverlayWindowParamsTest,com.jev.probe.pet.overlay.PetPackedAssetTest' com.jev.probe.test/androidx.test.runner.AndroidJUnitRunner
```

**不要在有用户数据的设备运行整类 `ModelSettingsRecoveryInstrumentedTest` 或全部设备测试。** 既有 `contextAppSettingsUsesTheProcessModelWipeLock` 会清生产偏好，本轮未运行该方法；它必须先改成隔离 Context fixture，才能纳入用户手机全套测试。其他既有擦除测试也不能未经逐项审查就运行。

既有手动 OCR 的 `manualWindow` 同窗 PARK 早退未改动，仍可能绕过该分支的权限/挂窗重试检查；本轮不把普通重复事件的回归结论扩大到手动 OCR 全流程。此边界需另行补测试与修复。

### 产物与手机验收

- 修复包 38,066,424 字节，SHA-256：`8EEA8A007870AAD539B4BFB0220BF264D6A1BE9E11866C7108CD12777F5924AC`。
- 签名证书与旧包相同：`7b02aa0b29ec35f77de52c48bb0d3e75722a8c32bc9dde2a57fbd6666c501a46`。
- 已完成用户确认：模型设置保存/重进仍在；允许显示悬浮窗的非聊天页面中，点猫后面板保持。尚未完成完整会话切换、多只猫长时间复现及手动 OCR 全流程验收，不能由上述结果推定全功能通过。
- 回退基线仍为下方 `JevAssistant-1.3-overlay-fix.apk`。覆盖安装可保留数据，但会恢复本轮修复的缺陷，不建议常规回退。
- 已移除临时测试组件 `com.jev.probe.test`；正式应用 `com.jev.probe` 保留。未推送、合并或正式发布。

## 上一轮记录（以下是 USB 修复之前的历史证据）

2026-10-08：修复首帧前重复创建宠物悬浮窗，以及窗口清理失败后仍允许重连的问题。

这是本地测试包，尚未在用户手机上验证，不是正式发布。版本仍为 `1.3` / `versionCode=4`，同版本安装提示必须选择“重新安装”，不能选择“直接打开”。不要卸载或清除应用数据。

## 在手机上升级并验收

1. 当前设置页滑到底，点击“保存全部设置”，避免丢失尚未保存的密钥草稿。
2. 将 `app/build/outputs/apk/debug/JevAssistant-1.3-overlay-fix.apk` 传到手机，覆盖安装；出现同版本提示时选“重新安装”。
3. 打开 Jev 助手，在桌面、设置和微信之间来回切换，确认始终只有一只猫；测试拖动后也没有残留猫。
4. 如果仍有旧猫，先确认设置已保存，再进入系统“Jev助手 → 应用信息 → 强行停止”，重新打开应用。如无障碍服务被系统关闭，再手动开启。

判断接口成功不代表回复接口已配置成功；两者应分别测试，测试后保存设置。分享截图时遮住完整密钥。

## 修复范围与根因

- `AndroidPetWindowSurface` / `AndroidContentWindowSurface`：窗口注册成功就持有所有权，不再用“是否完成首次 View 挂载”判断窗口是否存在。重复显示、移动和关闭即使发生在首帧前，也操作同一已注册窗口。
- 窗口更新或移除失败时保留引用并抛出异常，不能丢失仍在系统中的窗口。
- `ChatCaptureComposition`：停止时不再吞掉悬浮窗移除异常。沿用既有 `CaptureRuntimeFence`，旧实例未清理成功就阻止创建替代实例，避免重连时叠猫。
- 包含上一轮设置页修复：空的可选密钥使用带 `SecretId` 的明确空值格式，不调用 Keystore；非空密钥仍走原有 AES/GCM。用户未提供手机日志，因此不能认定此前设置页错误的具体厂商原因。
- 没有增加生产运行时依赖、改变模型配置或读取用户聊天数据。Robolectric 仅用于测试。

## 证据 → 结论 → 调用路径

### E-001：窗口生命周期回归

`app/src/test/java/com/jev/probe/pet/overlay/AndroidOverlayLifecycleTest.kt` 使用 SDK 35 的 Robolectric、暂停的主线程和 `WindowInspector.getGlobalWindowViews()`，在 Android framework 的注册列表上检查窗口数量，而非仅检查自制假窗口。

11 项覆盖重复创建、首帧前更新/移除、气泡切换面板及系统调用失败后的引用保留。用旧实现运行时均断言失败；恢复修复后全部通过。示例：连续三次创建宠物，旧实现实际注册 3 个窗口，修复后为 1 个。

### E-002：清理失败时的重连回归

`app/src/test/java/com/jev/probe/capture/ChatCaptureShutdownTest.kt` 启动真实 `ChatCaptureComposition`，仅注入一次窗口移除失败，然后通过真实 `CaptureRuntimeFence` 尝试重连。旧实现假报停止成功；修复后重连失败且只创建过一个实例、只保留一个系统窗口。

这两项是 Android framework 的 JVM 模拟测试，不能代替厂商手机上的真实系统窗口和服务验收。

### F-001：重复猫的已复现代码缺陷

- 证据：E-001、E-002。
- 原因：`addView` 注册窗口与首次 View 挂载不是同一时刻。旧代码在这段间隙误判窗口不存在，重复创建或遗失窗口引用；停止流程还吞掉了清理失败。
- 影响：仍存活的旧窗口与新窗口同时显示，与用户截图的多只猫现象一致。
- 状态：代码缺陷已复现并通过回归测试；截图中每个残留窗口的具体创建时刻、修复包在用户手机上的效果尚未确认。

### P-001：已验证调用路径

1. 宠物/面板重复显示 → 窗口注册 → 首帧未执行 → 复用现有引用（E-001）。
2. 提前更新/关闭或调用失败 → 正确更新/移除，失败则保留所有权（E-001）。
3. 服务重连 → 等待旧实例停止 → 窗口清理失败向上传递 → 阻止替代实例启动（E-002）。

## 验证与复现命令

在仓库目录使用 PowerShell；需要已配置的 Android SDK 和 JDK 17：

```powershell
$env:JAVA_HOME = 'D:\Codex\android-toolchain\jdk-extracted\jdk-17.0.20.1+1'
$env:GRADLE_USER_HOME = 'D:\Codex\android-toolchain\gradle-home'
$env:JAVA_TOOL_OPTIONS = '-Djdk.net.unixdomain.tmpdir=D:/Codex/android-toolchain/java-sockets'
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:compileDebugAndroidTestKotlin --no-daemon
.\gradlew.bat :app:test --no-daemon
git diff --check
```

| 检查 | 本次结果 | 限制 |
| --- | --- | --- |
| Debug / Release 单元测试 | 各 709 项通过，0 失败/错误/跳过 | 同一套测试在两个构建变体执行 |
| Probe A/B/C/D 单元测试 | 各 732 项通过，0 失败/错误/跳过 | 包含各探针测试，不是新增数千项独立用例 |
| Debug lint | 0 错误，18 个既有警告 | 未把警告宣称为已修复 |
| Debug APK 构建 | 通过 | 本地 debug 签名测试包 |
| 设备测试源码编译 | 通过 | 没有连接设备，未运行设备测试 |
| 新旧 APK 签名 | 验证通过且一致 | 可覆盖安装；系统权限状态仍需手机确认 |

测试集中在 `app/src/test/`，具有长期回归价值，保留在仓库中。既有 V1 验收记录不被改写成本次真机验收结果。

## 构建产物与回退

- 新包：`app/build/outputs/apk/debug/JevAssistant-1.3-overlay-fix.apk`，37,616,032 字节。
- SHA-256：`28BE663CE73D8D2BA9A350C769597E4A5A46B134B67A97B9A036D4EE1E616E62`。
- 新旧签名证书 SHA-256：`7b02aa0b29ec35f77de52c48bb0d3e75722a8c32bc9dde2a57fbd6666c501a46`。
- 保留上一轮 `JevAssistant-1.3-settings-fix.apk` 作为对比/回退基线；SHA-256 为 `ADC3D23393B6E61681C6FB1761AD8E8C0993705BC783877AB8CE9F20E3D7041A`。回退会恢复旧窗口缺陷，只应在新包出现其他回归时使用；仍采用覆盖安装，不清数据。
- 未推送、合并或正式发布；待用户更新手机并提供桌面截图完成真机确认。

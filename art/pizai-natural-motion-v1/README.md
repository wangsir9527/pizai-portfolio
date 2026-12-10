# 皮崽自然动作素材

本目录仅保留实际采用的12张独立资源、原母版、工程归一脚本和可重复预览，不以合集图代替资源。

## 来源与角色锁定

2026-10-09由内置imagegen逐张生成，使用现有`pet_base_front`、`pet_base_left`、`pet_base_right`、`pet_emotion_idle`作为角色参考。保持白色圆滚滚猫、蓝眼睛、粉脸颊、淡蓝围巾和青色爪印徽章。每次只生成一张透明角色图；同方向后续帧参考已接受的首帧。

| 文件名 | 实际绘画内容 |
|---|---|
| walk_left_01 / walk_right_01 | 近侧脚向前落地，远侧脚在后 |
| walk_left_02 / walk_right_02 | 近侧脚抬起向前，远侧脚承重 |
| walk_left_03 / walk_right_03 | 远侧脚向前落地，近侧脚在后，真实换腿 |
| walk_left_04 / walk_right_04 | 远侧脚抬起向前，近侧脚承重 |
| stand_left / stand_right | 对应方向双脚站定，用于转身与起停 |
| idle_closed | 原正面闲置姿态闭眼，用于眨眼 |
| idle_tail | 原正面闲置姿态尾巴弧度改变，用于摆尾 |

第一版左向第三相没有真正换腿，已拒绝，未放入本目录或catalog。每张接受的原始1254px RGBA图保存在`masters/`，不覆盖；512px工程图在`frames/`。

## 工程规范

- 512×512，RGBA8，透明背景，脚底中心锚点`(0.5,0.9375)`，目标baseline480。
- 手工测量耳顶、脚底、鼻尖，统一缩放和平移，不拉伸身体、不重绘脸型、不拼接角色。
- `normalize.cjs`只做注册、画布和低透明噪点整理。低于3.2%不透明度为生成噪点；固定安全包络外若遇到≥12.5%不透明像素立即失败，避免裁掉绘画主体。母版保留，可复核恢复。
- 普通素材安全边距28px，沿用旧固定`SpriteEnvelope(52,8,461,480)`，不逐帧裁剪。脚底非零alpha480±2px，缩至64px后的差异不到0.3px。
- runtime必须复制`frames/`中同名资源，左右步态各4帧，不用方向站姿替代行走。

复现：安装现有开发环境的`sharp`，设置`PIZAI_SHARP_PATH`为该模块路径，然后执行`node normalize.cjs`。`sharp`只在素材工具中使用，不进入Android依赖。

## 审核记录与证据边界

2026-10-09/10主agent逐张查看12张归一PNG：脸、耳朵、围巾、尾巴、方向、透明边界和交换腿均已检查。`preview.html`按实际64px窗口和旧固定矩阵渲染；已在本地浏览器加载12/12，逐相及循环检查，另提供128px腿部放大视图。动画节奏建议150ms/帧；实际catalog与宿主时序由代码测试核验。

浏览器预览不是Android设备验收。真实桌面图标遮挡、OEM悬浮位置、键盘、旋转和30分钟稳定性仍需手机验收。原60张runtime资源不在本轮重绘。

## B5 本地校验（2026-10-10）

`validate.py` 使用本机 Python/Pillow，只读源码、PNG 与两个本地 APK。复现命令在仓库根执行：

```powershell
python art/pizai-natural-motion-v1/validate.py --apk apk/pizai-natural-motion/JevAssistant-1.3-natural-motion.apk --edge apk/pizai-edge-peek/JevAssistant-1.3-edge-peek.apk
```

[validation_report.txt](validation_report.txt) 保存全部 72 张 runtime PNG 的 header/尺寸/alpha/包络、source/runtime/APK bytes hash 与解码 RGBA8 像素 hash，新 12 张另含 master hash/尺寸，旧60与 `e89504c` 及已验 edge APK 对比。5 张旧 bubble 是 512×256；其余 67 张含角色/动作/效果/dock/ambient 是 512×512。dock 使用既有抓边锚点，不套角色脚底包络；旧 jump03 顶部 y8 是既存例外。新帧脚底480±2，本轮 bytes 变化0、像素一致72/72；七种 catalog 帧序、duration 与 loop 均检查通过。

本轮另逐张复看 12/12 归一图，未修改画面。`preview.html` 新增 64px 全部 ambient 姿态选择/逐帧暂停、脚底呼吸与扒边返回工程模拟；finite 动作在预览中重复只为了观察。左右四相与旧固定矩阵保持。本轮 JS syntax exit 0；fresh 浏览器因 IAB 不可用、Chrome 连接失败和 Playwright 审批 never 拒绝未完成，不把扩展页面标为已浏览器验收。先前 controller 的 12/12 加载和 64px 循环记录仅对应原预览，不替代本轮新增控制的浏览器检查。

本轮 fresh `PetAmbientRenderingTest` 10/10 使用 SDK35 NATIVE graphics 核验实际 64px window 的 raster 和故障取消；它是本地 Robolectric 证据，不是手机通过。机器门禁、APK 身份、告警与待设备事项见 [验收文档](../../docs/pizai-natural-motion-acceptance.md)。

Controller补证（2026-10-10约02:05）：使用正常可用Playwright复看新版页面，17/17图加载、七种姿态循环、左右扒边六个时点及转身/闭眼/摆尾逐帧均已查看，64px脚底与透明边界正常。只有favicon.ico 404，没有PNG或脚本异常；浏览器和本任务HTTP服务已关闭。此补证关闭上段新增控制的本地浏览器待验项，手机项目仍待验。三份一次性截图/浏览器记录的删除被安全策略拦截，已记录保留，不绕过策略。

# 皮崽扒边探头素材

状态：2026-10-09 用户已认可左右母版并明确同意程序整理。四张运行资源已规范为 512×512 RGBA，原始 1254×1254 母版保持不变。已逐张复查及检查小尺寸眨眼预览；20:44按用户授权USB覆盖安装并核验包身份和启动。实际视觉仍待手机确认；完整记录见 `docs/pizai-edge-peek-acceptance.md`。

## 文件与来源

- `left_master.png`：左边缘停靠，向右探头；SHA-256 `51F22DFC0F7A889A545431A6AD5E4884E61A7984629C81EA577C4C812CCFBE10`。
- `right_master.png`：右边缘停靠，向左探头；SHA-256 `220189FFAC7CB646754CCA1F3CC401E1DCD3BA0B5BFFF7A5A30810ED73DF811D`。
- `left_closed_master.png`：仅闭眼，左侧；SHA-256 `553D6AFE50DE2A13C1E70A4E1B0005484DCA972AA2BDD5E0454A6AFE3FC8E605`。
- `right_closed_master.png`：仅闭眼，右侧；SHA-256 `8A299D8C988C9C73A2BD20BF0594A9DC55599703B2A4C983BD6173BA5BE9EF74`。
- 生成方式：内置 image_gen 工具；transparent_background=true；每次调用输出一个独立 PNG。
- 身份参考：`app/src/main/res/drawable-nodpi/pet_emotion_idle.png`。右侧生成同时参考左侧母版以减少角色漂移。
- 原始生成文件仍保留在 Codex generated_images 中，没有覆盖现有角色素材。

## 逐张视觉审核

两张均已独立检查：完整双耳和头部，两只前爪沿同一竖边扒住，朝屏幕内侧倾斜；白色毛发、蓝眼睛、粉色耳朵和脸颊、淡蓝围巾与爪形徽章保持原角色特征。没有额外猫、后腿、尾巴、实体墙边、手机边框、文字或合集排版。

四张母版和四张规范化运行资源都已逐张检查。闭眼帧保持头部倾斜、双耳、双爪、围巾徽章和笑容；主要可见包络相对同侧母版仅相差 1–3px，但并非逐像素完全相同。已用运行 PNG 检查 64px 窗口/40px 屏内可见区域及 2 倍放大，浅色/深色底下脸、双耳、双爪可辨，未见明显全身跳动。两侧抓边线使用独立锚点，不能沿用站立素材的脚底锚点。

## 程序化检查

| 文件 | 尺寸 | PNG 色型 / 位深 | 完全透明像素 | 半透明像素 | 完全不透明像素 | 可见范围 alpha>16 |
| --- | --- | --- | ---: | ---: | ---: | --- |
| left_master.png | 1254×1254 | 6 (RGBA) / 8 | 1147512 | 424515 | 489 | x=205..911, y=103..1098 |
| right_master.png | 1254×1254 | 6 (RGBA) / 8 | 1147913 | 424166 | 437 | x=407..1127, y=91..1099 |

- 两张均含真实透明通道；角点 alpha=0。主要脸部、围巾和爪子采样 alpha=252..254，接近不透明，半透明像素统计并不意味着主体为半透明幽灵。
- 四周安全边距（left, top, right, bottom）：左图 (205,103,342,155)，右图 (407,91,126,154)。
- 生成母版原尺寸 1254×1254，不直接用于 Android 绘制；运行资源现在均为 512×512。
- 闭眼 alpha>16 包络：左图 x=204..913,y=101..1101；右图 x=406..1128,y=90..1101。四角均透明。
- 通过：独立 PNG、RGBA、真实透明背景、非零安全边距。
- 母版审美已获用户认可；规范化尺寸、透明画布、抓边锚点及小尺寸预览已完成。OEM 实际屏幕裁切、触摸及长时间行为仍待真机验收。四张运行资源的逐文件检查和 SHA-256 见 `validation_report.txt`。

## 下一阶段边界

用户已经确认母版。复用唯一宠物窗口、现有 240ms 位移和 8 秒缩回，原姿态与扒边姿态同步淡入淡出，不称为生成式逐帧变形。仅 IDLE 使用扒边姿态；分析与交互动作继续按原矩阵/原位置显示，不被闲置姿态吞掉，也不因此自动扩大窗口。没有改聊天分析、模型密钥或无障碍身份。已按后续明确授权覆盖手机安装包，未卸载、未清数据。

运行资源为 `app/src/main/res/drawable-nodpi/pet_dock_{left,right}_{open,closed}.png`。只做等比缩放和透明画布定位，没有重画、阈值抠图或删除像素。`normalize.ps1` 可从保留母版复现这四个文件，先校验母版摘要再输出。

固定比例为 `448/1200`，y 平移为 `32-37*scale`。两侧均采用相同比例；左 x 平移 `192-245*scale`，右 x 平移 `320-1083*scale`。同侧睁闭眼共用同一变换，不逐帧按包络裁切。左/右抓边线 x=192/320 对应 64dp 窗口/40dp 可见宽度下的物理边缘。

初次按 alpha>16 的主体高度 448px 缩放时，母版中透明度极低的散点落到了 y=504..509，`PetDockAssetTest` 安全边距真实失败。因此改用包含这些散点的原图公共 y=37..1236 范围缩放到 y=32..480，未放宽测试。主要角色高度约 372..378px（64dp 窗口中约 47dp），两侧比例和锚点保持一致。

`preview.html` 是可反复使用的素材复查页，不打入 APK。打开本地页可检查睁眼、闭眼、8秒/120ms循环、40px 屏内裁切与深浅底色。浏览器采样的一轮切换为 0ms 睁眼、8013ms 闭眼、8137ms 睁眼；绘制后所有图片均已载入。浏览器调度不是 Android 精确时钟，实际播放器时序由 native 回归测试验证。

## 实际生成提示词

### LEFT

```text
Use case: identity-preserve.
Asset type: ONE independent transparent PNG sprite master for an Android overlay pet, LEFT screen-edge peeking pose.
Input image 1 is the identity/style reference of the existing pet Pizai. Preserve exactly the same fluffy white kitten, rounded face, large cyan-blue eyes, pink inner ears and cheeks, light blue scarf with small turquoise paw badge, fine soft illustrated rendering. Do not redesign the character.
Primary request: Pizai is hiding outside the LEFT edge of the phone screen and cheekily peeking diagonally INTO the screen toward the RIGHT. Show the complete head and ears, a little scarf, and exactly TWO small front paws wrapped around the SAME invisible VERTICAL screen edge, one above the other. Most of the body, all hind legs and the tail are hidden behind that edge and must NOT be drawn. This is a hanging/clinging side peek, NOT a standing or sitting cat cropped in half, and NOT paws resting on a horizontal table.
Composition: square canvas, intended master 512 x 512. The invisible vertical grip line is at approximately x=110 on a 512-wide canvas. Place the two paws along this line, around y=255 and y=380; their softly curled fingers overlap toward screen interior. The complete fluffy head extends from this edge into the right side of the canvas, with all ears safely in frame, around x=150..460. Head gently tilts inward 15 to 20 degrees, as if spying playfully. Small asymmetric knowing smile, slightly half-lidded amused blue eyes looking toward the viewer/interior. Cute, healing, intelligent and a little impish; not sinister or aggressive. Preserve the reference's cheek and eye proportions, scarf shape and badge.
Background: genuine RGBA transparency. The screen edge is only IMPLIED by paw contact and occlusion, never drawn. No wall, bar, door, phone bezel, UI, drop shadow, white/colored rectangle, baked checkerboard, text, watermark, additional cat or sprite sheet. Leave safe transparent padding around all visible ears/paws. Deliver ONLY this one LEFT-edge pose as a standalone transparent image.
```

### LEFT / RIGHT closed eyes

两次分别使用上述对应母版作为唯一 edit target；未使用 CLI/API、未要求 API key。

```text
Use case: precise-object-edit.
Asset type: a single closed-eye blink keyframe for the approved LEFT-edge peeking pet.
Input image 1 is the edit target. Change ONLY the two eyes from open to gently closed for a natural quick blink. Make two soft curved closed eyelids in exactly the original eye locations and angle, preserving its slightly cheeky calm smile. Keep the face silhouette, both ears, paws, scarf and badge, all fur detail, every other pixel placement, canvas size, character scale, padding, grip/occlusion line and transparent alpha identical. No shifting, cropping, zooming, changing pose or expression outside the eyes. Genuine transparent background remains transparent. No edge, UI, text or sheet. Output just ONE independent transparent PNG of the blink frame.
```

```text
Use case: precise-object-edit.
Asset type: one independent closed-eye blink keyframe for the approved RIGHT-edge peeking pet.
Input image 1 is the edit target. Change ONLY both open eyes into gently closed curved eyelids for a quick natural blink, in their exact existing positions and tilt. Retain the cheeky smile. Keep the canvas dimensions, complete silhouette, scale and placement of head/ears/paws, scarf, badge, fur, transparent padding, imaginary vertical right grip line and all pixels outside the eye areas unchanged. No restyling, no pose movement, no new objects, no frame or edge, no text or sheet. Preserve genuine RGBA transparency. Output only this single RIGHT-edge closed-eye frame.
```

### RIGHT

```text
Use case: identity-preserve.
Asset type: ONE independent transparent PNG sprite master for the Android overlay pet Pizai, RIGHT screen-edge peeking pose.
Input image 1 is the LEFT-edge pose just generated: use it as the exact counterpart master, matching its face size, head-to-paw proportions, rendering, expression, tilt strength, visible silhouette height, and transparent padding. Input image 2 is the original identity reference: retain the same existing white kitten, cyan-blue eyes, pink cheeks/inner ears, light-blue scarf and turquoise paw badge.
Primary request: Create the opposite RIGHT-edge clinging/peeking pose, without redesign. The kitten is hidden OUTSIDE THE RIGHT edge and leans diagonally LEFT into the phone screen, looking toward viewer/interior with the same gently cheeky knowing smile and playful slightly half-lidded eyes.
Composition: same square canvas as image 1. Reverse the spatial composition: the invisible VERTICAL grip/occlusion line is approximately 81% of canvas width. Exactly TWO front paws clasp this SAME invisible line, vertically separated like image 1, fingers wrapping toward the screen interior on the LEFT. The complete fluffy head and BOTH ears extend toward the LEFT; head slants inward 15–20 degrees, an opposite lean from image 1. The body remains behind the right edge; only the same small neck/chest patch and scarf as image 1 are visible. No hind legs, standing body or tail. The scarf ends drape naturally toward the interior; its small paw badge retains the same design, not new jewelry.
Background: genuine RGBA transparency, including all padding. The edge is IMPLIED solely by the clinging paws and occlusion, and MUST NOT be drawn. No physical wall, bar, phone bezel, frame, table, door, UI, shadows, text, white rectangle, checkerboard pattern, watermark, second cat, collage or sprite sheet. Keep all visible head/ears/paws safely inside canvas. Deliver only the standalone RIGHT-edge pose.
```

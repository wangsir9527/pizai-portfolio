# 皮崽本地猫叫候选素材

## 授权来源

来源于公开可播放的Freesound HQ预览，不登录、不使用私人API或绕过下载认证。2026-10-10复核两个原始页面均声明CC0，可修改、分发和商用；保留来源方便核验，APK无需联网播放。

| 采用音段 | 作者 / 原始页面 | 公开源文件 | 裁剪位置 |
|---|---|---|---|
| greeting，0.38秒 | [steprock（猫Millie）](https://freesound.org/people/steprock/sounds/845517/) | [845517 HQ](https://cdn.freesound.org/previews/845/845517_789424-hq.mp3) | 0.16–0.54秒的短啾叫 |
| affection，1.01秒 | [skymary](https://freesound.org/people/skymary/sounds/412017/) | [412017 HQ](https://cdn.freesound.org/previews/412/412017_3652520-hq.mp3) | 0.27–1.28秒的独立短喵叫 |
| protest，0.68秒 | [steprock（猫Millie）](https://freesound.org/people/steprock/sounds/845517/) | 同845517 HQ | 1.18–1.86秒的另一独立叫声 |

许可证：[CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/)。不是将同一叫声变速成三份；前后是两次独立发声，加另一来源的一次发声。未采用的测试音源不进入资源目录。

## 工程处理

`sources/`保留两个未改公开源文件。`prepare-audio.ps1`按上述时间裁剪、单声道44.1kHz、增益限制和6/12ms淡入淡出，编码OGG Vorbis；不改变声线、不合成人声。复现：`./prepare-audio.ps1 -Ffmpeg <ffmpeg path>`。FFmpeg仅用于素材制作，不进入App依赖。实际采用的OGG在`clips/`，runtime需与之逐文件hash相同。

机械核验：三段解码成功、时长0.38/1.01/0.68秒、单声道44.1kHz、不同文件hash；峰值和时长需在最终validation_report中复核。

## 明确未通过的验收

当前模型工具不支持音频输入：已尝试传入源文件，工具明确返回`audio content omitted because you do not support audio input`。因此**没有宣称已试听**，不能把“猫叫声音/听感验收”标为完成。名称是待实际试听确认的交互用途，不是对情绪听感的已验证结论。

代码和APK可以继续本地实现与测试，但互动/主动声音默认关闭，不能自动给用户播放或安装。手机到场且用户授权后，应逐条试听；尖锐、截断或不合角色就更换合法源，而不是降低本轮听感要求。静音、振动、勿扰、通话、媒体播放、音量、扬声器/耳机路由都另需真机验收。

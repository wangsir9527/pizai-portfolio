# 应聘材料

这份材料对应 CreativeCoding 众测的四个任务，作品是仓库根目录的「皮崽 Pizai」——一个可构建的 Android 电子宠物应用。

| 任务 | 内容 | 文件 |
|---|---|---|
| 1 | 题目设计与配套素材包 | [01-challenge/](01-challenge/) |
| 2 | 作品评分标准 | [02-rubric/](02-rubric/) |
| 3 | 模型效果评测 | [03-evaluation/](03-evaluation/) |
| 4 | 用户调研与访谈 | [04-interview/](04-interview/) |

附带：

- [FEATURES.md](FEATURES.md)：完整功能地图，每个功能对应的入口文件。
- [evidence/](evidence/)：协作规则、交接文档节选、验证记录、代码边界。
- [index.html](index.html)：一页式概览，浏览器直接打开。

## 作品概况

皮崽是一个 2D 白猫电子宠物，方向属于 Personal APP + 轻游戏互动。

- 小窝三招：摸头、戳肚子、抓包偷鱼，带动作分镜和反转台词
- 帮我回一句：粘贴一句话，生成候选，自己改、自己发
- 陪皮崽睡：三分钟呼吸光圈
- 悬浮聊天辅助：读微信、QQ、飞书、X 的聊天，起草候选，填入输入框，不自动发送

工程规模 369 个 Kotlin 文件、51209 行，其中 161 个是单元测试文件。2026-11-26 的记录：155 个测试类、1151 项测试通过，Lint 0 错误、32 警告，`assembleDebug` 成功。

## 界面截图

真机截图，点缩略图看原图。

| 小窝主页 | 戳肚子反应 | 陪睡呼吸 |
|:---:|:---:|:---:|
| [<img src="screenshots/1_小窝主页.jpg" width="200">](screenshots/1_小窝主页.jpg) | [<img src="screenshots/2_戳肚子反应.jpg" width="200">](screenshots/2_戳肚子反应.jpg) | [<img src="screenshots/3_陪睡呼吸.jpg" width="200">](screenshots/3_陪睡呼吸.jpg) |
| 三个互动入口，下方是「帮我回一句」与「陪皮崽睡」 | 戳肚子后的姿态切换与反应台词 | 三分钟呼吸光圈、吸气呼气提示、微光亮度 |

| 权限与设置就绪 | 桌面悬浮挂件 |
|:---:|:---:|
| [<img src="screenshots/4_权限与设置就绪.jpg" width="200">](screenshots/4_权限与设置就绪.jpg) | [<img src="screenshots/5_桌面悬浮挂件.jpg" width="280">](screenshots/5_桌面悬浮挂件.jpg) |
| 无障碍、悬浮窗、本地数据、密钥四项就绪 | 退出 App 后右侧边缘常驻的白猫挂件，可随时唤回小窝 |

均为真机截图。聊天窗口内的悬浮分析卡片涉及第三方会话，未收录在仓库中。


## 构建

需要 JDK 17、Android SDK Platform 35，然后在仓库根目录执行：

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

离线语音依赖和模型已随源码收录，不需要额外下载。详见[构建说明](../docs/BUILD.md)。

## 关于材料里的过程记录

和 AI 一起开发的对话记录换电脑时没有保留。材料里没有编造聊天截图，改用三样能查证的东西：给 AI 定约束的 [AGENTS.md](../AGENTS.md)、写清"交给另一个 AI 怎么接着干"的 [HANDOFF.md](../HANDOFF.md)、以及带日期的[验证记录](evidence/verification-summary.md)。细节见[证据说明](evidence/README.md)。

# 皮崽私有开发版隐私说明

适用当前 1.4 源码快照。下文描述实际数据路径；上游详细存储与清除说明保留在 [Jev 原说明](docs/upstream/PRIVACY.md)。

## 玩宠物与陪睡

摸头、戳肚子、偷鱼和呼吸灯使用随包图片及本地动画，不需要提交模型请求或打开麦克风。猫叫使用随包音频，受音效设置与系统声音状态控制。陪睡亮度仅作用于当前窗口，离开页面恢复。

## 帮我回一句

用户点生成时，粘贴的文字与生成指令会发给自行配置的回复服务。换一句时还会带上要避开的上一条建议。此页不自动读取微信消息、不自动发送，也不建立单独的模型密钥存储。

## 悬浮、知识库与语音

原有悬浮聊天辅助在用户授权后读取当前可见的聊天信息，并按配置把必要上下文交给选择的模型。存储、历史开关、OCR SDK 说明及清除边界沿用上游详细说明。

前台语音和显式启用的亮屏唤醒在本机识别音频。进入语音页本身不会开始录音；语音聊天时，识别出的文本与该轮会话上下文交给配置的回复模型。系统中文语音用于播报。使用、停止和权限边界见 [语音说明](docs/pizai-voice-chat.md)。

## 仓库边界

本私有快照含代码、公共测试音频、模型、角色与表情素材。设备配置、密钥、签名文件、知识库/聊天数据库、私人录音、设备备份及聊天截图没有收录。艺术家资料含用户选定的生成头像，与 App 运行数据分开保存。

---

## 沿用的存储、模型服务与 SDK 披露

以下保留原 V1 详细说明，当前小窝及语音的数据路径以上方补充为准。历史 APK 和当时的验收状态仅用于回溯，不表示当前已完成所有真机验收。

## 1. 先看结论

- 最近聊天、关系描述、命中的知识、可选历史、回复候选或受限的皮崽场景，会按下文分路发给你在设置页选择的模型服务商。
- 作者不运营模型代理或数据中转服务器，模型请求不经过作者控制的基础设施。
- 截图像素、ML Kit 的 OCR 输入和 OCR 输出不会发给 Google；但是 ML Kit 会通过 HTTPS 向 Google 发送其官方列出的诊断与使用指标。
- API Key 在 Android Keystore 保护下加密；知识库、可选聊天历史和皮崽运行状态存入 App 私有的 Room 数据库。普通设置仍存于 `SharedPreferences`。
- 本项目配置为排除 Android 云备份与设备迁移，但 OEM 真机恢复尚未验证，状态为 `NOT_RUN_DEVICE_REQUIRED`。
- 清除功能承诺逻辑删除与防应用内复活，不承诺 root、文件系统或闪存取证级安全擦除。

## 2. 发给你所选模型服务商的数据

模型地址和模型由你配置。当前源码只把 HTTPS 视为实际可达路径：设置校验仍可能接受 `http://`，但 target SDK 35 的默认网络安全策略会拦截明文流量，因此不能据此声称支持明文 HTTP。

| 路由 | 发送内容 | 触发时机 |
|---|---|---|
| 判断 | 当前窗口最近 10 条消息及方向、关系描述；若命中则带联系人备注/知识笔记；若你开启历史记录则带最近 N 条历史 | 自动或手动分析 |
| 回复 | 最近 10 条消息组成的对话、关系、同一份背景和可选历史、生成提示词 | 判断完成并需要起草 3 条候选时 |
| 候选排序 | 最近消息、同一份背景/可选历史，以及已经生成的 3 条候选文本 | 对候选排序时 |
| 皮崽行为 | 复用回复 endpoint；发送关系阶段、逗趣接受度、情绪、敏感/风险/需回复标记和从判断字段派生的 `scene summary` | 本地隐私门、预算、冷却、用户反馈与健康状态允许时 |

皮崽当前源码没有授权读取长期 memory，因此该数组为空。未来只有在新增明确授权后才可发送最多 5 条、每条受长度限制的结构化 memory summary；这不是当前已启用能力。

API Key 只作为对应 endpoint 的 `Authorization` 认证头发送。生产日志不会记录聊天正文、候选、prompt、Key、endpoint URL 或响应 body。

作者无法替你选择的服务商承诺留存、训练、跨境或删除政策。使用前请阅读对应服务商的隐私政策，例如：

- OpenRouter：https://openrouter.ai/privacy
- DeepSeek：https://www.deepseek.com/privacy-policy
- 阿里云百炼：以阿里云官方隐私政策为准
- TypeSafe：以其官网公示政策为准
- 自定义 HTTPS OpenAI 兼容服务：以该服务的运营者政策为准

## 3. ML Kit 本地 OCR 与 Google 指标

本项目使用 bundled ML Kit 中文文字识别：

- 截图像素、输入图像/文字及识别结果在设备上处理，不会由 ML Kit 发到 Google 服务器；
- ML Kit 可能联系 Google 获取 bug fix、模型或硬件加速兼容信息；
- SDK 会收集诊断与使用数据，包括设备/应用信息、每安装标识符、性能指标、API 配置、输入输出大小、功能版本、事件类型和错误码；
- 这些指标按 Google 的说明通过 HTTPS 传输。它们不等同于聊天正文，但也意味着本应用不能宣称“零遥测”或“没有任何第三方 SDK 数据收集”。

官方依据：

- [ML Kit Terms & Privacy](https://developers.google.com/ml-kit/terms)
- [ML Kit Android data disclosure](https://developers.google.com/ml-kit/android-data-disclosure)

本项目没有接入 Google Analytics、Firebase Analytics、友盟或广告 SDK，也没有广告、Cookie 或广告标识符。该事实不抵消上面 ML Kit 自身的诊断指标披露。

## 4. 本机存储

| 数据 | 位置与保护 | 保留方式 |
|---|---|---|
| judge/reply 及旧版第三路 API Key | 每项经 Android Keystore AES-GCM 加密，密文位于 `no_backup/pet-model-settings-v1` 的 `AtomicFile`；endpoint 与模型名在同一快照中，不作为秘密加密 | 修改、全量清除或卸载前保留 |
| 普通设置 | `SharedPreferences`：关系、白名单、分析/OCR/历史开关、悬浮窗和皮崽显示设置 | 修改、全量清除或卸载前保留 |
| 知识笔记、联系人、可选聊天历史 | `no_backup/pet-database/pizai-v1.db`（Room v1，可能伴随 WAL/SHM） | 逐条删除、两级清除或卸载前保留；历史默认关闭 |
| 皮崽运行状态与安全记录 | 同一 Room 数据库；保存情绪/关系阶段、预算、去重 ID、待确认动作和净化后的事件/回执，不保存聊天正文 | 两级清除或卸载前保留 |
| 旧 JSON | `files/kb/` | 仅用于升级迁移，成功迁移后仍由清除协议管理 |
| 迁移备份 | `no_backup/pet-migration/kb-json-v1/` | 内容寻址、不可变，用于失败恢复；其中可能包含旧知识和聊天原文 |
| 数据库校验临时副本 | `no_backup/pet-database/.pizai-schema-check/` | 启动、正常收尾和两级清除均清理精确 owned root |

`no_backup` 只表示 Android 备份属性，不等同于加密。完整迁移和故障边界见 [docs/pizai-storage-migration.md](docs/pizai-storage-migration.md)。

皮崽 V1 尚未发布；Room v1 schema 保持不变，但本开发分支较早提交生成的内部 runtime snapshot 不承诺向当前源码兼容。正式发布后才冻结对外升级边界。

应用保留 `android:allowBackup="false"`，并为 Android 11- 与 Android 12+ 分别配置 XML，将 cloud backup 和 device transfer 的全部域排除。Android 官方说明部分厂商设备上单独的 `allowBackup=false` 可能不足以禁止 D2D，因此增加了双规则；真实 OEM 恢复仍为 `NOT_RUN_DEVICE_REQUIRED`。参考 [Android Auto Backup](https://developer.android.com/identity/data/autobackup)。

## 5. 两级清除与删除保证

### 清空知识库与历史

清空 Room 中的笔记、联系人、聊天历史、memory fact、皮崽事件/回执和运行时快照，并删除旧 JSON、迁移备份和数据库校验临时 root。模型快照、API Key 和普通设置保留。

### 清空所有本地数据

在完成上述知识层后，继续把模型快照写成精确 `CLEARED` tombstone，清除普通设置和旧明文 key，并删除/验证 Android Keystore 生产 alias。重新配置完成前，模型与相关运行时保持 blocked。

两条路径都会先写持久 pending phase，失败或进程中断后优先恢复清除，不能把半清状态报告成成功，也不能重新导入旧数据。

上述保证是**逻辑删除 + 防业务复活**。SQLite free pages/WAL、文件系统日志、NAND 磨损均衡、root 或系统镜像仍可能留下底层痕迹；当前实现不是取证级安全擦除。

## 6. 权限与用途

| 权限/能力 | 用途 | 边界 |
|---|---|---|
| 无障碍服务 | 读取当前聊天界面；把你选中的候选填入输入框 | 不点发送，不操作转账/红包/收款，不读取聊天 App 数据库 |
| 截屏 | 无障碍树缺少正文时提供本地 OCR 输入 | 像素在内存中处理并释放，不发给 Google 或模型服务商；OCR 输入/输出不发给 Google，但识别出的聊天文字可按第 2 节进入模型分析 |
| 悬浮窗 | 展示皮崽、分析与候选 | 不因此获得其它 App 私有数据库权限 |
| 网络 | 访问你选择的模型服务；ML Kit 发送其官方诊断指标 | 作者没有中转服务器；当前仅 HTTPS 为实际可达路径 |
| 前台服务与通知 | 保守维持无障碍采集进程 | HyperOS/MIUI A/B、Android 14/15 行为仍需真机验证 |

## 7. 你的控制权

- 关闭「记录聊天历史」后不再新增历史；已有记录需执行清除。
- 白名单与手动分析开关可以限制哪些会话进入模型分析，但无障碍服务仍需观察前台界面才能判断当前场景。
- 你可以更换判断/回复 HTTPS endpoint 和模型；第三方如何处理数据由其政策决定。
- 设置页会在清除前展示五类数量与皮崽状态影响；未知数量不会伪装成 0。
- 卸载通常会移除 App 私有数据，但这里仍只承诺应用层删除，不把平台行为表述为取证擦除。

## 8. 儿童、变更与联系

本项目面向成年人，不面向 13 岁以下儿童。如果你或被监护人不适合把聊天上下文发送给第三方模型服务，请不要启用分析。

政策变更会更新本文件与发布说明。联系渠道：

- GitHub Issues：https://github.com/jev-chat/jev-chat-jarvis/issues
- 公众号私信（二维码见 README）

---

## English summary

Jev Chat Assistant reads the chat currently visible on your Android device. Data needed for analysis is sent to the **model endpoint you select**; the author operates no relay or backend server.

- The judge route sends up to 10 recent messages, direction, relationship context, matched knowledge/contact notes, and optional local history. The reply route receives the conversation and the same optional context. Generated candidates are sent back to the judge route for ranking.
- The pet behavior model reuses the reply endpoint and receives only bounded structured fields: relationship stage, teasing acceptance, sentiment, sensitivity, risk, whether a reply is needed, and a derived scene summary. Long-term memory is currently disabled; a future explicit authorization may allow at most five bounded memory summaries.
- API keys are sent only as authentication for the selected endpoint. In local storage, each key is AES-GCM encrypted with an Android Keystore key and stored in an `AtomicFile`; ordinary preferences remain in `SharedPreferences`.
- Knowledge, optional chat history, pet runtime state, and sanitized pet records are stored in a private Room v1 database under `no_backup`. Legacy JSON and a content-addressed migration backup can remain until a successful wipe. `no_backup` is a backup attribute, not encryption.
- Screenshot pixels and ML Kit OCR inputs/outputs stay on-device and are not sent to Google. However, ML Kit sends **diagnostics and usage metrics** to Google over HTTPS, including device/app information, per-install identifiers, performance, API configuration, input/output sizes, event types, and error codes. See the [ML Kit terms](https://developers.google.com/ml-kit/terms) and [Android data disclosure](https://developers.google.com/ml-kit/android-data-disclosure).
- The project includes no Google Analytics, Firebase Analytics, Umeng, advertising SDK, ads, cookies, or advertising identifiers. This does not negate ML Kit's own metrics disclosure above.
- The author does not receive chat content. The model provider you choose and Google ML Kit process different data under their own policies.
- Android cloud backup and device-transfer domains are explicitly excluded, but OEM restore testing remains `NOT_RUN_DEVICE_REQUIRED`.
- “Clear knowledge & history” also resets pet runtime records while preserving model/settings data. “Clear all local data” additionally clears preferences, the encrypted snapshot, and the Keystore alias. These are logical deletion and anti-resurrection guarantees, not forensic erasure.
- Plain HTTP may still pass the current settings validator, but Android target SDK 35 blocks cleartext traffic by default. Only HTTPS is considered an actually reachable path until that product policy is resolved.
- The repository's signed `v1.3` APK is an older release and does not include the unreleased pet/storage changes described above.

Version 1.1, updated 2026-10-07. Android scope only.

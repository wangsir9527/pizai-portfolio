# 项目协作

- 接手开发前先读根目录 `HANDOFF.md`，核对其历史基线与当前真实 Git/代码，再按本轮任务推进。每轮交付同步更新已完成、未完成和验证证据；不要依赖原电脑的聊天或记忆库。
- 使用中文沟通。先核对真实文件、Git 与验证结果，保留用户未提交修改。
- Android：Kotlin + View，JDK 17，minSdk 30，compileSdk/targetSdk 35。构建路径建议使用 ASCII。
- App 玩法代码位于 `app/src/main/java/com/jev/probe/play`。悬浮、语音与模型配置保留原有模块边界。
- 不自动发送聊天，不点击转账、红包、收款界面，不 hook 或读取其他 App 的私有数据库。
- 不把模型密钥、签名私钥、设备数据、聊天截图或备份提交到 Git。
- `art/` 有被单元测试直接使用的源文件；`assets/stickers/` 与 APK runtime 资源分开管理。
- 普通验证：`./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug` 与 `python tools/repo_audit.py`。验证素材图片时加 `--media`。
- 不持久修改 Windows PATH、JAVA_HOME 或系统设置。环境配置只在实际构建进程生效。
- 推送、创建 GitHub 仓库、发布 Release 或变更仓库可见性，需要用户明确授权。当前默认私有。

# 来源与快照范围

## 代码

本项目基于 `https://github.com/jev-chat/jev-chat-jarvis` 二次开发。上游代码的 LICENSE、NOTICE、作者列表保留原文，本整理不代表上游官方背书。

本次取自 `feature/pizai-v1`，基线 HEAD 为 `ec6458bff48335fd05fddb40e65b0b23055c707e`，**包括该工作区尚未提交的语音、唤醒、悬浮和 1.4 小窝修改**。不能只检出此 HEAD 并认为就是当前快照。导入文件的源分组、相对路径、长度与 SHA-256 在 [清单](inventory/imported-files.csv) 中。

这个私有仓库从整理后的源码建立新快照，没有复制原 `.git`、旧 APK 历史、worktree、缓存或设备数据。原代码仓库与所有分支留在原位置。原目录映射放在本地交付文件夹的整理说明中。

## 素材

- APK 原有角色运行资源保留在 `app/src/main/res/`。额外 72 张图片查看副本与 runtime 文件逐一 SHA-256 一致，去重关系见 [duplicate-images.csv](inventory/duplicate-images.csv)。
- 小窝新姿态的生成母图单独放入 `assets/character/`。其实际使用的透明 WebP 是工程运行资源。
- 微信表情、艺术家与角色资料保留成套相对结构。当前、归档和样稿分别管理，没有混入 App 的资源目录。
- 猫叫原音频来源与处理方式见 `art/pizai-meow-v1/README.md`，语音模型与 AAR 见根目录 `THIRD_PARTY_VOICE_NOTICES.md`。本整理保留来源记录，没有重新作授权裁定。

## 不在这次上传范围内

手机应用数据、模型密钥、签名文件、设备 APK 备份、工具链安装目录、临时日志、聊天截图、原 Git 历史，以及上游推广二维码/赞助图和旧官网。当前发行 APK 和微信 ZIP 单独交付。完整排除清单仅在本地外层保存。

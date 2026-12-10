# 构建与资源依赖

如果是换电脑后继续开发，先读根目录 [HANDOFF.md](../HANDOFF.md) 的环境、版本、模型和签名交接说明。本页保留构建操作参考。

## 从干净检出构建

1. 安装 JDK 17 和 Android SDK Platform 35。使用 Android Studio 配置 SDK，会在本机生成 `local.properties`，它不会进入 Git。
2. 在本仓库根目录运行 `gradlew.bat`（Windows）或 `./gradlew`（macOS/Linux）。无需额外安装全局 Gradle。
3. 首次运行需要下载常规 Maven 依赖。已收录的本地 AAR 和语音模型无需另行获取。

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug --no-daemon --console=plain
```

默认 APK 输出为 `app/build/outputs/apk/debug/app-debug.apk`。本机整理时使用了外置临时构建目录，验证结果记录在 `PREPARATION.md`，该临时配置不影响正常构建。

## 必须一起保留的文件

| 文件或目录 | 作用 |
|---|---|
| `gradle/wrapper/` 与根目录 Wrapper | 固定构建入口 |
| `app/libs/sherpa-onnx-1.13.8.aar` | 本地语音 native/Kotlin 依赖 |
| `app/src/main/assets/voice/` | 固定版本的 ASR、KWS 模型、关键词、许可 |
| `app/src/androidTest/assets/voice/` | 上游公开测试音频，不是用户录音 |
| `art/pizai-meow-v1/` | 声音源文件与字节一致性测试 |
| `art/pizai-natural-motion-v1/frames/` | 动作资源一致性测试 |

以上依赖均小于 GitHub 普通 Git 单文件限制，当前无需 Git LFS。不要只复制 `.kt` 文件或把 `art/` 整体删掉。

## 签名与安装

Debug 构建使用构建电脑自己的调试签名。换电脑生成的 Debug APK 可能无法直接覆盖以前的调试包，不要为了安装而先卸载、丢失数据。

Release 签名沿用 `JEV_KEYSTORE_PROPS` 环境变量指定本机 properties 文件，包含 `storeFile`、`storePassword`、`keyAlias`、`keyPassword`。签名文件不在本快照内，未配置签名不能当作已签名发行包。已有构建脚本的旧默认签名路径仅用于兼容；新电脑应显式设置该变量。

## 检查仓库

```powershell
python tools/repo_audit.py
python tools/repo_audit.py --media
```

第二条需要 Pillow。素材制作脚本的本机依赖版本记录在 `tools/requirements-media.txt`。本次整理只修正最新动态脚本的输入目录定位，没有重绘或重新导出表情图片。旧版归档脚本保留历史路径，复刻前需要按其原记录调整。

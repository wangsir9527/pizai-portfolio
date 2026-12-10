# 验收标准（公共尺子）

所有任务按“自动化、真机、发布”三类证据分别判定。构建或测试编译不能冒充设备执行；未获授权的签名、push、发布和商店操作不能冒充已完成。

详细结果见 [`pizai-v1-acceptance.md`](pizai-v1-acceptance.md)。

## 1. Automated Ready

至少执行并保存真实结果：

```powershell
./gradlew.bat :app:test :app:compileDebugAndroidTestKotlin :app:lintDebug :app:assembleDebug --rerun-tasks --no-parallel
./gradlew.bat :app:testProbeAUnitTest :app:testProbeBUnitTest :app:testProbeCUnitTest :app:testProbeDUnitTest :app:assembleProbeA :app:assembleProbeB :app:assembleProbeC :app:assembleProbeD --rerun-tasks --no-parallel
./gradlew.bat :app:assembleDebugAndroidTest :app:assembleRelease --rerun-tasks --no-parallel
git diff --check
```

通过标准：测试 failure/error/skipped 为 0；Lint fatal/error 为 0；debug、unsigned release、AndroidTest、probe A–D APK 均生成；Room schema、56 张素材、备份规则、日志与密钥静态检查无阻断项。unsigned release 只能称“构建候选”，不能称“发布包”。

## 2. Device Ready

只有在受控真机实际执行后才能判 PASS：

- A/B/C/D 无障碍兼容矩阵与脱敏报告；
- HyperOS/MIUI KeepAlive A/B，Android 14/15 FGS；
- OEM 云恢复/D2D 排除；
- Room/legacy 迁移、损坏/未来 schema、Keystore/AtomicFile、wipe kill/restart；
- overlay 触摸、IME、旋转/DPI、动画、截图 lease、未知 App 手动 OCR；
- 真实网络取消、断网、超时、TLS、大响应；
- debug→候选 APK 安装升级。

无设备时统一标记 `NOT_RUN_DEVICE_REQUIRED`。报告只记录设备/ROM/版本、opaque ID、计数、耗时和 PASS/FAIL；不得保存真实聊天正文、候选、截图、API Key、完整 logcat 或节点 dump。

## 3. Release Ready

以下动作必须由项目所有者明确授权并实际完成：版本确认、release 签名、真机安装、push/merge、更新 Release、覆盖旧 APK 与商店 Data safety 填报。未授权时标记 `NOT_AUTHORIZED`；授权但未执行时标记 `NOT_PERFORMED`。

发布结论还要求 Automated Ready 与 Device Ready 都为 YES，并关闭或明确接受所有产品决策。当前重点决策是 HTTPS-only 策略、逻辑删除边界和发布集成范围。

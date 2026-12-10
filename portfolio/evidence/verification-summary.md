# 验证记录摘要

来源：[`docs/inventory/verification.json`](../../docs/inventory/verification.json)，记录日期 2026-11-26。下面只摘字段和结论，完整 JSON 在仓库里可直接打开。这是当时的运行结果，不是本作品集新跑的测试。

## 命令

```
:app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

## 结果

| 项目 | 结果 |
|---|---|
| 构建 | SUCCESS |
| 测试类 | 155 个 |
| 单元测试 | 1151 项 |
| 失败 | 0 |
| 错误 | 0 |
| 跳过 | 0 |
| Lint 错误 | 0 |
| Lint 警告 | 32 |

## 原始字段片段

```json
{
  "date": "2026-11-26",
  "commands": [
    ":app:testDebugUnitTest",
    ":app:lintDebug",
    ":app:assembleDebug"
  ],
  "build": "SUCCESS",
  "tests": {
    "tests": 1151,
    "failures": 0,
    "errors": 0,
    "skipped": 0
  },
  "lint": {
    "errors": 0,
    "warnings": 32
  }
}
```

`verification.json` 里的 `suites` 数组逐个记录了 155 个测试类的名字和各自的测试数、失败数。这里列几个和本作品集直接相关的：

| 测试类 | 测试数 | 失败 |
|---|---|---|
| `com.jev.probe.capture.CaptureEnablementTest` | 18 | 0 |
| `com.jev.probe.capture.CaptureRuntimeFenceTest` | 26 | 0 |
| `com.jev.probe.capture.CaptureStartupOrderTest` | 16 | 0 |
| `com.jev.probe.capture.ChatCaptureAmbientSceneTest` | 5 | 0 |
| `com.jev.probe.capture.ChatCaptureCompositionContractTest` | 2 | 0 |
| `com.jev.probe.capture.ChatCaptureShutdownTest` | 1 | 0 |

## 仓库检查

同一轮执行了 `python tools/repo_audit.py --media`，检查导入文件 hash、64 张当前主图、常见密钥特征、本地配置和 Git 单文件大小，没有发现匹配项。检查器同时用五个正反例自测，包括模拟密钥、大文件和私钥文件名。

这是一次范围明确的特征检查，不代表所有敏感信息都能被自动识别。

## 边界

- 本轮没有连接手机、没有安装 APK、没有调用付费模型。
- 构建出的临时 APK 只用于验证，不覆盖已有发行包。
- 首次检查发现的三项失败属于新文档遗漏来源说明与版本历史，已补回完整说明，没有改测试来凑通过。
- 这些数字不能代替真机交互、语音识别或 OEM 后台行为验收。

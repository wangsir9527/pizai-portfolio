# 皮崽 01：兼容性探针与测试基线 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在不改变正式 `debug`/`release` 包行为的前提下，建立可运行的 JVM/Android 测试基线，并用四个独立 `probe` 变体准确验证“服务类名”与 `isAccessibilityTool` 对微信节点可读性的真实影响。

**Architecture:** 先为现有签名、OCR 分组、上下文请求与候选解析补纯 Kotlin 回归测试；再增加 `probeA`~`probeD` 四个仅用于实验的 build type。四组共用同一个只读 `AccessibilityProbeService`，只有注册类名和 `isAccessibilityTool` 不同；报告只记录设备信息、计数、布尔值、耗时和固定测试句命中率，不落盘节点正文或截图。

**Tech Stack:** Kotlin 1.9.24、Android Gradle Plugin 8.7.3、Gradle 8.9、Java 17、Android SDK 35（minSdk 30）、JUnit 4.13.2、AndroidX Test 1.6.1 / Ext JUnit 1.2.1、ML Kit Chinese OCR 16.0.1。

**Spec:** `docs/superpowers/specs/2026-09-23-pizai-pet-runtime-design.md`

> **执行状态（2026-10-08）：** `[x]` 表示实现和自动门禁已有证据；`[ ]` 保留给 D01 四组真机矩阵或 connected Android 测试。四个 probe 变体已构建并通过静态隔离检查，但没有真机报告。

## Global Constraints

- 实施前必须先通过总计划 Task 0 的 Java 17、Android SDK 35 和基线构建门禁；当前环境未找到 JDK/SDK 时不得声称 Gradle 验证已通过。
- 产品 `debug` 与 `release` 继续只注册当前 `com.google.android.accessibility.selecttospeak.SelectToSpeakService`，四组探针不得混入正式 Manifest 或 APK。
- 四组除服务类全名和 `android:isAccessibilityTool` 外，必须共用同一份 Kotlin 实现、相同 accessibility flags、相同测试页面与固定测试句。
- 探针只读：不调用 `AccessibilityNodeInfo.performAction`，不写入聊天输入框，不点击发送，不进入转账、红包或收款页面。
- 只在专用测试会话使用固定文本 `探针甲一号`、`探针乙二号`、`探针丙三号`；真实聊天正文、contentDescription、截图、API Key 和个人身份信息不写入日志、报告或 Git。
- 探针报告只保存到应用私有 `filesDir/probe/reports/`；需要归档时只提交脱敏汇总，不提交 APK、dump、PNG、logcat 或原始报告。
- 现有回归测试是长期产品资产，保存在 `app/src/test/java/com/jev/probe/pet/`；探针专用测试保存在统一的 `app/src/testProbe/java/com/jev/probe/pet/probe/` 并仅挂到四个 probe 变体。
- 实验完成前保留当前兼容服务；无真机或证据不完整时，不改正式服务配置。
- 每个实施提交使用中文提交说明；不推送远端，不发布 APK。

## Review Focus

- 相同一屏在 A/B/C/D 四组中是否真的只改了类名与 `isAccessibilityTool`；Task 5 的变体合并测试必须比较四份 merged manifest 和 config。
- 根节点为 null、节点树超过 6000 项或包含循环/异常节点时，探针是否有上限并产出结构化失败；Task 6 用 fake tree 覆盖 null 与超上限路径。
- 节点或 OCR 返回真实聊天文本时，报告与日志是否仍无法泄漏原文；Task 6 用敏感哨兵文本序列化后断言零命中。
- 截图失败、OCR 空结果、按钮连续点击或服务重启时，是否每次只生成一份结果且不保存截图；Task 6 覆盖失败、去重和重启。
- 现有聊天签名、OCR 时间行过滤、知识上下文字段省略和候选补齐行为是否被重构改变；Task 2~4 分别锁定当前语义。

---

### Task 1: 建立 JVM 与 Android 测试入口

**Files:**
- Modify: `app/build.gradle.kts`
- Create: `app/src/test/java/com/jev/probe/pet/fixtures/ChatFixtures.kt`
- Create: `app/src/test/java/com/jev/probe/pet/fixtures/TestSmokeTest.kt`
- Create: `app/src/androidTest/java/com/jev/probe/pet/fixtures/AndroidSmokeTest.kt`

**Interfaces:**
- Consumes: 现有 `ChatSnapshot` 与 Android application id `com.jev.probe`。
- Produces: `ChatFixtures.incomingConversation()` 测试工厂，以及可执行的 `testDebugUnitTest` / `connectedDebugAndroidTest` 任务。

- [x] **Step 1: 先写最小 JVM 测试并确认依赖缺失**

```kotlin
package com.jev.probe.pet.fixtures

import org.junit.Assert.assertEquals
import org.junit.Test

class TestSmokeTest {
    @Test fun fixture_has_incoming_tail() {
        assertEquals("other", ChatFixtures.incomingConversation().latestFrom)
    }
}
```

Run: `./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.fixtures.TestSmokeTest"`

Expected: FAIL，错误明确指向 `org.junit` 或 `ChatFixtures` 未定义，而不是 Android SDK/JDK 缺失。

- [x] **Step 2: 加入固定版本的测试依赖与 runner**

```kotlin
android {
    defaultConfig {
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
```

`ChatFixtures.kt` 的首个 fixture 固定为：

```kotlin
object ChatFixtures {
    fun incomingConversation() = ChatSnapshot(
        title = "测试会话",
        messages = listOf(Msg("me", "我晚点到"), Msg("other", "好，记得告诉我"))
    )
}
```

- [x] **Step 3: 写 Android 最小测试**

```kotlin
@RunWith(AndroidJUnit4::class)
class AndroidSmokeTest {
    @Test fun package_name_is_stable() {
        assertEquals("com.jev.probe", ApplicationProvider.getApplicationContext<Context>().packageName)
    }
}
```

- [ ] **Step 4: 运行基线**

  状态：JVM、`assembleDebug`、Lint 与 AndroidTest 编译已通过；`connectedDebugAndroidTest` 为 `NOT_RUN_DEVICE_REQUIRED`，所以混合步骤不勾选。

Run:

```powershell
./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.fixtures.TestSmokeTest"
./gradlew.bat :app:assembleDebug :app:lintDebug
./gradlew.bat :app:connectedDebugAndroidTest
```

Expected: JVM 测试、`assembleDebug` 和 `lintDebug` PASS；有已连接设备时 Android smoke test PASS。无设备时只记录 `connectedDebugAndroidTest` 未执行，不改用静态结论代替。

- [x] **Step 5: 提交测试基线**

```powershell
git add app/build.gradle.kts app/src/test app/src/androidTest
git diff --cached --check
git commit -m "测试: 建立 Android 与 JVM 回归基线"
```

### Task 2: 锁定聊天签名语义

**Files:**
- Create: `app/src/main/java/com/jev/probe/capture/pipeline/ChatSnapshotFingerprint.kt`
- Modify: `app/src/main/java/com/jev/probe/core/ChatModels.kt`
- Create: `app/src/test/java/com/jev/probe/pet/capture/ChatSnapshotFingerprintTest.kt`

**Interfaces:**
- Consumes: `ChatSnapshot.messages: List<Msg>`。
- Produces: `ChatSnapshotFingerprint.of(snapshot: ChatSnapshot): String`；`ChatSnapshot.signature()` 保留公开签名并委托给新实现。

- [x] **Step 1: 写失败测试，锁定“只取最后 6 条且保留方向”**

```kotlin
class ChatSnapshotFingerprintTest {
    @Test fun uses_only_last_six_messages_with_side() {
        val snapshot = ChatSnapshot("A", (0..6).map {
            Msg(if (it % 2 == 0) "me" else "other", "m$it")
        })

        assertEquals(
            "other:m1|me:m2|other:m3|me:m4|other:m5|me:m6",
            ChatSnapshotFingerprint.of(snapshot)
        )
        assertEquals(ChatSnapshotFingerprint.of(snapshot), snapshot.signature())
    }
}
```

Run: `./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.capture.ChatSnapshotFingerprintTest"`

Expected: FAIL with `Unresolved reference: ChatSnapshotFingerprint`.

- [x] **Step 2: 实现单一签名来源**

```kotlin
object ChatSnapshotFingerprint {
    fun of(snapshot: ChatSnapshot): String =
        snapshot.messages.takeLast(6).joinToString("|") { "${it.side}:${it.text}" }
}
```

`ChatSnapshot.signature()` 改为：

```kotlin
fun signature(): String = ChatSnapshotFingerprint.of(this)
```

- [x] **Step 3: 运行定向与基线测试**

Run: `./gradlew.bat :app:testDebugUnitTest`

Expected: PASS；对同一 `ChatSnapshot` 的签名字符串与重构前完全一致。

- [x] **Step 4: 提交**

```powershell
git add app/src/main/java/com/jev/probe/core/ChatModels.kt app/src/main/java/com/jev/probe/capture/pipeline/ChatSnapshotFingerprint.kt app/src/test/java/com/jev/probe/pet/capture/ChatSnapshotFingerprintTest.kt
git commit -m "重构: 锁定聊天快照签名语义"
```

### Task 3: 抽出可测试的 OCR 文本规则

**Files:**
- Create: `app/src/main/java/com/jev/probe/capture/ocr/OcrTextGrouper.kt`
- Modify: `app/src/main/java/com/jev/probe/capture/ChatCaptureService.kt:401-438`
- Create: `app/src/test/java/com/jev/probe/pet/capture/ocr/OcrTextGrouperTest.kt`

**Interfaces:**
- Consumes: `OcrTextLine(text: String, top: Int, bottom: Int)`。
- Produces: `OcrTextGrouper.group(lines: List<OcrTextLine>): List<Msg>` 与 `OcrTextGrouper.cleanBubble(raw: String): String`。

- [x] **Step 1: 写时间行、行间距与飞书尾注失败测试**

```kotlin
class OcrTextGrouperTest {
    @Test fun groups_by_gap_and_drops_pure_time() {
        val lines = listOf(
            OcrTextLine("10:32", 1, 11),
            OcrTextLine("第一行", 20, 30),
            OcrTextLine("继续", 32, 42),
            OcrTextLine("新气泡", 60, 70)
        )
        assertEquals(
            listOf(Msg("other", "第一行 继续"), Msg("other", "新气泡")),
            OcrTextGrouper.group(lines)
        )
    }

    @Test fun removes_read_state_and_tail_time_repeatedly() {
        assertEquals("收到", OcrTextGrouper.cleanBubble("收到 10:32 已读"))
    }
}
```

Run: `./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.capture.ocr.OcrTextGrouperTest"`

Expected: FAIL with unresolved `OcrTextLine` / `OcrTextGrouper`.

- [x] **Step 2: 实现纯 Kotlin 规则并保持阈值 1.2**

```kotlin
data class OcrTextLine(val text: String, val top: Int, val bottom: Int)

object OcrTextGrouper {
    private val pureTime = Regex("""\d{1,2}[:：]\d{2}""")
    private val tailTime = Regex("""\d{1,2}[:：]\d{2}$""")

    fun group(lines: List<OcrTextLine>): List<Msg> {
        val usable = lines.filter { it.text.isNotBlank() && !pureTime.matches(it.text.trim()) }
            .sortedBy { it.top }
        val result = mutableListOf<Msg>()
        val buffer = StringBuilder()
        var previous: OcrTextLine? = null
        usable.forEach { line ->
            previous?.let { prev ->
                val gap = line.top - prev.bottom
                val height = (prev.bottom - prev.top).coerceAtLeast(1)
                if (gap > height * 1.2f && buffer.isNotEmpty()) {
                    result += Msg("other", buffer.toString())
                    buffer.setLength(0)
                }
            }
            if (buffer.isNotEmpty()) buffer.append(' ')
            buffer.append(line.text.trim())
            previous = line
        }
        if (buffer.isNotEmpty()) result += Msg("other", buffer.toString())
        return result
    }

    fun cleanBubble(raw: String): String {
        var value = raw.trim()
        var changed: Boolean
        do {
            changed = false
            listOf("已读", "未读").forEach { tail ->
                if (value.endsWith(tail)) {
                    value = value.removeSuffix(tail).trim()
                    changed = true
                }
            }
            tailTime.find(value)?.let {
                value = value.substring(0, it.range.first).trim()
                changed = true
            }
        } while (changed && value.isNotEmpty())
        return value
    }
}
```

- [x] **Step 3: 让现有服务委托新规则**

`OcrLine` 转换只传 `text/top/bottom`，删除 `ChatCaptureService` 内的 `groupOcrLines`、`cleanBubbleText`、`PURE_TIME` 和 `TAIL_TIME`；调用点改为 `OcrTextGrouper.group(...)` / `cleanBubble(...)`，不改任何用户可见文案。

- [x] **Step 4: 运行回归并提交**

Run: `./gradlew.bat :app:testDebugUnitTest :app:assembleDebug`

Expected: PASS。

```powershell
git add app/src/main/java/com/jev/probe/capture/ocr/OcrTextGrouper.kt app/src/main/java/com/jev/probe/capture/ChatCaptureService.kt app/src/test/java/com/jev/probe/pet/capture/ocr/OcrTextGrouperTest.kt
git commit -m "重构: 抽出 OCR 分组与清理规则"
```

### Task 4: 锁定上下文与候选回复语义

**Files:**
- Create: `app/src/main/java/com/jev/probe/jev/ReplyCandidateParser.kt`
- Modify: `app/src/main/java/com/jev/probe/jev/ReplyClient.kt:82-97`
- Create: `app/src/test/java/com/jev/probe/pet/jev/JevQuestionsStateTest.kt`
- Create: `app/src/test/java/com/jev/probe/pet/jev/ReplyCandidateParserTest.kt`
- Create: `app/src/test/java/com/jev/probe/pet/kb/ChatContextTest.kt`

**Interfaces:**
- Consumes: `JevQuestions.buildState(...)`、`ChatContext.background(...)` 和原 `ReplyClient.parseThree` 语义。
- Produces: `ReplyCandidateParser.parse(content: String): List<String>`，始终返回恰好 3 条。

- [x] **Step 1: 先为新解析器写失败测试**

```kotlin
class ReplyCandidateParserTest {
    @Test fun extracts_json_and_keeps_exactly_three() {
        assertEquals(listOf("甲", "乙", "丙"), ReplyCandidateParser.parse("result:\n[\"甲\",\"乙\",\"丙\",\"丁\"]"))
    }

    @Test fun pads_short_or_invalid_output_with_safe_holding_line() {
        assertEquals(
            listOf("甲", "（稍等，我看下）", "（稍等，我看下）"),
            ReplyCandidateParser.parse("1. 甲")
        )
    }
}
```

Run: `./gradlew.bat :app:testDebugUnitTest --tests "com.jev.probe.pet.jev.ReplyCandidateParserTest"`

Expected: FAIL with unresolved `ReplyCandidateParser`.

- [x] **Step 2: 移动原解析逻辑并保持字节级兜底文案**

```kotlin
object ReplyCandidateParser {
    private const val FALLBACK = "（稍等，我看下）"

    fun parse(content: String): List<String> {
        val parsed = parseJsonArray(content) ?: content.lineSequence()
            .map { it.trim().trimStart('-', '*', '1', '2', '3', '.', ' ', '"') }
            .filter { it.isNotBlank() }
            .take(3)
            .toList()
        return parsed.take(3).toMutableList().apply { while (size < 3) add(FALLBACK) }
    }

    private fun parseJsonArray(content: String): List<String>? {
        val start = content.indexOf('[')
        val end = content.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        return runCatching {
            val array = JSONArray(content.substring(start, end + 1))
            List(array.length()) { array.getString(it).trim() }
        }.getOrNull()
    }
}
```

`ReplyClient.draft()` 改为调用 `ReplyCandidateParser.parse(...)`，删除原私有 `parseThree`。

- [x] **Step 3: 添加现有上下文契约测试**

`ChatContextTest` 必须断言联系人自定义关系、备注、摘要与 note 顺序；`JevQuestionsStateTest` 必须断言：

```kotlin
@Test fun omits_empty_optional_context_and_keeps_last_ten_messages() {
    val snapshot = ChatSnapshot("A", (0..10).map { Msg("other", "m$it") })
    val state = JevQuestions.buildState(snapshot, "friend")
    assertFalse(state.has("background"))
    assertFalse(state.has("history"))
    assertEquals(10, state.getJSONObject("chat").getJSONArray("messages").length())
    assertEquals("m1", state.getJSONObject("chat").getJSONArray("messages").getJSONObject(0).getString("text"))
}
```

这些是对现有公开契约的特征测试，在未改产品实现时应直接 PASS；如失败，先核对基线，不得为过测试擅自改请求语义。

- [x] **Step 4: 运行回归并提交**

Run: `./gradlew.bat :app:testDebugUnitTest`

Expected: PASS，且不发起网络请求。

```powershell
git add app/src/main/java/com/jev/probe/jev/ReplyCandidateParser.kt app/src/main/java/com/jev/probe/jev/ReplyClient.kt app/src/test/java/com/jev/probe/pet/jev app/src/test/java/com/jev/probe/pet/kb
git commit -m "测试: 锁定上下文与候选解析契约"
```

### Task 5: 建立四个隔离的 probe 构建变体

**Files:**
- Modify: `app/build.gradle.kts`
- Modify: `app/src/main/AndroidManifest.xml`
- Move: `app/src/main/java/com/google/android/accessibility/selecttospeak/SelectToSpeakService.kt` → `app/src/productionShell/java/com/google/android/accessibility/selecttospeak/SelectToSpeakService.kt`
- Create: `app/src/probeShared/AndroidManifest.xml`
- Create: `app/src/probeShared/java/com/jev/probe/probe/AccessibilityProbeService.kt`
- Create: `app/src/probeShared/java/com/jev/probe/probe/PlainAccessibilityService.kt`
- Create: `app/src/probeShared/java/com/jev/probe/probe/ProbeActivity.kt`
- Create: `app/src/probeCompat/java/com/google/android/accessibility/selecttospeak/SelectToSpeakService.kt`
- Create: `app/src/probeA/res/xml/accessibility_probe.xml`
- Create: `app/src/probeB/res/xml/accessibility_probe.xml`
- Create: `app/src/probeC/res/xml/accessibility_probe.xml`
- Create: `app/src/probeD/res/xml/accessibility_probe.xml`
- Create: `app/src/testProbe/java/com/jev/probe/pet/probe/ProbeVariantContractTest.kt`

**Interfaces:**
- Consumes: main Manifest 中唯一 accessibility service 声明。
- Produces: `assembleProbeA`、`assembleProbeB`、`assembleProbeC`、`assembleProbeD` 四个互斥 APK，均使用 application id `com.jev.probe`。

- [x] **Step 1: 先写变体契约测试并确认 probe 任务不存在**

`ProbeVariantContractTest` 读取 `R.string.probe_group`、`R.string.probe_service_class`与 `R.bool.probe_is_accessibility_tool`，断言组合只能是 A/plain/false、B/plain/true、C/compat/false、D/compat/true。

Run: `./gradlew.bat :app:testProbeAUnitTest`

Expected: FAIL with `Task 'testProbeAUnitTest' not found`.

- [x] **Step 2: 把现有一行兼容 shell 移到正式 source set**

`productionShell` 中保留与当前完全相同的实现：

```kotlin
package com.google.android.accessibility.selecttospeak

import com.jev.probe.capture.ChatCaptureService

class SelectToSpeakService : ChatCaptureService()
```

`debug` 和 `release` 的 Java source 加入 `src/productionShell/java`；四个 probe build type 不包含该目录。这是文件归属调整，不改正式类全名或父类。

- [x] **Step 3: 定义四个 build type 与 Manifest 占位值**

`defaultConfig` 将现有值作为正式默认：

```kotlin
manifestPlaceholders["accessibilityServiceClass"] =
    "com.google.android.accessibility.selecttospeak.SelectToSpeakService"
manifestPlaceholders["accessibilityServiceConfig"] = "@xml/config_disguised"
```

`probeA`~`probeD` 全部 `initWith(buildTypes.getByName("debug"))`、使用 debug signing、不设 `applicationIdSuffix`，并分别注入：

| build type | `accessibilityServiceClass` | config | group | tool |
|---|---|---|---|---:|
| `probeA` | `com.jev.probe.probe.PlainAccessibilityService` | `@xml/accessibility_probe` | A | false |
| `probeB` | `com.jev.probe.probe.PlainAccessibilityService` | `@xml/accessibility_probe` | B | true |
| `probeC` | `com.google.android.accessibility.selecttospeak.SelectToSpeakService` | `@xml/accessibility_probe` | C | false |
| `probeD` | `com.google.android.accessibility.selecttospeak.SelectToSpeakService` | `@xml/accessibility_probe` | D | true |

每个 build type 必须同时用 `manifestPlaceholders[...]` 写入表中 class/config，并用固定 resource 把实验身份交给运行时与测试；以 A 为例：

```kotlin
create("probeA") {
    initWith(getByName("debug"))
    versionNameSuffix = "-probe-a"
    manifestPlaceholders["accessibilityServiceClass"] =
        "com.jev.probe.probe.PlainAccessibilityService"
    manifestPlaceholders["accessibilityServiceConfig"] = "@xml/accessibility_probe"
    resValue("string", "probe_group", "A")
    resValue("string", "probe_service_class", "com.jev.probe.probe.PlainAccessibilityService")
    resValue("bool", "probe_is_accessibility_tool", "false")
}
```

B/C/D 使用表中对应的 group/class/tool 常量；四组都不设 `applicationIdSuffix`，因为实验要保持与正式包相同的 `com.jev.probe` 组件包名，安装时相互覆盖而不并存。

自定义 source directory 不依赖 AGP 猜测，必须在 `android.sourceSets` 中精确接线：

```kotlin
sourceSets {
    getByName("debug").java.srcDir("src/productionShell/java")
    getByName("release").java.srcDir("src/productionShell/java")

    listOf("probeA", "probeB", "probeC", "probeD").forEach { variant ->
        getByName(variant).apply {
            java.srcDir("src/probeShared/java")
            manifest.srcFile("src/probeShared/AndroidManifest.xml")
        }
    }
    listOf("probeC", "probeD").forEach { variant ->
        getByName(variant).java.srcDir("src/probeCompat/java")
    }
    listOf("testProbeA", "testProbeB", "testProbeC", "testProbeD").forEach { variant ->
        maybeCreate(variant).java.srcDir("src/testProbe/java")
    }
}
```

A/B 只编译 `probeShared` 中的 plain shell，C/D 在相同 shared 实现上额外编译 `probeCompat` 中的系统式 shell；四个 unit-test variant 共用一个 `testProbe` 目录。

main Manifest 只把现有两个常量改为：

```xml
android:name="${accessibilityServiceClass}"
android:resource="${accessibilityServiceConfig}"
```

四份 `accessibility_probe.xml` 除 `android:isAccessibilityTool` 外必须字节一致，flags 固定为 `flagReportViewIds|flagRetrieveInteractiveWindows|flagIncludeNotImportantViews`，`notificationTimeout` 固定 100，不设 `packageNames`。

- [x] **Step 4: 让四组共用同一服务实现**

`PlainAccessibilityService` 和 probe 专用兼容 shell 都只有一行父类声明：

```kotlin
class PlainAccessibilityService : AccessibilityProbeService()
```

```kotlin
class SelectToSpeakService : AccessibilityProbeService()
```

`AccessibilityProbeService` 是唯一实现来源，不调用产品 `ChatCaptureService`。`probeShared/AndroidManifest.xml` 必须用 `tools` 合并指令完整替换主 Manifest 的无障碍 service 节点，移除产品 launcher 与 `KeepAliveService`，并声明唯一 probe launcher：

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:tools="http://schemas.android.com/tools">
    <application>
        <activity android:name=".MainActivity" tools:node="remove" />
        <service android:name=".capture.KeepAliveService" tools:node="remove" />

        <activity
            android:name=".probe.ProbeActivity"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <service
            android:name="${accessibilityServiceClass}"
            android:exported="true"
            android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"
            tools:node="replace">
            <intent-filter>
                <action android:name="android.accessibilityservice.AccessibilityService" />
            </intent-filter>
            <meta-data
                android:name="android.accessibilityservice"
                android:resource="${accessibilityServiceConfig}" />
        </service>
    </application>
</manifest>
```

`tools:node="replace"` 以当前变体解析后的 `${accessibilityServiceClass}` 为组件 key，用 probe service 整节点替换主 Manifest 中的产品 service；merged-manifest 契约测试必须再确认最终 service 数为 1，不依赖对合并顺序的推测。

- [x] **Step 5: 验证 merged manifest 与正式包隔离**

Run:

```powershell
./gradlew.bat :app:processDebugMainManifest :app:processReleaseMainManifest
./gradlew.bat :app:processProbeAMainManifest :app:processProbeBMainManifest :app:processProbeCMainManifest :app:processProbeDMainManifest
./gradlew.bat :app:testProbeAUnitTest :app:testProbeBUnitTest :app:testProbeCUnitTest :app:testProbeDUnitTest
```

Expected: debug/release merged manifest 各只有当前兼容服务；每个 probe merged manifest 各只有一个实验服务，A/B 为 plain 类名，C/D 为完全一致的当前兼容类名。

- [x] **Step 6: 提交变体隔离**

```powershell
git add app/build.gradle.kts app/src/main/AndroidManifest.xml app/src/productionShell app/src/probeShared app/src/probeCompat app/src/probeA app/src/probeB app/src/probeC app/src/probeD app/src/testProbe
git commit -m "实验: 建立四组无障碍兼容探针"
```

### Task 6: 实现只记统计的脱敏报告

**Files:**
- Create: `app/src/probeShared/java/com/jev/probe/probe/ProbeFixture.kt`
- Create: `app/src/probeShared/java/com/jev/probe/probe/ProbeTreeInspector.kt`
- Create: `app/src/probeShared/java/com/jev/probe/probe/ProbeCaptureRunner.kt`
- Create: `app/src/probeShared/java/com/jev/probe/probe/ProbeReport.kt`
- Create: `app/src/probeShared/java/com/jev/probe/probe/ProbeReportJson.kt`
- Create: `app/src/probeShared/java/com/jev/probe/probe/ProbeReportWriter.kt`
- Modify: `app/src/probeShared/java/com/jev/probe/probe/AccessibilityProbeService.kt`
- Modify: `app/src/probeShared/java/com/jev/probe/probe/ProbeActivity.kt`
- Create: `app/src/testProbe/java/com/jev/probe/pet/probe/ProbeTreeInspectorTest.kt`
- Create: `app/src/testProbe/java/com/jev/probe/pet/probe/ProbeReportPrivacyTest.kt`
- Modify: `docs/probe_spec.md`

**Interfaces:**
- Consumes: 固定三句测试文本、`rootInActiveWindow`、`takeScreenshot()` 和现有 `MlKitOcr`。
- Produces: `ProbeActivity` 按钮在同一应用进程调用 `AccessibilityProbeService.requestFromUi(target)`；`ProbeReportWriter.write(report: ProbeReport): File` 输出只含脱敏统计的 JSON。

- [x] **Step 1: 先写隐私失败测试**

```kotlin
@Test fun report_never_serializes_node_or_ocr_text() {
    val secret = "真实姓名-账号-13800000000"
    val metrics = ProbeTreeInspector.inspect(listOf(
        ProbeObservedNode(text = secret, contentDescription = secret, side = null),
        ProbeObservedNode(text = "探针甲一号", contentDescription = null, side = "other")
    ))
    val report = ProbeReportFixtures.from(metrics)
    val json = ProbeReportJson.encode(report)
    assertFalse(json.contains(secret))
    ProbeFixture.expectedMessages.forEach { assertFalse(json.contains(it.text)) }
    assertFalse(json.contains("contentDescription"))
}
```

Run: `./gradlew.bat :app:testProbeAUnitTest --tests "com.jev.probe.pet.probe.ProbeReportPrivacyTest"`

Expected: FAIL with unresolved report types.

- [x] **Step 2: 定义不能承载原文的类型模型**

`ProbeReport` 只包含以下字段：

```kotlin
data class ProbeReport(
    val schemaVersion: Int = 1,
    val group: String,
    val serviceClassName: String,
    val isAccessibilityTool: Boolean,
    val capturedAtEpochMs: Long,
    val deviceManufacturer: String,
    val deviceModel: String,
    val androidApi: Int,
    val targetPackage: String,
    val targetKind: TargetKind,
    val rootPresent: Boolean,
    val nodeCount: Int,
    val textNodeCount: Int,
    val expectedNodeMatches: Int,
    val expectedMessageCount: Int,
    val titleAvailable: Boolean,
    val inputAvailable: Boolean,
    val nodeSideCorrect: Int,
    val screenshotSucceeded: Boolean,
    val screenshotFailureCode: Int?,
    val ocrDurationMs: Long?,
    val expectedOcrMatches: Int,
    val ocrSideCorrect: Int,
    val failureReason: ProbeFailureReason?
)
```

`ProbeFailureReason` 只定义 `NO_ROOT`、`NODE_LIMIT_REACHED`、`SCREENSHOT_FAILED`、`OCR_EMPTY`、`INTERNAL_ERROR`，不接收异常 message。`TargetKind` 只能是 `WECHAT_CHAT` 或 `SYSTEM_SETTINGS`。`ProbeReportJson.encode` 用 `JSONObject` 逐字段写出上述类型，不接收 `Map<String, Any>` 或额外原始字段。

- [x] **Step 3: 实现有上限的内存检查与命中计数**

`ProbeTreeInspector` 最多访问 6000 个节点。Android 遍历层把每个节点投影成仅存于内存的 `ProbeObservedNode(text: String?, contentDescription: String?, side: String?)`；inspector 将其 text/description 与三条 `ProbeFixture.expectedMessages` 做精确比对，返回的 `ProbeTreeMetrics` 只有计数和布尔值，不持有 `ProbeObservedNode` 或 String 集合。测试中的 `ProbeReportFixtures.from(metrics)` 只用固定设备字段组装 report，用完全后不向报告复制观测文本。日志固定为：

```kotlin
Log.i("JEVPROBE", "group=$group target=$targetKind nodes=$nodeCount textNodes=$textNodeCount expected=$expectedNodeMatches screenshot=$screenshotSucceeded ocrMs=$ocrDurationMs")
```

不允许 `take(10)` 样例文本、hash、节点 dump 或截图文件出现在任何输出中。

- [x] **Step 4: 实现一次一报告的触发器**

`ProbeActivity` 提供 `WECHAT_CHAT` 与 `SYSTEM_SETTINGS` 两个采集按钮；点击后直接在同一应用进程调用当前服务的 `requestFromUi(target)`。`ProbeManualCaptureController` 使用 `AtomicBoolean` 拒绝并发第二次采集，并固定延迟 8 秒，让测试者手动切到目标页面；一次按钮点击最多生成一份报告。`AccessibilityProbeService` 不注册外部采集入口。截图只在内存中交给 `MlKitOcr`，成功、失败都 recycle/close，绝不调用 `Bitmap.compress()`。`onAccessibilityEvent()` 只记录 event type 与 package name，不自动采集。

- [x] **Step 5: 更新旧探针文档的隐私边界**

`docs/probe_spec.md` 改为四组矩阵，删除“记录前 10 条文本”、“dump 全节点 JSON”、“保存 PNG”三项旧要求，并写明固定测试句的发送方向：甲由对方发，乙由本机发，丙由对方发。

- [x] **Step 6: 运行隐私与构建回归**

Run:

```powershell
./gradlew.bat :app:testProbeAUnitTest :app:testProbeBUnitTest :app:testProbeCUnitTest :app:testProbeDUnitTest
./gradlew.bat :app:assembleProbeA :app:assembleProbeB :app:assembleProbeC :app:assembleProbeD
./gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
rg -n "dump_|Bitmap\.compress|contentDescription.*Log|\.text.*Log|performAction" app/src/probeShared app/src/probeCompat
```

Expected: 全部 Gradle 任务 PASS；`rg` 没有原文日志、文件 dump、PNG 写入或 `performAction` 命中。

- [x] **Step 7: 提交脱敏采集器**

```powershell
git add app/src/probeShared app/src/testProbe docs/probe_spec.md
git commit -m "实验: 生成无障碍探针脱敏报告"
```

### Task 7: 真机执行四组实验并应用决策矩阵

> 状态：以下 Step 1–6 均依赖 D01 真机矩阵与脱敏报告，当前全部为 `NOT_RUN_DEVICE_REQUIRED`；正式服务仍保留现有兼容配置。

**Files:**
- Create only after evidence exists: `docs/probe-results/2026-09-24-wechat-accessibility.md`
- Modify conditionally after evidence and decision: `app/build.gradle.kts`
- Modify conditionally after evidence and decision: `app/src/main/AndroidManifest.xml`
- Modify conditionally after evidence and decision: `app/src/main/res/xml/config_disguised.xml`
- Modify conditionally after evidence and decision: `app/src/productionShell/java/com/google/android/accessibility/selecttospeak/SelectToSpeakService.kt`
- Create conditionally for standard naming: `app/src/main/java/com/jev/probe/capture/StandardChatAccessibilityService.kt`

**Interfaces:**
- Consumes: 四份 probe APK 和设计文档第 5.3 节决策矩阵。
- Produces: 可审计的脱敏汇总，以及仅在证据充分时生效的正式服务选择。

- [ ] **Step 1: 准备可重复的真机页面**

  状态：D01 `NOT_RUN_DEVICE_REQUIRED`。

记录微信版本、设备型号、ROM 版本和 Android API；专用会话中仅保留三句固定文本。另打开系统设置的同一个二级页面作为 baseline。每组开始前关闭其它三个实验服务，安装新 APK 后重新手动启用当前唯一服务。

- [ ] **Step 2: 按 A→B→C→D 固定顺序采集**

  状态：D01 `NOT_RUN_DEVICE_REQUIRED`。

每个 build type 先安装 APK 并清空本轮标签日志：

```powershell
adb install -r app/build/outputs/apk/probeA/app-probeA.apk
adb logcat -c
```

随后在设备上打开 launcher 中的 `ProbeActivity`，确认当前 probe 无障碍服务已启用，并逐个完成：

1. 点击“采集 WECHAT_CHAT 统计”，在界面提示的 8 秒内手动切到专用微信会话，等待本次采集完成。
2. 回到 `ProbeActivity`，点击“采集 SYSTEM_SETTINGS 统计”，在 8 秒内手动切到预先选定的系统设置二级页面，等待本次采集完成。

两个按钮都通过同进程 `requestFromUi` 启动；一次点击对应一次报告，当前采集完成前不要再次点击。然后读取完成日志和应用私有报告：

```powershell
adb logcat -d -s JEVPROBE
adb shell run-as com.jev.probe ls files/probe/reports
adb exec-out run-as com.jev.probe cat files/probe/reports/<report-file>.json
```

日志应分别出现一次 `capture_complete ... target=WECHAT_CHAT count=1` 与 `capture_complete ... target=SYSTEM_SETTINGS count=1`；`<report-file>` 用上一条 `ls` 的实际文件名逐个替换。对 B/C/D 将 APK 路径中 `probeA` 分别替换为 `probeB`、`probeC`、`probeD`，每组重新按按钮执行，不使用外部触发入口。

- [ ] **Step 3: 审计报告完整性与隐私**

  状态：D01 没有原始真机报告可审计，`NOT_RUN_DEVICE_REQUIRED`。

每组必须同时有 `WECHAT_CHAT` 和 `SYSTEM_SETTINGS` 两份报告；检查 group、service class、tool flag、设备信息、节点计数、固定句命中、截图结果、OCR 耗时/命中和分边正确数均存在。对全部 JSON 搜索真实联系人、手机号与三句固定文本，必须零命中。

- [ ] **Step 4: 写脱敏汇总并按矩阵决策**

  状态：D01 尚无真机数据，不能生成矩阵结论或改正式服务，`NOT_RUN_DEVICE_REQUIRED`。

`docs/probe-results/2026-09-24-wechat-accessibility.md` 只写八个场景的数值、PASS/FAIL、环境版本和一条决策结论：

- A 微信可读：正式服务切换为 `com.jev.probe.capture.StandardChatAccessibilityService` 且 `isAccessibilityTool=false`。
- A 不可读、C 可读：保留当前兼容类名，把正式 config 设为 `isAccessibilityTool=false`。
- 只有 B 或 D 可读：不改正式配置，把发布、隐私与兼容性风险提交用户复审。
- plain 只能 OCR：不自动切换，把 OCR 准确率、P50/P95 耗时、分边正确率与发布目标提交用户复审。

- [ ] **Step 5: 仅在矩阵允许时修改正式配置并回归**

  状态：D01 尚未给出允许切换的矩阵结论，正式配置保持不变。

若结论允许自动切换，先写 merged-manifest 契约测试，确认 debug/release 各只有一个目标服务，再改默认 placeholder/config。若结论要求用户复审或当前无真机，跳过正式文件修改，明确标记“兼容门禁未完成”。

Run:

```powershell
./gradlew.bat :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
./gradlew.bat :app:assembleRelease
git diff --check
```

Expected: PASS；debug/release 各只声明一个服务。

- [ ] **Step 6: 提交证据与已允许的决策**

  状态：无可提交的 D01 真机证据；未创建空报告或伪造决策提交。

```powershell
git add docs/probe-results/2026-09-24-wechat-accessibility.md app/build.gradle.kts app/src/main/AndroidManifest.xml app/src/main/res/xml app/src/main/java/com/jev/probe/capture app/src/productionShell
git diff --cached --check
git commit -m "实验: 记录微信无障碍四组结论"
```

Expected: 只暂存脱敏汇总和决策允许的正式变更；没有原始报告、日志、截图、APK 或真实文本。

## Final Verification

- [x] 运行 `./gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`。
- [x] 运行 `./gradlew.bat :app:testProbeAUnitTest :app:testProbeBUnitTest :app:testProbeCUnitTest :app:testProbeDUnitTest`。
- [x] 运行 `./gradlew.bat :app:assembleProbeA :app:assembleProbeB :app:assembleProbeC :app:assembleProbeD`。
- [x] 对四个 APK 分别运行 `apkanalyzer manifest print app/build/outputs/apk/probeA/app-probeA.apk`（B/C/D 替换路径），确认只有 `ProbeActivity` 持有 MAIN/LAUNCHER，不包含 `.MainActivity` launcher 或 `.capture.KeepAliveService`，且恰好一个 accessibility service。
- [ ] 有设备时运行 `./gradlew.bat :app:connectedDebugAndroidTest`；无设备时在交付记录中标明未验证。
  - 状态：`NOT_RUN_DEVICE_REQUIRED`；其余 Final Verification 自动项已完成。
- [x] 运行 `git diff --check` 与 `git status --short`，确认无 APK、`build/`、原始 report、dump、PNG 或 logcat 进入工作树。
- [x] 运行 `rg -n "TODO|TBD|NotImplementedError|performAction|Bitmap\\.compress" app/src/probeShared app/src/probeCompat docs/probe_spec.md`，除说明红线的文档文本外无产品命中。
- [x] 主 Agent 逐份查看四个 merged manifest 与四份 accessibility config，确认变量控制正确。

package com.jev.probe.security

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentationPrivacyContractTest {
    private val repository = File("..").canonicalFile

    @Test
    fun privacy_policy_separates_local_ocr_model_provider_and_ml_kit_metrics() {
        val privacy = read("PRIVACY.md")

        assertContainsAll(
            privacy,
            "https://developers.google.com/ml-kit/terms",
            "https://developers.google.com/ml-kit/android-data-disclosure",
            "ML Kit",
            "HTTPS",
            "作者不运营",
            "model endpoint",
            "diagnostics and usage metrics",
        )
        assertOmitsAll(
            privacy,
            "无第三方统计 SDK",
            "无遥测",
            "一键清空都能删干净",
            "No ads, no third-party analytics SDKs",
        )
    }

    @Test
    fun public_docs_do_not_describe_the_removed_vision_ui_or_legacy_only_storage() {
        val readme = read("README.md")

        assertContainsAll(
            readme,
            "docs/pizai-storage-migration.md",
            "NOT_RUN_DEVICE_REQUIRED",
            "56",
            "11",
            "不含本分支尚未发布的皮崽",
            "旧 v1.3 APK 只提供旧界面",
            "从当前源码构建未发布候选",
        )
        assertOmitsAll(
            readme,
            "判断 / 回复 / 视觉三路分别可配",
            "V1 的宠物状态只在本次服务会话中保存",
            "测试视觉",
        )
    }

    @Test
    fun source_comments_do_not_claim_legacy_only_storage_or_no_model_boundary() {
        val models = read("app/src/main/java/com/jev/probe/core/kb/KbModels.kt")
        val activity = read("app/src/main/java/com/jev/probe/KnowledgeActivity.kt")
        val combined = "$models\n$activity"

        assertContainsAll(models, "Room v1", "user-selected model provider")
        assertContainsAll(activity, "KnowledgeServices.router", "configured model provider")
        assertOmitsAll(
            combined,
            "Everything here lives only in the app-private `filesDir/kb` directory",
            "JSON — no database, no network, no export.",
            "Everything shown here lives in the app-private `filesDir/kb` directory",
            "只存在本机，不上传。",
            "deletes that directory and nothing else",
        )
    }

    @Test
    fun current_docs_use_the_exact_full_local_wipe_label() {
        val currentDocsAndUi = listOf(
            "README.md",
            "PRIVACY.md",
            "CHANGELOG.md",
            "docs/pizai-storage-migration.md",
            "app/src/main/java/com/jev/probe/settings/SettingsLocalDataPresentation.kt",
        ).joinToString("\n") { read(it) }

        assertContainsAll(currentDocsAndUi, "清空所有本地数据")
        assertOmitsAll(currentDocsAndUi, "清空所有本机数据")
    }

    @Test
    fun storage_and_keepalive_docs_record_recovery_and_unrun_device_boundaries() {
        val storage = read("docs/pizai-storage-migration.md")
        val keepAlive = read("docs/compatibility/pet-keepalive-ab-report.md")
        val acceptance = read("docs/pizai-v1-acceptance.md")
        val masterPlan = read(
            "docs/superpowers/plans/2026-09-24-pizai-pet-runtime-master.md",
        )
        val plan01 = read(
            "docs/superpowers/plans/2026-09-24-pizai-01-compatibility-baseline.md",
        )
        val plan03 = read(
            "docs/superpowers/plans/2026-09-24-pizai-03-pet-core.md",
        )
        val remainingPlans = listOf(
            "docs/superpowers/plans/2026-09-24-pizai-02-chat-pipeline.md",
            "docs/superpowers/plans/2026-09-24-pizai-04-pet-overlay-assets.md",
            "docs/superpowers/plans/2026-09-24-pizai-05-pet-chat-integration.md",
            "docs/superpowers/plans/2026-09-24-pizai-06-persistence-security-cleanup.md",
        ).map(::read)
        val implementationPlans = listOf(masterPlan, plan01, plan03) + remainingPlans

        assertContainsAll(
            storage,
            "KNOWLEDGE_PENDING",
            "ALL_KNOWLEDGE_PENDING",
            "SECRET_PENDING",
            "CLEARED",
            "逻辑删除",
            "取证",
            "fail closed",
        )
        assertContainsAll(
            keepAlive,
            "NOT_RUN_DEVICE_REQUIRED",
            "NOT_AUTHORIZED",
            "NOT_PERFORMED",
            "KeepAliveService",
            "HyperOS",
            "Android 14",
            "Android 15",
            "云备份",
            "设备迁移",
        )
        assertOmitsAll(
            keepAlive,
            "debug→候选 APK 安装升级、release 签名、推送与商店 Data safety 表单",
        )
        assertContainsAll(
            acceptance,
            "Automated Ready",
            "Device Ready",
            "Release Ready",
            "b1663f4",
            "634 XML suites",
            "4268 tests",
            "307 tasks",
            "18 issues / 0 errors",
            "7 个 APK",
            "startup retry 保持同一 ticket",
            "取消后回收迟到会话",
            "悬浮权限撤销后封锁联网行为",
            "真实出站硬上限",
            "Unicode code point 边界",
            "节点异常枚举时回收已取得节点",
            "D01",
            "D12",
            "D13",
            "D15",
            "NOT_RUN_DEVICE_REQUIRED",
            "NOT_AUTHORIZED",
            "NOT_PERFORMED",
            "memory_fact",
            "mayUseMemory=false",
            "没有 production writer",
            "除清除流程的计数/删除外",
            "不会读取 `memory_fact` 事实内容",
            "不会向 provider 发送",
            "来源白名单",
            "保留期限",
            "清除/导出",
            "provider 披露",
        )
        assertOmitsAll(
            acceptance,
            "cfa2b62",
            "3373087",
            "616 suites",
            "3980 tests",
            "（Plan 02）",
            "69 个 JVM",
            "各 92 个 JVM",
        )
        assertContainsAll(
            plan01,
            "ProbeActivity",
            "requestFromUi",
            "8 秒",
            "run-as",
            "logcat",
            "- [ ] **Step 2: 按 A→B→C→D 固定顺序采集**",
            "状态：D01 `NOT_RUN_DEVICE_REQUIRED`。",
        )
        assertOmitsAll(
            plan01,
            "PROBE_CAPTURE",
            "am broadcast",
            "exported dynamic receiver",
        )
        assertContainsAll(
            masterPlan,
            "- [ ] **D1：确定自定义模型端点的 HTTPS 策略。**",
            "- [ ] **D2：确认 V1 的删除承诺保持“逻辑删除 + 防业务复活”。**",
            "- [ ] **D3：授权并确定版本、签名、真机安装、push/merge、Release 与商店填报范围。**",
            "WAITING_USER_DECISION",
            "NOT_AUTHORIZED",
            "NOT_PERFORMED",
        )
        assertContainsAll(masterPlan, "b1663f4", "634 suites / 4268 tests", "307 tasks")
        assertOmitsAll(masterPlan, "3373087", "616 suites", "3980 tests")
        assertContainsAll(plan03, "634 suites / 4268 tests")
        assertOmitsAll(plan03, "616 suites", "3980 tests")
        assertTrue(
            "Each implementation plan must record completed automated work",
            implementationPlans.all { it.contains("- [x]") },
        )
        assertTrue(
            "Device, product-decision, and release work must remain visibly open",
            implementationPlans.any { it.contains("- [ ]") },
        )
    }

    @Test
    fun unverified_keepalive_claim_and_release_debug_counter_are_absent() {
        val keepAliveSource = read(
            "app/src/main/java/com/jev/probe/capture/KeepAliveService.kt",
        )
        val legacyStore = read("app/src/main/java/com/jev/probe/core/kb/KbStore.kt")

        assertOmitsAll(keepAliveSource, "dies within seconds", "see P1 report")
        assertOmitsAll(legacyStore, "Log.d(", "safeDebug(")
    }

    @Test
    fun changelog_adds_unreleased_without_replacing_v13_history() {
        val changelog = read("CHANGELOG.md")
        val unreleased = changelog.indexOf("## 未发布")
        val v13 = changelog.indexOf("## v1.3 — 2026-09-22")

        assertTrue("Missing Unreleased section", unreleased >= 0)
        assertTrue("Unreleased must precede v1.3 history", unreleased < v13)
        assertTrue(changelog.contains("## v1.2 — 2026-09-21"))
        assertTrue(changelog.contains("## v1.1 — 2026-09-21"))
        assertTrue(changelog.contains("## v1.0 — 2026-09-21"))
    }

    private fun read(relativePath: String): String {
        val file = File(repository, relativePath)
        assertTrue("Missing ${file.path}", file.isFile)
        return file.readText()
    }

    private fun assertContainsAll(text: String, vararg required: String) {
        required.forEach { token ->
            assertTrue("Missing required disclosure: $token", text.contains(token))
        }
    }

    private fun assertOmitsAll(text: String, vararg forbidden: String) {
        forbidden.forEach { token ->
            assertFalse("Forbidden stale claim remains: $token", text.contains(token))
        }
    }
}

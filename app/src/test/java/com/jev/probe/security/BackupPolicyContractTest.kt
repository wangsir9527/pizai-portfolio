package com.jev.probe.security

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class BackupPolicyContractTest {
    private val androidNamespace = "http://schemas.android.com/apk/res/android"
    private val resourceRoot = File("src/main")
    private val migratableDomains = setOf(
        "root",
        "file",
        "database",
        "sharedpref",
        "external",
        "device_root",
        "device_file",
        "device_database",
        "device_sharedpref",
    )

    @Test
    fun manifest_disables_backup_and_points_both_platform_generations_to_rules() {
        val application = parse(File(resourceRoot, "AndroidManifest.xml"))
            .documentElement
            .childElements("application")
            .single()

        assertEquals("false", application.getAttributeNS(androidNamespace, "allowBackup"))
        assertEquals(
            "@xml/backup_rules",
            application.getAttributeNS(androidNamespace, "fullBackupContent"),
        )
        assertEquals(
            "@xml/data_extraction_rules",
            application.getAttributeNS(androidNamespace, "dataExtractionRules"),
        )
    }

    @Test
    fun android_11_rules_exclude_every_migratable_domain_without_includes() {
        val rulesFile = File(resourceRoot, "res/xml/backup_rules.xml")
        assertTrue("Missing ${rulesFile.path}", rulesFile.isFile)
        val root = parse(rulesFile).documentElement

        assertEquals("full-backup-content", root.tagName)
        assertFalse(root.getElementsByTagName("include").let { it.length > 0 })
        assertExactWholeDomainExclusions(root)
    }

    @Test
    fun android_12_rules_exclude_every_domain_from_cloud_and_device_transfer() {
        val rulesFile = File(resourceRoot, "res/xml/data_extraction_rules.xml")
        assertTrue("Missing ${rulesFile.path}", rulesFile.isFile)
        val root = parse(rulesFile).documentElement

        assertEquals("data-extraction-rules", root.tagName)
        assertFalse(root.getElementsByTagName("include").let { it.length > 0 })
        assertEquals(
            setOf("cloud-backup", "device-transfer"),
            root.childElements().map { it.tagName }.toSet(),
        )
        assertExactWholeDomainExclusions(root.childElements("cloud-backup").single())
        assertExactWholeDomainExclusions(root.childElements("device-transfer").single())
    }

    private fun assertExactWholeDomainExclusions(parent: Element) {
        val exclusions = parent.childElements("exclude")
        assertEquals(migratableDomains.size, exclusions.size)
        assertEquals(migratableDomains, exclusions.map { it.getAttribute("domain") }.toSet())
        assertTrue(exclusions.all { it.getAttribute("path") == "." })
    }

    private fun parse(file: File) = DocumentBuilderFactory.newInstance().apply {
        isNamespaceAware = true
    }.newDocumentBuilder().parse(file)

    private fun Element.childElements(tagName: String? = null): List<Element> =
        (0 until childNodes.length)
            .map { childNodes.item(it) }
            .filterIsInstance<Element>()
            .filter { tagName == null || it.tagName == tagName }
}

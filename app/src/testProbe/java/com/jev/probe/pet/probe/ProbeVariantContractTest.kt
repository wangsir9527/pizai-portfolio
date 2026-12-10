package com.jev.probe.pet.probe

import com.jev.probe.R
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeVariantContractTest {
    @Test fun variant_has_one_probe_service_and_one_probe_launcher() {
        // These references also require every probe build to generate its identity resources.
        assertTrue(R.string.probe_group != 0)
        assertTrue(R.string.probe_service_class != 0)
        assertTrue(R.bool.probe_is_accessibility_tool != 0)

        val variant = System.getProperty("probeVariant") ?: error("probeVariant missing")
        val group = variant.removePrefix("probe")
        val compat = group == "C" || group == "D"
        val service = if (compat) "com.google.android.accessibility.selecttospeak.SelectToSpeakService"
            else "com.jev.probe.probe.PlainAccessibilityService"
        val expectedTool = group == "B" || group == "D"
        val generated = File("build/generated/res/resValues/$variant/values/gradleResValues.xml")
        val values = generated.readText()
        assertTrue(values.contains(">" + group + "</string>"))
        assertTrue(values.contains(">" + service + "</string>"))
        assertTrue(values.contains(">" + expectedTool + "</bool>"))

        val manifest = File("build/intermediates/merged_manifest/$variant/process${variant.replaceFirstChar { it.uppercase() }}MainManifest/AndroidManifest.xml")
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest)
        assertEquals("com.jev.probe", doc.documentElement.getAttribute("package"))
        val services = doc.getElementsByTagName("service")
        val accessibilityServices = (0 until services.length).map { services.item(it) }
            .filter { it.attributes.getNamedItem("android:permission")?.nodeValue == "android.permission.BIND_ACCESSIBILITY_SERVICE" }
        assertEquals(1, accessibilityServices.size)
        assertEquals(service, accessibilityServices.single().attributes.getNamedItem("android:name").nodeValue)
        assertFalse(manifest.readText().contains("KeepAliveService"))
        val activities = doc.getElementsByTagName("activity")
        val launchers = (0 until activities.length).map { activities.item(it) }.filter { activity ->
            val children = activity.childNodes
            (0 until children.length).any { child ->
                val filter = children.item(child)
                filter.nodeName == "intent-filter" &&
                    (0 until filter.childNodes.length).map { filter.childNodes.item(it) }
                        .any { it.nodeName == "category" && it.attributes?.getNamedItem("android:name")?.nodeValue == "android.intent.category.LAUNCHER" }
            }
        }
        assertEquals(1, launchers.size)
        assertEquals("com.jev.probe.probe.ProbeActivity", launchers.single().attributes.getNamedItem("android:name").nodeValue)
        assertFalse(manifest.readText().contains("MainActivity"))

        val config = File("src/$variant/res/xml/accessibility_probe.xml").readText()
        assertTrue(config.contains("android:isAccessibilityTool=\"$expectedTool\""))
        assertTrue(config.contains("flagReportViewIds|flagRetrieveInteractiveWindows|flagIncludeNotImportantViews"))
        assertTrue(config.contains("android:notificationTimeout=\"100\""))
        assertFalse(config.contains("android:packageNames"))
        val canonicalConfig = config.replace(Regex("android:isAccessibilityTool=\"(true|false)\""), "android:isAccessibilityTool=\"VARIABLE\"")
        listOf("A", "B", "C", "D").forEach { other ->
            assertEquals(canonicalConfig, File("src/probe$other/res/xml/accessibility_probe.xml").readText()
                .replace(Regex("android:isAccessibilityTool=\"(true|false)\""), "android:isAccessibilityTool=\"VARIABLE\""))
        }
    }
}

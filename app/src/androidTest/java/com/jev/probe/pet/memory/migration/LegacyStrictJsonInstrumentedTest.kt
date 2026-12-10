package com.jev.probe.pet.memory.migration

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.charset.StandardCharsets
import java.nio.file.Files

@RunWith(AndroidJUnit4::class)
class LegacyStrictJsonInstrumentedTest {

    @Test
    fun android_runtime_rejects_duplicate_keys_trailing_tokens_and_permissive_syntax() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val parent = context.cacheDir.toPath().resolve("legacy-strict-json-test")
        parent.toFile().deleteRecursively()
        Files.createDirectories(parent)
        try {
            listOf(
                "[{\"id\":\"n\",\"content\":\"first\",\"content\":\"second\"}]",
                "[] trailing",
                "[{'id':'n'}]",
                "[/*comment*/{\"id\":\"n\"}]"
            ).forEachIndexed { index, json ->
                val root = Files.createDirectory(parent.resolve("case-$index"))
                Files.write(root.resolve("notes.json"), json.toByteArray(StandardCharsets.UTF_8))
                assertTrue(LegacyKbReader().read(root) is LegacyKbReadResult.Rejected)
            }
        } finally {
            parent.toFile().deleteRecursively()
        }
    }
}

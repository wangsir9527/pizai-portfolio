package com.jev.probe.pet.memory.migration

import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest

class LegacyKbReaderTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val reader = LegacyKbReader()

    @Test
    fun valid_snapshot_preserves_every_field_and_array_order() {
        val root = newRoot("valid")
        write(root, "notes.json", """
            [
              {"id":"n-1","title":"T1","content":"C1","tags":[" first ","second","first"],"alwaysOn":true,"enabled":false,"updatedAt":12},
              {"id":"n-2"}
            ]
        """.trimIndent())
        write(root, "contacts.json", """
            [
              {"id":"c-1","name":"Ada","aliases":[" A ","阿达","A"],"apps":["pkg.z","pkg.a"],"relationship":"friend","notes":"memo","autoSummary":"sum","updatedAt":99},
              {"id":"联系人","name":"小王"}
            ]
        """.trimIndent())
        write(root, "logs/c-1.json", """
            [
              {"side":"other","text":"one","ts":5,"app":"pkg.z"},
              {"side":"me","text":"two","ts":6,"app":"pkg.z"}
            ]
        """.trimIndent())
        write(root, "logs/c-1.screen.json", "[\"other\\u0000one\",\"me\\u0000two\",\"me\\u0000two\"]")
        write(root, "logs/联系人.json", "[{\"text\":\"hi\"}]")

        val snapshot = reader.read(root).success()

        assertEquals(
            listOf(
                Note("n-1", "T1", "C1", listOf("first", "second", "first"), true, false, 12),
                Note("n-2", "", "", emptyList(), false, true, 0)
            ),
            snapshot.notes
        )
        assertEquals(
            listOf(
                Contact("c-1", "Ada", listOf("A", "阿达", "A"), listOf("pkg.z", "pkg.a"), "friend", "memo", "sum", 99),
                Contact("联系人", "小王", emptyList(), emptyList(), "", "", "", 0)
            ),
            snapshot.contacts
        )
        assertEquals(listOf("c-1", "联系人"), snapshot.histories.map { it.contactId })
        assertEquals(
            listOf(
                LegacyLogRecord("legacy:Yy0x:0", "c-1", 0, LogEntry("other", "one", 5, "pkg.z")),
                LegacyLogRecord("legacy:Yy0x:1", "c-1", 1, LogEntry("me", "two", 6, "pkg.z"))
            ),
            snapshot.histories[0].records
        )
        assertEquals(listOf("other\u0000one", "me\u0000two", "me\u0000two"), snapshot.histories[0].lastScreenKeys)
        assertEquals(
            listOf(LegacyLogRecord("legacy:6IGU57O75Lq6:0", "联系人", 0, LogEntry("other", "hi", 0, ""))),
            snapshot.histories[1].records
        )
    }

    @Test
    fun missing_root_is_a_valid_empty_snapshot() {
        val missing = temporaryFolder.root.toPath().resolve("missing")

        val snapshot = reader.read(missing).success()

        assertTrue(snapshot.notes.isEmpty())
        assertTrue(snapshot.contacts.isEmpty())
        assertTrue(snapshot.histories.isEmpty())
        assertFalse(Files.exists(missing, LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    fun non_array_non_object_wrong_type_blank_id_duplicate_id_and_corrupt_json_fail_without_source_mutation() {
        val cases = listOf(
            "non-array" to "{}",
            "non-object" to "[1]",
            "wrong-type" to "[{\"id\":\"n\",\"title\":7}]",
            "blank-id" to "[{\"id\":\"  \"}]",
            "duplicate-id" to "[{\"id\":\"n\"},{\"id\":\"n\"}]",
            "corrupt" to "[{"
        )

        cases.forEach { (name, json) ->
            val root = newRoot(name)
            write(root, "notes.json", json)
            val before = sourceState(root)

            val result = reader.read(root)

            assertTrue("$name should be rejected", result is LegacyKbReadResult.Rejected)
            assertEquals("$name changed source", before, sourceState(root))
        }
    }

    @Test
    fun duplicate_keys_trailing_tokens_and_android_permissive_json_are_rejected_without_source_mutation() {
        val cases = listOf(
            "duplicate-key" to "[{\"id\":\"n\",\"content\":\"first\",\"content\":\"second\"}]",
            "trailing-token" to "[] trailing",
            "single-quotes" to "[{'id':'n'}]",
            "comment" to "[/*comment*/{\"id\":\"n\"}]",
            "unquoted-name" to "[{id:\"n\"}]",
            "equals-semicolon" to "[{\"id\"=\"n\";}]"
        )

        cases.forEach { (name, json) ->
            val root = newRoot("strict-$name")
            write(root, "notes.json", json)
            val before = sourceState(root)

            assertTrue("$name should be rejected", reader.read(root) is LegacyKbReadResult.Rejected)
            assertEquals(before, sourceState(root))
        }
    }

    @Test
    fun note_contact_and_log_unknown_fields_are_rejected() {
        val cases = listOf<Pair<String, (Path) -> Unit>>(
            "note" to { root -> write(root, "notes.json", "[{\"id\":\"n\",\"future\":1}]") },
            "contact" to { root -> write(root, "contacts.json", "[{\"id\":\"c\",\"future\":1}]") },
            "log" to { root ->
                write(root, "contacts.json", "[{\"id\":\"c\"}]")
                write(root, "logs/c.json", "[{\"text\":\"hello\",\"future\":1}]")
            }
        )

        cases.forEach { (name, setup) ->
            val root = newRoot("unknown-field-$name")
            setup(root)
            val before = sourceState(root)

            assertTrue(reader.read(root) is LegacyKbReadResult.Rejected)
            assertEquals(before, sourceState(root))
        }
    }

    @Test
    fun exact_integral_numbers_are_accepted_but_long_overflow_is_rejected() {
        val valid = newRoot("exact-number")
        write(valid, "notes.json", "[{\"id\":\"n\",\"updatedAt\":1e3}]")
        assertEquals(1000L, reader.read(valid).success().notes.single().updatedAt)

        val overflow = newRoot("overflow-number")
        write(overflow, "notes.json", "[{\"id\":\"n\",\"updatedAt\":9223372036854775808}]")
        val before = sourceState(overflow)
        assertTrue(reader.read(overflow) is LegacyKbReadResult.Rejected)
        assertEquals(before, sourceState(overflow))
    }

    @Test
    fun illegal_or_ambiguous_contact_id_is_rejected_without_source_mutation() {
        val ids = listOf("", " ", ".", "..", "a/b", "a\\b", "bad\u0000id", "name.screen")

        ids.forEachIndexed { index, id ->
            val root = newRoot("bad-contact-$index")
            write(root, "contacts.json", "[{\"id\":${jsonString(id)},\"name\":\"x\"}]")
            val before = sourceState(root)

            val failure = reader.read(root).failure()

            val expected = if (id.isBlank()) LegacyMigrationFailureReason.BLANK_ID else LegacyMigrationFailureReason.ILLEGAL_CONTACT_ID
            assertEquals(expected, failure.reason)
            assertEquals(before, sourceState(root))
        }
    }

    @Test
    fun duplicate_contact_id_is_rejected_without_source_mutation() {
        val root = newRoot("duplicate-contact")
        write(root, "contacts.json", "[{\"id\":\"c\"},{\"id\":\"c\"}]")
        val before = sourceState(root)

        val failure = reader.read(root).failure()

        assertEquals(LegacyMigrationFailureReason.DUPLICATE_ID, failure.reason)
        assertEquals(before, sourceState(root))
    }

    @Test
    fun orphan_log_or_screen_unknown_tmp_or_corrupt_artifact_is_not_silently_ignored() {
        val setups = listOf<Pair<String, (Path) -> Unit>>(
            "orphan-log" to { root -> write(root, "contacts.json", "[]"); write(root, "logs/ghost.json", "[]") },
            "orphan-screen" to { root -> write(root, "contacts.json", "[]"); write(root, "logs/ghost.screen.json", "[]") },
            "screen-without-log" to { root -> write(root, "contacts.json", "[{\"id\":\"c\",\"name\":\"C\"}]"); write(root, "logs/c.screen.json", "[]") },
            "unknown" to { root -> write(root, "mystery.bin", "evidence") },
            "tmp" to { root -> write(root, "notes.json.tmp", "evidence") },
            "corrupt-artifact" to { root -> write(root, "contacts.json.corrupt.123", "evidence") }
        )

        setups.forEach { (name, setup) ->
            val root = newRoot(name)
            setup(root)
            val before = sourceState(root)

            val result = reader.read(root)

            assertTrue("$name should be rejected", result is LegacyKbReadResult.Rejected)
            assertEquals(before, sourceState(root))
        }
    }

    @Test
    fun log_over_300_is_recoverable_failure_not_truncated() {
        val root = newRoot("too-many-logs")
        write(root, "contacts.json", "[{\"id\":\"c\",\"name\":\"C\"}]")
        val rows = (0..300).joinToString(",", prefix = "[", postfix = "]") { index ->
            "{\"side\":\"other\",\"text\":\"$index\",\"ts\":$index,\"app\":\"p\"}"
        }
        write(root, "logs/c.json", rows)
        val before = sourceState(root)

        val failure = reader.read(root).failure()

        assertEquals(LegacyMigrationFailureReason.LOG_LIMIT_EXCEEDED, failure.reason)
        assertEquals(before, sourceState(root))
    }

    @Test
    fun wrong_log_or_screen_item_type_and_blank_log_text_are_rejected() {
        val cases = listOf(
            "log-non-object" to "[1]",
            "log-wrong-type" to "[{\"text\":\"x\",\"ts\":\"1\"}]",
            "log-blank-text" to "[{\"text\":\"   \"}]",
            "screen-non-string" to "[1]",
            "screen-empty-string" to "[\"\"]"
        )
        cases.forEach { (name, json) ->
            val root = newRoot(name)
            write(root, "contacts.json", "[{\"id\":\"c\",\"name\":\"C\"}]")
            write(root, "logs/c.json", if (name.startsWith("screen")) "[]" else json)
            if (name.startsWith("screen")) write(root, "logs/c.screen.json", json)
            val before = sourceState(root)

            assertTrue(reader.read(root) is LegacyKbReadResult.Rejected)
            assertEquals(before, sourceState(root))
        }
    }

    @Test
    fun symlink_is_rejected_without_touching_link_or_target() {
        val root = newRoot("symlink")
        val outside = temporaryFolder.newFile("outside.json").toPath()
        Files.write(outside, "[]".toByteArray(StandardCharsets.UTF_8))
        val link = root.resolve("notes.json")
        Files.createSymbolicLink(link, outside)
        val targetBytes = Files.readAllBytes(outside)

        val failure = reader.read(root).failure()

        assertEquals(LegacyMigrationFailureReason.SYMBOLIC_LINK, failure.reason)
        assertTrue(Files.isSymbolicLink(link))
        assertTrue(targetBytes.contentEquals(Files.readAllBytes(outside)))
    }

    @Test
    fun oversized_or_size_changing_file_is_rejected_without_source_mutation() {
        val oversized = newRoot("bounded-oversized")
        write(oversized, "notes.json", "[]   ")
        val oversizedBefore = sourceState(oversized)
        val oversizedFailure = LegacyKbReader(maxFileBytes = 4).read(oversized).failure()
        assertEquals(LegacyMigrationFailureReason.FILE_LIMIT_EXCEEDED, oversizedFailure.reason)
        assertEquals(oversizedBefore, sourceState(oversized))

        val changing = newRoot("bounded-changing")
        write(changing, "notes.json", "[]")
        val changingBefore = sourceState(changing)
        val changingReader = LegacyKbReader(
            boundedFileReader = BoundedFileReader(sizeProvider = { Files.size(it) + 1 })
        )
        val changingFailure = changingReader.read(changing).failure()
        assertEquals(LegacyMigrationFailureReason.FILE_CHANGED_DURING_READ, changingFailure.reason)
        assertEquals(changingBefore, sourceState(changing))
    }

    @Test
    fun legacy_file_limit_is_inclusive_and_defaults_to_sixteen_mebibytes() {
        val atBoundary = newRoot("bounded-exact")
        write(atBoundary, "notes.json", "[]")
        assertTrue(LegacyKbReader(maxFileBytes = 2).read(atBoundary) is LegacyKbReadResult.Success)

        val oversized = newRoot("bounded-default-overflow")
        val file = oversized.resolve("notes.json")
        FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { channel ->
            channel.position(16L * 1024 * 1024)
            channel.write(ByteBuffer.wrap(byteArrayOf('x'.code.toByte())))
        }
        val before = sourceState(oversized)

        val failure = LegacyKbReader().read(oversized).failure()

        assertEquals(LegacyMigrationFailureReason.FILE_LIMIT_EXCEEDED, failure.reason)
        assertEquals(before, sourceState(oversized))
    }

    private fun newRoot(name: String): Path = temporaryFolder.newFolder(name).toPath()

    private fun write(root: Path, relativePath: String, text: String) {
        val file = root.resolve(relativePath.replace('/', java.io.File.separatorChar))
        Files.createDirectories(file.parent)
        Files.write(file, text.toByteArray(StandardCharsets.UTF_8))
    }

    private fun LegacyKbReadResult.success(): LegacyKbSnapshot =
        (this as LegacyKbReadResult.Success).snapshot

    private fun LegacyKbReadResult.failure(): LegacyMigrationFailure =
        (this as LegacyKbReadResult.Rejected).failure

    private fun jsonString(value: String): String = buildString {
        append('"')
        value.forEach { ch ->
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\u0000' -> append("\\u0000")
                else -> append(ch)
            }
        }
        append('"')
    }

    private fun sourceState(root: Path): List<String> =
        Files.walk(root).use { paths ->
            paths.filter { it != root }.map { path ->
                val relative = root.relativize(path).toString().replace('\\', '/')
                when {
                    Files.isSymbolicLink(path) -> "$relative|link|${Files.readSymbolicLink(path)}"
                    Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) -> "$relative|dir"
                    else -> "$relative|${Files.size(path)}|${sha256(Files.readAllBytes(path))}"
                }
            }.sorted().toList()
        }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

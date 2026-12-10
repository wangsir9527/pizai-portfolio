package com.jev.probe.pet.memory

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jev.probe.core.ChatSnapshot
import com.jev.probe.core.Msg
import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.ContextBuilder
import com.jev.probe.core.kb.KbStore
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import com.jev.probe.pet.memory.db.AppDatabase
import com.jev.probe.pet.memory.db.entity.ContactEntity
import com.jev.probe.pet.memory.db.entity.KnowledgeNoteEntity
import java.util.ArrayDeque
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomKnowledgeRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: AppDatabase
    private lateinit var repository: RoomKnowledgeRepository
    private val ids = ArrayDeque<String>()
    private val legacyRoots = mutableListOf<Path>()

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        repository = RoomKnowledgeRepository(database, KnowledgeIdGenerator {
            if (ids.isEmpty()) "id-${System.nanoTime()}" else ids.removeFirst()
        }, nowMillis = { 100 }, ioDispatcher = Dispatchers.IO)
    }

    @After fun tearDown() {
        database.close()
        legacyRoots.forEach { it.toFile().deleteRecursively() }
    }

    @Test
    fun context_builder_output_matches_legacy_repository_for_the_same_fixture() = runBlocking {
        val legacyRoot = context.cacheDir.toPath().resolve("context-legacy-${System.nanoTime()}")
            .also(legacyRoots::add)
        val legacy = LegacyKnowledgeRepository(KbStore(legacyRoot, nowMillis = { 100 }), Dispatchers.IO)
        val contact = Contact("c", "小王", aliases = listOf("王总"), apps = listOf("wx"))
        val notes = listOf(
            Note("always", "常驻", "陪伴", alwaysOn = true, updatedAt = 1),
            Note("hit", "项目", "蓝鸟进度", tags = listOf("进度"), updatedAt = 2)
        )
        notes.forEach { note ->
            assertTrue(legacy.saveNote(note))
            assertTrue(repository.saveNote(note))
        }
        assertTrue(legacy.saveContact(contact))
        assertTrue(repository.saveContact(contact))
        val old = LogEntry("other", "昨天的旧进度", 1, "wx")
        ids += "old"
        assertTrue(legacy.appendLog("c", listOf(old), screenBatch = false))
        assertTrue(repository.appendLog("c", listOf(old), screenBatch = false))
        ids += "screen"
        val snapshot = ChatSnapshot("小王", listOf(Msg("other", "今天项目进度如何")))
        val settings = ContextHistorySettings(enabled = true, count = 30)

        val legacyContext = ContextBuilder(legacy, nowMillis = { 200 }).build(snapshot, "wx", settings)
        val roomContext = ContextBuilder(repository, nowMillis = { 200 }).build(snapshot, "wx", settings)

        assertEquals(legacyContext, roomContext)
    }

    @Test
    fun context_disabled_reads_notes_and_contact_but_inserts_no_room_chat_rows() = runBlocking {
        assertTrue(repository.saveContact(Contact("c", "小王", apps = listOf("wx"))))
        assertTrue(repository.saveNote(Note("n", "项目", "蓝鸟", alwaysOn = true)))

        val built = ContextBuilder(repository, nowMillis = { 200 }).build(
            ChatSnapshot("小王", listOf(Msg("other", "当前屏幕消息"))),
            "wx",
            ContextHistorySettings(enabled = false, count = 30)
        )

        assertEquals("c", built.contact?.id)
        assertEquals(listOf("n"), built.notes.map { it.id })
        assertEquals(0, database.knowledgeDao().chatLogCount())
    }

    @Test
    fun legacy_and_room_match_note_contact_order_find_merge_and_delete_behavior() = runBlocking {
        assertTrue(repository.saveNote(Note("n2", "二", "body")))
        assertTrue(repository.saveNote(Note("n1", "一", "body")))
        assertTrue(repository.saveNote(Note("n2", "二改", "body")))
        assertEquals(listOf("n2", "n1"), repository.notes().map { it.id })

        assertTrue(repository.saveContact(Contact("c1", "小王", aliases = listOf("王总"), apps = listOf("qq"))))
        assertTrue(repository.saveContact(Contact("c2", "王总", apps = listOf("wx"))))
        assertEquals("c2", repository.findContact("王总（3）", "wx")?.id)
        assertEquals("c1", repository.findContact("王总（3）", "unknown")?.id)

        ids += "c3"
        assertEquals("已存为联系人「小李」", repository.saveOrMergeContact("小李（2）", "wx"))
        assertEquals(listOf("小李（2）"), repository.contact("c3")?.aliases)
        assertEquals("联系人「小李」已存在", repository.saveOrMergeContact("小李", "wx"))
        assertEquals("已并入联系人「小李」", repository.saveOrMergeContact("小李", "qq"))
        assertEquals(listOf("wx", "qq"), repository.contact("c3")?.apps)

        assertTrue(repository.deleteNote("missing"))
        assertTrue(repository.deleteContact("missing"))
        assertTrue(repository.deleteContact("c3"))
        assertNull(repository.contact("c3"))
    }

    @Test
    fun append_equal_overlap_scroll_back_manual_and_more_than_300_matches_legacy_fixture() = runBlocking {
        assertTrue(repository.saveContact(Contact("c", "联系人")))
        ids.addAll((0..700).map { "log-$it" })
        val first = (0 until 299).map { LogEntry("other", "m$it", it.toLong(), "wx") }
        assertTrue(repository.appendLog("c", first, screenBatch = true))
        assertEquals(299, repository.logSize("c"))

        assertTrue(repository.appendLog("c", first.takeLast(1), screenBatch = true))
        assertEquals(299, repository.logSize("c"))
        assertTrue(repository.appendLog("c", listOf(first.last(), LogEntry("other", "new", 300, "wx")), true))
        assertEquals(300, repository.logSize("c"))
        assertEquals("new", repository.recentLog("c", 1).single().text)

        assertTrue(repository.appendLog("c", listOf(LogEntry("other", "old-page", 1, "wx")), true))
        assertEquals("new", repository.recentLog("c", 1).single().text)
        assertTrue(repository.appendLog("c", listOf(LogEntry("other", "manual", 301, "wx")), false))
        assertEquals(300, repository.logSize("c"))
        assertEquals("manual", repository.recentLog("c", 1).single().text)
    }

    @Test
    fun append_insert_failure_rolls_back_reinserted_logs_and_contact() = runBlocking {
        assertTrue(repository.saveContact(Contact("c", "联系人")))
        ids += "old"
        assertTrue(repository.appendLog("c", listOf(LogEntry("other", "old", 1, "wx")), true))
        val beforeRows = database.knowledgeDao().chatLogsForContact("c")
        val beforeContact = database.knowledgeDao().contactById("c")
        database.openHelper.writableDatabase.execSQL("""
            CREATE TEMP TRIGGER fail_log BEFORE INSERT ON chat_log
            WHEN NEW.text = 'boom'
            BEGIN SELECT RAISE(ABORT, 'forced'); END
        """.trimIndent())
        ids += "ok"
        ids += "boom"

        assertThrows(KnowledgeAccessException::class.java) {
            runBlocking {
                repository.appendLog("c", listOf(
                    LogEntry("other", "ok", 2, "wx"),
                    LogEntry("other", "boom", 3, "wx")
                ), false)
            }
        }
        assertEquals(beforeRows, database.knowledgeDao().chatLogsForContact("c"))
        assertEquals(beforeContact, database.knowledgeDao().contactById("c"))
    }

    @Test
    fun append_delete_failure_rolls_back_logs_and_contact() = runBlocking {
        assertTrue(repository.saveContact(Contact("c", "联系人")))
        ids += "old-delete"
        assertTrue(repository.appendLog("c", listOf(LogEntry("other", "old", 1, "wx")), true))
        val beforeRows = database.knowledgeDao().chatLogsForContact("c")
        val beforeContact = database.knowledgeDao().contactById("c")
        database.openHelper.writableDatabase.execSQL("""
            CREATE TEMP TRIGGER fail_log_delete BEFORE DELETE ON chat_log
            WHEN OLD.contactId = 'c'
            BEGIN SELECT RAISE(ABORT, 'forced'); END
        """.trimIndent())
        ids += "new-delete"

        assertThrows(KnowledgeAccessException::class.java) {
            runBlocking { repository.appendLog(
                "c", listOf(LogEntry("other", "new", 2, "wx")), false
            ) }
        }
        assertEquals(beforeRows, database.knowledgeDao().chatLogsForContact("c"))
        assertEquals(beforeContact, database.knowledgeDao().contactById("c"))
    }

    @Test
    fun last_screen_update_failure_rolls_back_logs_and_contact() = runBlocking {
        assertTrue(repository.saveContact(Contact("c", "联系人")))
        ids += "old-screen"
        val old = LogEntry("other", "old", 1, "wx")
        assertTrue(repository.appendLog("c", listOf(old), true))
        val beforeRows = database.knowledgeDao().chatLogsForContact("c")
        val beforeContact = database.knowledgeDao().contactById("c")
        database.openHelper.writableDatabase.execSQL("""
            CREATE TEMP TRIGGER fail_screen_update BEFORE UPDATE OF lastScreenKeysJson ON contact
            WHEN OLD.id = 'c'
            BEGIN SELECT RAISE(ABORT, 'forced'); END
        """.trimIndent())
        ids += "new-screen"

        assertThrows(KnowledgeAccessException::class.java) {
            runBlocking { repository.appendLog(
                "c", listOf(old, LogEntry("other", "new", 2, "wx")), true
            ) }
        }
        assertEquals(beforeRows, database.knowledgeDao().chatLogsForContact("c"))
        assertEquals(beforeContact, database.knowledgeDao().contactById("c"))
    }

    @Test
    fun contact_update_does_not_cascade_logs_but_delete_does() = runBlocking {
        assertTrue(repository.saveContact(Contact("c", "旧")))
        ids += "log"
        assertTrue(repository.appendLog("c", listOf(LogEntry("other", "kept", 1, "wx")), false))

        assertTrue(repository.saveContact(Contact("c", "新")))
        assertEquals(listOf("kept"), repository.recentLog("c", 10).map { it.text })
        assertTrue(repository.deleteContact("c"))
        assertEquals(0, database.knowledgeDao().chatLogCountForContact("c"))
    }

    @Test
    fun cross_contact_log_id_collision_is_skipped_and_exhaustion_does_not_poison_room() = runBlocking {
        assertTrue(repository.saveContact(Contact("a", "甲")))
        assertTrue(repository.saveContact(Contact("b", "乙")))
        ids += "shared"
        assertTrue(repository.appendLog("b", listOf(LogEntry("other", "b1", 1, "wx")), false))

        ids += "shared"
        ids += "fresh"
        assertTrue(repository.appendLog("a", listOf(LogEntry("other", "a1", 2, "wx")), false))
        assertEquals("live:fresh", database.knowledgeDao().chatLogsForContact("a").single().id)

        repeat(8) { ids += "shared" }
        assertFalse(repository.appendLog("a", listOf(LogEntry("other", "a2", 3, "wx")), false))
        assertEquals(listOf("a1"), repository.recentLog("a", 10).map { it.text })
        assertEquals(2, repository.counts().contacts)
        assertEquals(2, repository.counts().logLines)
    }

    @Test
    fun corrupt_tags_aliases_apps_or_screen_json_throws_recovery_instead_of_empty() = runBlocking {
        database.knowledgeDao().insertNotes(listOf(
            KnowledgeNoteEntity("n", "t", "c", "{}", false, true, 1, 0)
        ))
        assertThrows(KnowledgeAccessException::class.java) { runBlocking { repository.notes() } }
        database.knowledgeDao().deleteAllNotes()
        listOf(
            ContactEntity("aliases", "name", "{}", "[]", "", "", "", "[]", 1, 0),
            ContactEntity("apps", "name", "[]", "{}", "", "", "", "[]", 1, 0),
            ContactEntity("screen", "name", "[]", "[]", "", "", "", "{}", 1, 0)
        ).forEach { corrupt ->
            database.knowledgeDao().insertContacts(listOf(corrupt))
            assertThrows(KnowledgeAccessException::class.java) {
                runBlocking { repository.contacts() }
            }
            database.knowledgeDao().deleteAllContacts()
        }
    }

    @Test
    fun corrupt_existing_row_cannot_be_hidden_by_note_or_contact_update() = runBlocking {
        var legacyCalls = 0
        val legacy = object : KnowledgeRepository by repository {
            override suspend fun saveNote(note: Note): Boolean {
                legacyCalls++
                error("completed Room must not call legacy")
            }
            override suspend fun saveContact(contact: Contact): Boolean {
                legacyCalls++
                error("completed Room must not call legacy")
            }
        }
        val corruptNote = KnowledgeNoteEntity("n", "old", "body", "{}", false, true, 1, 0)
        database.knowledgeDao().insertNotes(listOf(corruptNote))
        val noteRouter = readyRoomRouter(legacy)
        val noteFailure = assertThrows(KnowledgeAccessException::class.java) {
            runBlocking { noteRouter.saveNote(Note("n", "new", "new body")) }
        }
        assertEquals(KnowledgeAccessFailure.RECOVERY_REQUIRED, noteFailure.reason)
        assertEquals(corruptNote, database.knowledgeDao().noteById("n"))
        assertEquals(
            KnowledgeAvailability.RecoverableFailure(
                KnowledgeFailure.RoomIntegrityFailed,
                legacyReadOnly = false
            ),
            noteRouter.availability.value
        )

        val corruptContact = ContactEntity(
            "c", "old", "[]", "[]", "", "", "", "{}", 1, 0
        )
        database.knowledgeDao().insertContacts(listOf(corruptContact))
        val contactRouter = readyRoomRouter(legacy)
        val contactFailure = assertThrows(KnowledgeAccessException::class.java) {
            runBlocking { contactRouter.saveContact(Contact("c", "new")) }
        }
        assertEquals(KnowledgeAccessFailure.RECOVERY_REQUIRED, contactFailure.reason)
        assertEquals(corruptContact, database.knowledgeDao().contactById("c"))
        assertEquals(
            KnowledgeAvailability.RecoverableFailure(
                KnowledgeFailure.RoomIntegrityFailed,
                legacyReadOnly = false
            ),
            contactRouter.availability.value
        )
        assertEquals(0, legacyCalls)
    }

    @Test
    fun oversized_incoming_lists_return_false_without_poisoning_ready_room_route() = runBlocking {
        val router = readyRoomRouter(repository)
        val tooMany = List(10_001) { "value-$it" }

        assertFalse(router.saveNote(Note("large-note", "title", "body", tags = tooMany)))
        assertFalse(router.saveContact(Contact("large-contact", "name", aliases = tooMany)))
        assertTrue(router.saveContact(Contact("healthy", "healthy")))
        val oversizedScreen = List(10_001) {
            LogEntry("other", "message-$it", it.toLong(), "wx")
        }
        assertFalse(router.appendLog("healthy", oversizedScreen, screenBatch = true))
        assertEquals(0, router.logSize("healthy"))
        assertEquals(KnowledgeAvailability.ReadyRoom, router.availability.value)
        assertEquals(0, router.counts().notes)
        assertEquals(1, router.counts().contacts)
        assertEquals(KnowledgeAvailability.ReadyRoom, router.availability.value)
    }

    private fun readyRoomRouter(legacy: KnowledgeRepository): KnowledgeRouter =
        MigratingKnowledgeRepository(
            legacy = legacy,
            room = repository,
            startupProbe = KnowledgeStartupProbe { KnowledgeStartup.Room("a".repeat(64), 1) }
        )
}

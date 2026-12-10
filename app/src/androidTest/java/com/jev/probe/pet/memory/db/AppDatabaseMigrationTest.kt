package com.jev.probe.pet.memory.db

import android.content.Context
import android.database.Cursor
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val databaseName = "pizai-v1-schema-${UUID.randomUUID()}.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java
    )

    @After
    fun tearDown() {
        context.deleteDatabase(databaseName)
    }

    @Test
    fun committed_v1_schema_validates_strictly_and_preserves_every_seeded_column() {
        helper.createDatabase(databaseName, 1).use { database ->
            seedEveryProductTable(database)
        }

        helper.runMigrationsAndValidate(databaseName, 1, true).use { database ->
            assertEquals(
                setOf(
                    "knowledge_note",
                    "contact",
                    "chat_log",
                    "pet_state",
                    "pet_event",
                    "memory_fact"
                ),
                queryStrings(
                    database,
                    "SELECT name FROM sqlite_master WHERE type='table' ORDER BY name"
                ).filterNot {
                    it == "android_metadata" || it == "room_master_table" ||
                        it.startsWith("sqlite_")
                }.toSet()
            )
            assertEquals(
                "c420e2f67524e99e0176161f9fe82513",
                queryStrings(database, "SELECT identity_hash FROM room_master_table WHERE id=42")
                    .single()
            )
            assertEquals(
                setOf(
                    "index_knowledge_note_sortOrdinal",
                    "index_contact_sortOrdinal",
                    "index_chat_log_contactId",
                    "index_chat_log_contactId_sequence",
                    "index_pet_event_occurredAt",
                    "index_memory_fact_kind"
                ),
                queryStrings(
                    database,
                    "SELECT name FROM sqlite_master WHERE type='index' AND name NOT LIKE 'sqlite_%'"
                ).toSet()
            )
            assertEquals(
                listOf(listOf("contact", "contactId", "id", "NO ACTION", "CASCADE")),
                foreignKeys(database, "chat_log")
            )
            assertFalse(database.query("PRAGMA foreign_key_check").use(Cursor::moveToFirst))

            assertSingleRow(
                database,
                "SELECT id,title,content,tagsJson,alwaysOn,enabled,updatedAt,sortOrdinal " +
                    "FROM knowledge_note",
                listOf("note-1", "标题", "正文", "[\"tag\"]", 1L, 0L, 101L, 3L)
            )
            assertSingleRow(
                database,
                "SELECT id,name,aliasesJson,appsJson,relationship,notes,autoSummary," +
                    "lastScreenKeysJson,updatedAt,sortOrdinal FROM contact",
                listOf(
                    "contact-1", "小明", "[\"阿明\"]", "[\"wechat\"]", "朋友", "备注",
                    "自动摘要", "[\"screen-1\"]", 202L, 4L
                )
            )
            assertSingleRow(
                database,
                "SELECT id,contactId,sequence,side,text,ts,app FROM chat_log",
                listOf("log-1", "contact-1", 5L, "other", "你好", 303L, "wechat")
            )
            assertSingleRow(
                database,
                "SELECT id,runtimeVersion,runtimeStateJson,recentEventIdsJson," +
                    "recentActionIdsJson,pendingReservationsJson,runtimeBatchHash," +
                    "knowledgeImportVersion,knowledgeImportHash,knowledgeImportSchemaVersion," +
                    "wipePhase FROM pet_state",
                listOf(
                    1L, 7L, "{\"mood\":\"happy\"}", "[\"event-1\"]", "[\"action-1\"]",
                    "[{\"id\":\"reservation-1\"}]", "runtime-hash", 1L,
                    "a".repeat(64), 1L, "ALL_MODEL_PENDING"
                )
            )
            assertSingleRow(
                database,
                "SELECT recordKind,eventOrActionId,eventType,actionType,result,failureReason," +
                    "occurredAt,opaqueSourceId,safePayloadJson FROM pet_event",
                listOf(
                    "EVENT", "event-1", "MESSAGE_SEEN", "WAVE", "SUCCESS", "none",
                    "2026-10-07T01:02:03Z", "source-1", "{\"safe\":true}"
                )
            )
            assertSingleRow(
                database,
                "SELECT id,kind,summary,createdAt,updatedAt FROM memory_fact",
                listOf("memory-1", "preference", "主人喜欢安静", 404L, 505L)
            )
        }
    }

    private fun seedEveryProductTable(database: SupportSQLiteDatabase) {
        database.execSQL(
            "INSERT INTO knowledge_note(id,title,content,tagsJson,alwaysOn,enabled,updatedAt," +
                "sortOrdinal) VALUES (?,?,?,?,?,?,?,?)",
            arrayOf("note-1", "标题", "正文", "[\"tag\"]", 1, 0, 101L, 3)
        )
        database.execSQL(
            "INSERT INTO contact(id,name,aliasesJson,appsJson,relationship,notes,autoSummary," +
                "lastScreenKeysJson,updatedAt,sortOrdinal) VALUES (?,?,?,?,?,?,?,?,?,?)",
            arrayOf(
                "contact-1", "小明", "[\"阿明\"]", "[\"wechat\"]", "朋友", "备注",
                "自动摘要", "[\"screen-1\"]", 202L, 4
            )
        )
        database.execSQL(
            "INSERT INTO chat_log(id,contactId,sequence,side,text,ts,app) VALUES (?,?,?,?,?,?,?)",
            arrayOf("log-1", "contact-1", 5, "other", "你好", 303L, "wechat")
        )
        database.execSQL(
            "INSERT INTO pet_state(id,runtimeVersion,runtimeStateJson,recentEventIdsJson," +
                "recentActionIdsJson,pendingReservationsJson,runtimeBatchHash," +
                "knowledgeImportVersion,knowledgeImportHash,knowledgeImportSchemaVersion," +
                "wipePhase) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
            arrayOf(
                1, 7L, "{\"mood\":\"happy\"}", "[\"event-1\"]", "[\"action-1\"]",
                "[{\"id\":\"reservation-1\"}]", "runtime-hash", 1,
                "a".repeat(64), 1, "ALL_MODEL_PENDING"
            )
        )
        database.execSQL(
            "INSERT INTO pet_event(recordKind,eventOrActionId,eventType,actionType,result," +
                "failureReason,occurredAt,opaqueSourceId,safePayloadJson) " +
                "VALUES (?,?,?,?,?,?,?,?,?)",
            arrayOf(
                "EVENT", "event-1", "MESSAGE_SEEN", "WAVE", "SUCCESS", "none",
                "2026-10-07T01:02:03Z", "source-1", "{\"safe\":true}"
            )
        )
        database.execSQL(
            "INSERT INTO memory_fact(id,kind,summary,createdAt,updatedAt) VALUES (?,?,?,?,?)",
            arrayOf("memory-1", "preference", "主人喜欢安静", 404L, 505L)
        )
    }

    private fun queryStrings(database: SupportSQLiteDatabase, statement: String): List<String> =
        buildList {
            database.query(statement).use { cursor ->
                while (cursor.moveToNext()) add(cursor.getString(0))
            }
        }

    private fun foreignKeys(database: SupportSQLiteDatabase, table: String): List<List<String>> =
        buildList {
            database.query("PRAGMA foreign_key_list(`$table`)").use { cursor ->
                val referencedTable = cursor.getColumnIndexOrThrow("table")
                val from = cursor.getColumnIndexOrThrow("from")
                val to = cursor.getColumnIndexOrThrow("to")
                val onUpdate = cursor.getColumnIndexOrThrow("on_update")
                val onDelete = cursor.getColumnIndexOrThrow("on_delete")
                while (cursor.moveToNext()) {
                    add(
                        listOf(
                            cursor.getString(referencedTable),
                            cursor.getString(from),
                            cursor.getString(to),
                            cursor.getString(onUpdate),
                            cursor.getString(onDelete)
                        )
                    )
                }
            }
        }

    private fun assertSingleRow(
        database: SupportSQLiteDatabase,
        statement: String,
        expected: List<Any?>
    ) {
        database.query(statement).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(expected.size, cursor.columnCount)
            assertEquals(
                expected,
                List(cursor.columnCount) { column ->
                    when (cursor.getType(column)) {
                        Cursor.FIELD_TYPE_NULL -> null
                        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(column)
                        Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(column)
                        Cursor.FIELD_TYPE_STRING -> cursor.getString(column)
                        Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(column).toList()
                        else -> error("Unexpected SQLite field type")
                    }
                }
            )
            assertFalse(cursor.moveToNext())
        }
    }
}

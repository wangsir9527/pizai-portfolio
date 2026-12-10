package com.jev.probe.pet.memory

import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.KbCounts
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import com.jev.probe.pet.memory.migration.LegacyBackupStore
import com.jev.probe.pet.memory.migration.LegacyMigrationFailure
import com.jev.probe.pet.memory.migration.LegacyMigrationFailureReason
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MigratingKnowledgeRepositoryTest {

    @Test
    fun existing_database_evidence_fails_closed_without_creating_or_opening_room() = runTest {
        val directory = Files.createTempDirectory("kb-startup-probe")
        val database = directory.resolve("pizai-v1.db")
        val legacyRoot = directory.resolve("kb")
        Files.write(database, byteArrayOf(1, 2, 3))

        val startup = ExistingDatabaseStartupProbe(database.toFile(), legacyRoot).inspect()

        assertEquals(
            KnowledgeStartup.Recovery(
                KnowledgeFailure.RoomOpenFailed,
                legacyReadable = false,
                legacyWriteAllowed = false
            ),
            startup
        )
        assertEquals(3L, Files.size(database))
    }

    @Test
    fun damaged_legacy_source_is_detected_during_startup_without_room_evidence() = runTest {
        val directory = Files.createTempDirectory("kb-startup-damaged")
        val legacyRoot = Files.createDirectories(directory.resolve("kb"))
        Files.write(legacyRoot.resolve("notes.json"), "[{broken".toByteArray())

        val startup = ExistingDatabaseStartupProbe(
            directory.resolve("pizai-v1.db").toFile(),
            legacyRoot
        ).inspect()

        assertEquals(
            KnowledgeStartup.Recovery(
                KnowledgeFailure.Legacy(
                    LegacyMigrationFailure(
                        LegacyMigrationFailureReason.MALFORMED_JSON,
                        "notes.json"
                    )
                ),
                legacyReadable = true,
                legacyWriteAllowed = false
            ),
            startup
        )
    }

    @Test
    fun availability_stays_initializing_until_marker_probe_finishes() = runTest {
        val releaseProbe = CompletableDeferred<Unit>()
        val router = router(
            legacy = FakeRepository(),
            probe = KnowledgeStartupProbe {
                releaseProbe.await()
                KnowledgeStartup.Legacy
            }
        )

        val read = async { router.notes() }

        assertEquals(KnowledgeAvailability.Initializing, router.availability.value)
        releaseProbe.complete(Unit)
        read.await()
        assertEquals(KnowledgeAvailability.ReadyLegacy, router.availability.value)
    }

    @Test
    fun first_business_call_initializes_once_and_then_uses_one_backend() = runTest {
        var probes = 0
        val legacy = FakeRepository()
        val router = router(legacy, probe = KnowledgeStartupProbe {
            probes++
            KnowledgeStartup.Legacy
        })

        List(8) { async { router.notes() } }.awaitAll()

        assertEquals(1, probes)
        assertEquals(8, legacy.noteListCalls)
    }

    @Test
    fun completed_marker_selects_room_without_any_legacy_call() = runTest {
        val legacy = FakeRepository()
        val room = FakeRepository(notes = listOf(Note("room", "r", "r")))
        val router = router(legacy, room, KnowledgeStartupProbe {
            KnowledgeStartup.Room("a".repeat(64), 1)
        })

        assertEquals("room", router.notes().single().id)
        assertEquals(0, legacy.noteListCalls)
        assertEquals(1, room.noteListCalls)
        assertEquals(KnowledgeAvailability.ReadyRoom, router.availability.value)
    }

    @Test
    fun preexisting_room_open_failure_never_falls_back_to_legacy() = runTest {
        val legacy = FakeRepository(notes = listOf(Note("legacy", "l", "l")))
        val router = router(legacy, probe = KnowledgeStartupProbe {
            KnowledgeStartup.Recovery(
                KnowledgeFailure.RoomOpenFailed,
                legacyReadable = false,
                legacyWriteAllowed = false
            )
        })

        val failure = runCatching { router.notes() }.exceptionOrNull()

        assertTrue(failure is KnowledgeAccessException)
        assertEquals(0, legacy.noteListCalls)
        assertTrue(router.availability.value is KnowledgeAvailability.RecoverableFailure)
        assertEquals(
            MigrationResult.Failed(KnowledgeFailure.MigrationNotReady),
            router.migrateIfNeeded()
        )
    }

    @Test
    fun business_call_never_retries_on_other_backend_after_failure() = runTest {
        val damage = LegacyMigrationFailure(LegacyMigrationFailureReason.MALFORMED_JSON, "notes.json")
        val legacy = FakeRepository(
            noteFailure = KnowledgeAccessException(KnowledgeAccessFailure.SOURCE_DAMAGED, damage)
        )
        val room = FakeRepository(notes = listOf(Note("room", "r", "r")))
        val router = router(legacy, room, KnowledgeStartupProbe { KnowledgeStartup.Legacy })

        val failure = runCatching { router.notes() }.exceptionOrNull()

        assertTrue(failure is KnowledgeAccessException)
        assertEquals(1, legacy.noteListCalls)
        assertEquals(0, room.noteListCalls)
    }

    @Test
    fun runtime_legacy_damage_switches_global_route_read_only_and_repair_can_retry_migration() = runTest {
        val damage = LegacyMigrationFailure(LegacyMigrationFailureReason.MALFORMED_JSON, "notes.json")
        val legacy = FakeRepository(
            noteFailure = KnowledgeAccessException(KnowledgeAccessFailure.SOURCE_DAMAGED, damage)
        )
        val room = FakeRepository(notes = listOf(Note("room", "r", "r")))
        var startup: KnowledgeStartup = KnowledgeStartup.Legacy
        var imports = 0
        val source = Files.createTempDirectory("kb-runtime-repair")
        val backups = Files.createTempDirectory("kb-runtime-repair-backup")
        val router = router(legacy, room, KnowledgeStartupProbe { startup },
            KnowledgeMigrationComponents(source, LegacyBackupStore(backups), VerifiedLegacyImporter {
                imports++
                startup = KnowledgeStartup.Room(it.manifest.manifestHash, 1)
                LegacyImportResult.Committed(it.manifest.manifestHash)
            }))

        assertTrue(runCatching { router.notes() }.exceptionOrNull() is KnowledgeAccessException)
        assertEquals(
            KnowledgeAvailability.RecoverableFailure(
                KnowledgeFailure.Legacy(damage),
                legacyReadOnly = true
            ),
            router.availability.value
        )
        assertEquals(emptyList<Contact>(), router.contacts())
        assertTrue(runCatching { router.saveNote(Note("n", "t", "c")) }.exceptionOrNull()
            is KnowledgeAccessException)
        assertEquals(0, legacy.saveCalls)

        legacy.noteFailure = null
        assertTrue(router.migrateIfNeeded() is MigrationResult.Migrated)
        assertEquals(1, imports)
        assertEquals(KnowledgeAvailability.ReadyRoom, router.availability.value)
        assertEquals("room", router.notes().single().id)
    }

    @Test
    fun migration_waits_for_inflight_legacy_write_and_blocks_new_operations() = runTest {
        val writeEntered = CompletableDeferred<Unit>()
        val releaseWrite = CompletableDeferred<Unit>()
        val legacy = FakeRepository(onSave = {
            writeEntered.complete(Unit)
            releaseWrite.await()
        })
        val room = FakeRepository(notes = listOf(Note("room", "r", "r")))
        var startup: KnowledgeStartup = KnowledgeStartup.Legacy
        val source = Files.createTempDirectory("kb-router-source")
        val backups = Files.createTempDirectory("kb-router-backup")
        var imports = 0
        val router = router(
            legacy,
            room,
            KnowledgeStartupProbe { startup },
            KnowledgeMigrationComponents(
                source,
                LegacyBackupStore(backups),
                VerifiedLegacyImporter {
                    imports++
                    startup = KnowledgeStartup.Room(it.manifest.manifestHash, 1)
                    LegacyImportResult.Committed(it.manifest.manifestHash)
                }
            )
        )

        val firstWrite = async { router.saveNote(Note("legacy", "l", "l")) }
        writeEntered.await()
        val migration = async { router.migrateIfNeeded() }
        val newRead = async { router.notes() }
        assertTrue(!migration.isCompleted)
        assertTrue(!newRead.isCompleted)

        releaseWrite.complete(Unit)

        assertTrue(firstWrite.await())
        assertTrue(migration.await() is MigrationResult.Migrated)
        assertEquals("room", newRead.await().single().id)
        assertEquals(1, imports)
        assertEquals(1, legacy.saveCalls)
        assertEquals(1, room.noteListCalls)
    }

    @Test
    fun two_migration_callers_share_one_barrier_and_one_import() = runTest {
        val legacy = FakeRepository()
        val room = FakeRepository()
        var startup: KnowledgeStartup = KnowledgeStartup.Legacy
        var imports = 0
        val source = Files.createTempDirectory("kb-router-source")
        val backups = Files.createTempDirectory("kb-router-backup")
        val importerEntered = CompletableDeferred<Unit>()
        val releaseImporter = CompletableDeferred<Unit>()
        val router = router(legacy, room, KnowledgeStartupProbe { startup },
            KnowledgeMigrationComponents(source, LegacyBackupStore(backups), VerifiedLegacyImporter {
                imports++
                importerEntered.complete(Unit)
                releaseImporter.await()
                startup = KnowledgeStartup.Room(it.manifest.manifestHash, 1)
                LegacyImportResult.Committed(it.manifest.manifestHash)
            }))

        val first = async { router.migrateIfNeeded() }
        importerEntered.await()
        val second = async { router.migrateIfNeeded() }
        releaseImporter.complete(Unit)

        val results = awaitAll(first, second)
        assertEquals(1, imports)
        assertSame(results[0], results[1])
    }

    @Test
    fun cancellation_after_import_commit_rechecks_marker_and_routes_room() = runTest {
        val legacy = FakeRepository()
        val room = FakeRepository(notes = listOf(Note("room", "r", "r")))
        var startup: KnowledgeStartup = KnowledgeStartup.Legacy
        val source = Files.createTempDirectory("kb-router-source")
        val backups = Files.createTempDirectory("kb-router-backup")
        val committed = CompletableDeferred<Unit>()
        val holdImporter = CompletableDeferred<Unit>()
        val router = router(legacy, room, KnowledgeStartupProbe { startup },
            KnowledgeMigrationComponents(source, LegacyBackupStore(backups), VerifiedLegacyImporter {
                startup = KnowledgeStartup.Room(it.manifest.manifestHash, 1)
                committed.complete(Unit)
                holdImporter.await()
                LegacyImportResult.Committed(it.manifest.manifestHash)
            }))

        val owner = launch { router.migrateIfNeeded() }
        committed.await()
        owner.cancelAndJoin()

        assertEquals(KnowledgeAvailability.ReadyRoom, router.availability.value)
        assertEquals("room", router.notes().single().id)
        assertEquals(0, legacy.noteListCalls)
    }

    @Test
    fun migration_without_room_components_is_explicitly_not_ready() = runTest {
        val legacy = FakeRepository()
        val router = router(legacy)

        assertEquals(
            MigrationResult.Failed(KnowledgeFailure.MigrationNotReady),
            router.migrateIfNeeded()
        )
        assertEquals(KnowledgeAvailability.ReadyLegacy, router.availability.value)
    }

    @Test
    fun startup_recheck_failure_fails_closed_instead_of_leaving_migrating_route() = runTest {
        val legacy = FakeRepository(notes = listOf(Note("legacy", "l", "l")))
        val room = FakeRepository()
        var probes = 0
        val source = Files.createTempDirectory("kb-router-probe-failure")
        val backups = Files.createTempDirectory("kb-router-probe-failure-backup")
        val router = router(legacy, room, KnowledgeStartupProbe {
            if (++probes == 1) KnowledgeStartup.Legacy else error("probe failure")
        }, KnowledgeMigrationComponents(source, LegacyBackupStore(backups), VerifiedLegacyImporter {
            LegacyImportResult.Committed(it.manifest.manifestHash)
        }))

        val result = router.migrateIfNeeded()
        val readFailure = runCatching { router.notes() }.exceptionOrNull()

        assertEquals(MigrationResult.Failed(KnowledgeFailure.RoomOpenFailed), result)
        assertEquals(
            KnowledgeAvailability.RecoverableFailure(
                KnowledgeFailure.RoomOpenFailed,
                legacyReadOnly = false
            ),
            router.availability.value
        )
        assertTrue(readFailure is KnowledgeAccessException)
        assertEquals(0, legacy.noteListCalls)
    }

    @Test
    fun repeated_startup_recheck_cancellation_fails_closed_then_rethrows_original_cancellation() = runTest {
        val original = CancellationException("original marker recheck cancelled")
        val finalRecheck = CancellationException("non-cancellable marker recheck failed")
        var probes = 0
        val legacy = FakeRepository(notes = listOf(Note("legacy", "l", "l")))
        val source = Files.createTempDirectory("kb-router-probe-cancel")
        val backups = Files.createTempDirectory("kb-router-probe-cancel-backup")
        val router = router(legacy, FakeRepository(), KnowledgeStartupProbe {
            when (++probes) {
                1 -> KnowledgeStartup.Legacy
                2 -> throw original
                else -> throw finalRecheck
            }
        }, KnowledgeMigrationComponents(source, LegacyBackupStore(backups), VerifiedLegacyImporter {
            LegacyImportResult.Committed(it.manifest.manifestHash)
        }))

        val failure = runCatching { router.migrateIfNeeded() }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertEquals(original.message, failure?.message)
        assertEquals(
            KnowledgeAvailability.RecoverableFailure(
                KnowledgeFailure.RoomOpenFailed,
                legacyReadOnly = false
            ),
            router.availability.value
        )
        assertTrue(runCatching { router.notes() }.exceptionOrNull() is KnowledgeAccessException)
        assertEquals(0, legacy.noteListCalls)
        assertEquals(
            MigrationResult.Failed(KnowledgeFailure.MigrationNotReady),
            router.migrateIfNeeded()
        )
    }

    @Test
    fun repaired_legacy_source_can_retry_from_recovery_and_import_once() = runTest {
        val legacy = FakeRepository()
        val room = FakeRepository()
        var startup: KnowledgeStartup = KnowledgeStartup.Legacy
        var imports = 0
        val source = Files.createTempDirectory("kb-router-repair")
        val backups = Files.createTempDirectory("kb-router-repair-backup")
        Files.write(source.resolve("notes.json"), "[{broken".toByteArray())
        val router = router(legacy, room, KnowledgeStartupProbe { startup },
            KnowledgeMigrationComponents(source, LegacyBackupStore(backups), VerifiedLegacyImporter {
                imports++
                startup = KnowledgeStartup.Room(it.manifest.manifestHash, 1)
                LegacyImportResult.Committed(it.manifest.manifestHash)
            }))

        val failed = router.migrateIfNeeded()
        assertTrue(failed is MigrationResult.Failed)
        assertTrue(router.availability.value is KnowledgeAvailability.RecoverableFailure)
        assertEquals(0, imports)

        Files.write(source.resolve("notes.json"), "[]".toByteArray())
        val retried = router.migrateIfNeeded()

        assertTrue(retried is MigrationResult.Migrated)
        assertEquals(1, imports)
        assertEquals(KnowledgeAvailability.ReadyRoom, router.availability.value)
    }

    @Test
    fun room_integrity_failure_switches_to_backend_null_and_never_calls_legacy() = runTest {
        val legacy = FakeRepository(notes = listOf(Note("legacy", "l", "l")))
        val room = FakeRepository(
            noteFailure = KnowledgeAccessException(KnowledgeAccessFailure.RECOVERY_REQUIRED)
        )
        val router = router(legacy, room, KnowledgeStartupProbe {
            KnowledgeStartup.Room("a".repeat(64), 1)
        })

        assertTrue(runCatching { router.notes() }.exceptionOrNull() is KnowledgeAccessException)
        room.noteFailure = null
        assertTrue(runCatching { router.notes() }.exceptionOrNull() is KnowledgeAccessException)

        assertEquals(0, legacy.noteListCalls)
        assertEquals(1, room.noteListCalls)
        assertEquals(
            KnowledgeAvailability.RecoverableFailure(
                KnowledgeFailure.RoomIntegrityFailed,
                legacyReadOnly = false
            ),
            router.availability.value
        )
    }

    @Test
    fun invalid_room_write_input_returning_false_does_not_poison_ready_room() = runTest {
        val room = FakeRepository(saveResult = false)
        val router = router(FakeRepository(), room, KnowledgeStartupProbe {
            KnowledgeStartup.Room("a".repeat(64), 1)
        })

        assertEquals(false, router.saveNote(Note(" ", "t", "c")))

        assertEquals(KnowledgeAvailability.ReadyRoom, router.availability.value)
        assertEquals(1, room.saveCalls)
    }

    @Test
    fun completed_room_failure_cannot_retry_migration_from_legacy() = runTest {
        val legacy = FakeRepository()
        val room = FakeRepository(
            noteFailure = KnowledgeAccessException(KnowledgeAccessFailure.RECOVERY_REQUIRED)
        )
        val router = router(legacy, room, KnowledgeStartupProbe {
            KnowledgeStartup.Room("a".repeat(64), 1)
        })
        assertTrue(runCatching { router.notes() }.exceptionOrNull() is KnowledgeAccessException)

        assertEquals(
            MigrationResult.Failed(KnowledgeFailure.MigrationNotReady),
            router.migrateIfNeeded()
        )
        assertEquals(0, legacy.noteListCalls)
    }

    private fun router(
        legacy: FakeRepository,
        room: FakeRepository? = null,
        probe: KnowledgeStartupProbe = KnowledgeStartupProbe { KnowledgeStartup.Legacy },
        components: KnowledgeMigrationComponents? = null
    ) = MigratingKnowledgeRepository(legacy, room, probe, components)
}

private class FakeRepository(
    private val notes: List<Note> = emptyList(),
    var noteFailure: Throwable? = null,
    private val saveResult: Boolean = true,
    private val onSave: suspend () -> Unit = {}
) : KnowledgeRepository {
    var noteListCalls = 0
    var saveCalls = 0

    override suspend fun notes(): List<Note> {
        noteListCalls++
        noteFailure?.let { throw it }
        return notes
    }
    override suspend fun note(id: String) = notes.firstOrNull { it.id == id }
    override suspend fun saveNote(note: Note): Boolean { saveCalls++; onSave(); return saveResult }
    override suspend fun deleteNote(id: String) = true
    override suspend fun contacts(): List<Contact> = emptyList()
    override suspend fun contact(id: String): Contact? = null
    override suspend fun saveContact(contact: Contact) = true
    override suspend fun deleteContact(id: String) = true
    override suspend fun findContact(title: String, appPackage: String): Contact? = null
    override suspend fun saveOrMergeContact(title: String, appPackage: String) = "ok"
    override suspend fun appendLog(contactId: String, entries: List<LogEntry>, screenBatch: Boolean) = true
    override suspend fun recentLog(contactId: String, limit: Int): List<LogEntry> = emptyList()
    override suspend fun logSize(contactId: String) = 0
    override suspend fun clearLog(contactId: String) = true
    override suspend fun counts() = KbCounts(notes.size, 0, 0)
}

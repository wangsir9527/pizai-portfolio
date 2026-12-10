package com.jev.probe.pet.memory

import com.jev.probe.core.kb.Contact
import com.jev.probe.core.kb.KbCounts
import com.jev.probe.core.kb.LogEntry
import com.jev.probe.core.kb.Note
import com.jev.probe.pet.memory.migration.LegacyBackupStore
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MigratingKnowledgeRepositoryWipeFenceTest {
    @Test
    fun active_migration_before_first_check_finishes_before_wipe_enters() = runTest {
        var startup: KnowledgeStartup = KnowledgeStartup.Legacy
        val importerEntered = CompletableDeferred<Unit>()
        val releaseImporter = CompletableDeferred<Unit>()
        val room = FenceRepository(KbCounts(7, 8, 9))
        val router = router(room = room, probe = { startup }, importer = {
            importerEntered.complete(Unit)
            releaseImporter.await()
            startup = KnowledgeStartup.Room("a".repeat(64), 1)
        })

        val migration = async { router.migrateIfNeeded() }
        importerEntered.await()
        var wipeEntered = false
        val wipe = async { router.withExclusiveWipe { wipeEntered = true; it } }
        yield()

        assertFalse(wipeEntered)
        releaseImporter.complete(Unit)
        assertTrue(migration.await() is MigrationResult.Migrated)
        assertEquals(KbCounts(7, 8, 9), wipe.await())
    }

    @Test
    fun migration_registered_between_checks_is_observed_before_wipe_retries_lock() = runTest {
        var startup: KnowledgeStartup = KnowledgeStartup.Legacy
        val writeEntered = CompletableDeferred<Unit>()
        val releaseWrite = CompletableDeferred<Unit>()
        val importerEntered = CompletableDeferred<Unit>()
        val releaseImporter = CompletableDeferred<Unit>()
        val legacy = FenceRepository(KbCounts(1, 2, 3), onSave = {
            writeEntered.complete(Unit)
            releaseWrite.await()
        })
        val room = FenceRepository(KbCounts(4, 5, 6))
        val router = router(legacy, room, { startup }) {
            importerEntered.complete(Unit)
            releaseImporter.await()
            startup = KnowledgeStartup.Room("b".repeat(64), 1)
        }

        val write = async { router.saveNote(Note("n", "t", "c")) }
        writeEntered.await()
        var wipeEntered = false
        val wipe = async { router.withExclusiveWipe { wipeEntered = true; it } }
        yield()
        val migration = async { router.migrateIfNeeded() }
        yield()
        releaseWrite.complete(Unit)
        importerEntered.await()

        assertFalse(wipeEntered)
        releaseImporter.complete(Unit)
        assertTrue(write.await())
        assertTrue(migration.await() is MigrationResult.Migrated)
        assertEquals(KbCounts(4, 5, 6), wipe.await())
    }

    @Test
    fun migration_registered_after_wipe_owns_lock_cannot_import_past_pending_route() = runTest {
        var startup: KnowledgeStartup = KnowledgeStartup.Legacy
        var imports = 0
        var rawPhase = WipePhase.NONE.stored
        val wipeEntered = CompletableDeferred<Unit>()
        val releaseWipe = CompletableDeferred<Unit>()
        val router = router(probe = { startup }, phase = { rawPhase }, importer = {
            imports++
            startup = KnowledgeStartup.Room("c".repeat(64), 1)
        })

        val wipe = async {
            router.withExclusiveWipe {
                rawPhase = WipePhase.KNOWLEDGE_PENDING.stored
                startup = KnowledgeStartup.Recovery(
                    KnowledgeFailure.WipePending,
                    legacyReadable = false,
                    legacyWriteAllowed = false
                )
                wipeEntered.complete(Unit)
                releaseWipe.await()
            }
        }
        wipeEntered.await()
        val migration = async { router.migrateIfNeeded() }
        yield()

        assertFalse(migration.isCompleted)
        releaseWipe.complete(Unit)
        wipe.await()
        assertEquals(MigrationResult.Failed(KnowledgeFailure.MigrationNotReady), migration.await())
        assertEquals(0, imports)
        assertEquals(
            KnowledgeAvailability.RecoverableFailure(
                KnowledgeFailure.WipePending,
                legacyReadOnly = false
            ),
            router.availability.value
        )
    }

    @Test
    fun inspect_returns_exact_raw_phase_under_the_same_migration_fence() = runTest {
        var raw = "FUTURE_PHASE"
        val router = router(phase = { raw })

        assertEquals("FUTURE_PHASE", router.inspectWipePhase())
        raw = WipePhase.SECRET_PENDING.stored
        assertEquals(WipePhase.SECRET_PENDING.stored, router.inspectWipePhase())
    }

    @Test
    fun transient_final_recheck_failure_can_refresh_pending_route_and_retry_without_restart() =
        runTest {
            var rawPhase = WipePhase.NONE.stored
            var probes = 0
            val pending = KnowledgeStartup.Recovery(
                KnowledgeFailure.WipePending,
                legacyReadable = false,
                legacyWriteAllowed = false
            )
            val router = router(
                probe = {
                    when (++probes) {
                        1 -> KnowledgeStartup.Legacy
                        2 -> error("transient final recheck failure")
                        else -> pending
                    }
                },
                phase = { rawPhase }
            )

            router.withExclusiveWipe {
                rawPhase = WipePhase.KNOWLEDGE_PENDING.stored
            }
            assertEquals(
                KnowledgeAvailability.RecoverableFailure(
                    KnowledgeFailure.RoomOpenFailed,
                    legacyReadOnly = false
                ),
                router.availability.value
            )
            assertEquals(WipePhase.KNOWLEDGE_PENDING.stored, router.inspectWipePhase())

            var retried = false
            router.withExclusiveWipe { counts ->
                retried = true
                assertNull(counts)
            }

            assertTrue(retried)
            assertEquals(
                KnowledgeAvailability.RecoverableFailure(
                    KnowledgeFailure.WipePending,
                    legacyReadOnly = false
                ),
                router.availability.value
            )
        }

    private fun router(
        legacy: FenceRepository = FenceRepository(KbCounts(0, 0, 0)),
        room: FenceRepository = FenceRepository(KbCounts(0, 0, 0)),
        probe: suspend () -> KnowledgeStartup = { KnowledgeStartup.Legacy },
        phase: suspend () -> String = { WipePhase.NONE.stored },
        importer: suspend () -> Unit = {}
    ): MigratingKnowledgeRepository {
        val source = Files.createTempDirectory("wipe-fence-source")
        val backup = Files.createTempDirectory("wipe-fence-backup")
        return MigratingKnowledgeRepository(
            legacy = legacy,
            room = room,
            startupProbe = KnowledgeStartupProbe { probe() },
            migrationComponents = KnowledgeMigrationComponents(
                source,
                LegacyBackupStore(backup),
                VerifiedLegacyImporter {
                    importer()
                    LegacyImportResult.Committed(it.manifest.manifestHash)
                }
            ),
            wipePhaseReader = phase
        )
    }
}

private class FenceRepository(
    private val fixedCounts: KbCounts,
    private val onSave: suspend () -> Unit = {}
) : KnowledgeRepository {
    override suspend fun notes() = emptyList<Note>()
    override suspend fun note(id: String): Note? = null
    override suspend fun saveNote(note: Note): Boolean { onSave(); return true }
    override suspend fun deleteNote(id: String) = true
    override suspend fun contacts() = emptyList<Contact>()
    override suspend fun contact(id: String): Contact? = null
    override suspend fun saveContact(contact: Contact) = true
    override suspend fun deleteContact(id: String) = true
    override suspend fun findContact(title: String, appPackage: String): Contact? = null
    override suspend fun saveOrMergeContact(title: String, appPackage: String) = "ok"
    override suspend fun appendLog(contactId: String, entries: List<LogEntry>, screenBatch: Boolean) = true
    override suspend fun recentLog(contactId: String, limit: Int) = emptyList<LogEntry>()
    override suspend fun logSize(contactId: String) = 0
    override suspend fun clearLog(contactId: String) = true
    override suspend fun counts() = fixedCounts
}

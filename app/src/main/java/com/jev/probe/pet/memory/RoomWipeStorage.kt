package com.jev.probe.pet.memory

import androidx.room.withTransaction
import com.jev.probe.core.kb.KbCounts
import com.jev.probe.pet.memory.db.AppDatabase
import com.jev.probe.pet.memory.db.entity.PetStateEntity
import com.jev.probe.pet.memory.migration.CanonicalManifest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal sealed interface RoomWipeBeginResult {
    data class Started(val counts: LocalDataCounts) : RoomWipeBeginResult
    data class PhaseMismatch(val rawPhase: String) : RoomWipeBeginResult
}

internal enum class RoomWipeFinishResult { COMPLETED, PHASE_MISMATCH }

/** Room-only half of the wipe protocol. Callers must already own the router's exclusive fence. */
internal class RoomWipeStorage(
    private val database: AppDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    suspend fun inspectPhaseRaw(): String = withContext(ioDispatcher) {
        database.petMemoryDao().readState()?.wipePhase ?: WipePhase.NONE.stored
    }

    suspend fun preview(routedKnowledgeCounts: KbCounts?): LocalDataCounts =
        withContext(ioDispatcher) {
            val knowledge = database.knowledgeDao()
            val pet = database.petMemoryDao()
            val state = pet.readState()
            LocalDataCounts(
                notes = routedKnowledgeCounts?.notes,
                contacts = routedKnowledgeCounts?.contacts,
                chatLogs = routedKnowledgeCounts?.logLines,
                memoryFacts = knowledge.memoryFactCount(),
                petRecords = pet.recordCount(),
                hadRuntimeSnapshot = state?.hasRuntimeSnapshot() ?: false
            )
        }

    suspend fun begin(
        intent: WipeIntent,
        routedKnowledgeCounts: KbCounts?
    ): RoomWipeBeginResult = withContext(ioDispatcher) {
        database.withTransaction {
            val knowledge = database.knowledgeDao()
            val pet = database.petMemoryDao()
            pet.insertSingleton(PetStateEntity())
            check(pet.stateRowCount() == 1)
            val before = checkNotNull(pet.readState())
            if (before.wipePhase != WipePhase.NONE.stored) {
                return@withTransaction RoomWipeBeginResult.PhaseMismatch(before.wipePhase)
            }
            val counts = LocalDataCounts(
                notes = routedKnowledgeCounts?.notes,
                contacts = routedKnowledgeCounts?.contacts,
                chatLogs = routedKnowledgeCounts?.logLines,
                memoryFacts = knowledge.memoryFactCount(),
                petRecords = pet.recordCount(),
                hadRuntimeSnapshot = before.hasRuntimeSnapshot()
            )

            knowledge.deleteAllChatLogs()
            knowledge.deleteAllContacts()
            knowledge.deleteAllNotes()
            knowledge.deleteAllMemoryFacts()
            pet.deleteAllRecords()
            check(pet.beginWipe(WipePhase.NONE.stored, intent.pendingPhase.stored) == 1)

            val after = checkNotNull(pet.readState())
            checkUserRowsEmpty()
            check(after.runtimeCleared())
            check(after.wipePhase == intent.pendingPhase.stored)
            check(after.knowledgeImportVersion == before.knowledgeImportVersion)
            check(after.knowledgeImportHash == before.knowledgeImportHash)
            check(after.knowledgeImportSchemaVersion == before.knowledgeImportSchemaVersion)
            RoomWipeBeginResult.Started(counts)
        }
    }

    suspend fun completeKnowledgeLayer(expected: WipePhase): RoomWipeFinishResult =
        withContext(ioDispatcher) {
            val next = when (expected) {
                WipePhase.KNOWLEDGE_PENDING -> WipePhase.NONE
                WipePhase.ALL_KNOWLEDGE_PENDING -> WipePhase.SECRET_PENDING
                else -> return@withContext RoomWipeFinishResult.PHASE_MISMATCH
            }
            database.withTransaction {
                val pet = database.petMemoryDao()
                check(pet.stateRowCount() == 1)
                val changed = pet.finalizeKnowledgeWipe(
                    expectedPhase = expected.stored,
                    nextPhase = next.stored,
                    version = EMPTY_IMPORT_VERSION,
                    hash = EMPTY_MANIFEST_HASH,
                    schemaVersion = EMPTY_IMPORT_SCHEMA_VERSION
                )
                if (changed != 1) return@withTransaction RoomWipeFinishResult.PHASE_MISMATCH
                val state = checkNotNull(pet.readState())
                checkUserRowsEmpty()
                check(state.runtimeCleared())
                check(state.wipePhase == next.stored)
                check(state.knowledgeImportVersion == EMPTY_IMPORT_VERSION)
                check(state.knowledgeImportHash == EMPTY_MANIFEST_HASH)
                check(state.knowledgeImportSchemaVersion == EMPTY_IMPORT_SCHEMA_VERSION)
                RoomWipeFinishResult.COMPLETED
            }
        }

    internal suspend fun completeSecretLayer(): Boolean = withContext(ioDispatcher) {
        database.withTransaction {
            val pet = database.petMemoryDao()
            check(pet.stateRowCount() == 1)
            if (pet.transitionWipePhase(
                    WipePhase.SECRET_PENDING.stored,
                    WipePhase.NONE.stored
                ) != 1) {
                return@withTransaction false
            }
            check(pet.readState()?.wipePhase == WipePhase.NONE.stored)
            true
        }
    }

    private suspend fun checkUserRowsEmpty() {
        val knowledge = database.knowledgeDao()
        val pet = database.petMemoryDao()
        check(knowledge.noteCount() == 0)
        check(knowledge.contactCount() == 0)
        check(knowledge.chatLogCount() == 0)
        check(knowledge.memoryFactCount() == 0)
        check(pet.recordCount() == 0)
    }

    private fun PetStateEntity.hasRuntimeSnapshot(): Boolean =
        runtimeVersion != null || runtimeStateJson != null || recentEventIdsJson != null ||
            recentActionIdsJson != null || pendingReservationsJson != null || runtimeBatchHash != null

    private fun PetStateEntity.runtimeCleared(): Boolean =
        runtimeVersion == null && runtimeStateJson == null && recentEventIdsJson == null &&
            recentActionIdsJson == null && pendingReservationsJson == null && runtimeBatchHash == null

    private companion object {
        const val EMPTY_IMPORT_VERSION = 1
        const val EMPTY_IMPORT_SCHEMA_VERSION = 1
        val EMPTY_MANIFEST_HASH: String = CanonicalManifest.build(emptyList()).manifestHash
    }
}

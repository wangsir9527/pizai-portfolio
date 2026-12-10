package com.jev.probe.pet.memory.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.jev.probe.pet.memory.db.entity.PetEventEntity
import com.jev.probe.pet.memory.db.entity.PetStateEntity

@Dao
interface PetMemoryDao {
    @Query("SELECT * FROM pet_state WHERE id = 1")
    suspend fun readState(): PetStateEntity?

    @Query("SELECT COUNT(*) FROM pet_state")
    suspend fun stateRowCount(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSingleton(row: PetStateEntity): Long

    @Query("""
        UPDATE pet_state SET
          runtimeVersion = :version,
          runtimeStateJson = :stateJson,
          recentEventIdsJson = :eventIdsJson,
          recentActionIdsJson = :actionIdsJson,
          pendingReservationsJson = :reservationsJson,
          runtimeBatchHash = :batchHash
        WHERE id = 1 AND wipePhase = :requiredPhase
    """)
    suspend fun updateRuntime(version: Long, stateJson: String, eventIdsJson: String,
        actionIdsJson: String, reservationsJson: String, batchHash: String,
        requiredPhase: String): Int

    @Query("""
        UPDATE pet_state SET
          runtimeVersion = NULL,
          runtimeStateJson = NULL,
          recentEventIdsJson = NULL,
          recentActionIdsJson = NULL,
          pendingReservationsJson = NULL,
          runtimeBatchHash = NULL,
          wipePhase = :nextPhase
        WHERE id = 1 AND wipePhase = :expectedPhase
    """)
    suspend fun beginWipe(expectedPhase: String, nextPhase: String): Int

    @Query("""
        UPDATE pet_state SET
          knowledgeImportVersion = :version,
          knowledgeImportHash = :hash,
          knowledgeImportSchemaVersion = :schemaVersion
        WHERE id = 1
    """)
    suspend fun updateKnowledgeImport(version: Int, hash: String, schemaVersion: Int): Int

    @Query("""
        UPDATE pet_state SET
          knowledgeImportVersion = :version,
          knowledgeImportHash = :hash,
          knowledgeImportSchemaVersion = :schemaVersion,
          wipePhase = :nextPhase
        WHERE id = 1 AND wipePhase = :expectedPhase
    """)
    suspend fun finalizeKnowledgeWipe(
        expectedPhase: String,
        nextPhase: String,
        version: Int,
        hash: String,
        schemaVersion: Int
    ): Int

    @Query("UPDATE pet_state SET wipePhase = :nextPhase WHERE id = 1 AND wipePhase = :expectedPhase")
    suspend fun transitionWipePhase(expectedPhase: String, nextPhase: String): Int

    @Query("SELECT * FROM pet_event WHERE recordKind = :kind AND eventOrActionId = :id")
    suspend fun readRecord(kind: String, id: String): PetEventEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertRecord(record: PetEventEntity)

    @Query("SELECT * FROM pet_event ORDER BY recordKind, eventOrActionId")
    suspend fun records(): List<PetEventEntity>

    @Query("SELECT COUNT(*) FROM pet_event")
    suspend fun recordCount(): Int

    @Query("DELETE FROM pet_event")
    suspend fun deleteAllRecords(): Int
}

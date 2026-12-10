package com.jev.probe.pet.memory.db.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "pet_state")
data class PetStateEntity(
    @PrimaryKey val id: Int = SINGLETON_ID,
    val runtimeVersion: Long? = null,
    val runtimeStateJson: String? = null,
    val recentEventIdsJson: String? = null,
    val recentActionIdsJson: String? = null,
    val pendingReservationsJson: String? = null,
    val runtimeBatchHash: String? = null,
    val knowledgeImportVersion: Int? = null,
    val knowledgeImportHash: String? = null,
    val knowledgeImportSchemaVersion: Int? = null,
    val wipePhase: String = "NONE"
) {
    companion object { const val SINGLETON_ID = 1 }
}

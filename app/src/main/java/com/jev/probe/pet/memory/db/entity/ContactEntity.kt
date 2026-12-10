package com.jev.probe.pet.memory.db.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "contact", indices = [Index("sortOrdinal", unique = true)])
data class ContactEntity(
    @PrimaryKey val id: String,
    val name: String,
    val aliasesJson: String,
    val appsJson: String,
    val relationship: String,
    val notes: String,
    val autoSummary: String,
    val lastScreenKeysJson: String,
    val updatedAt: Long,
    val sortOrdinal: Int
)

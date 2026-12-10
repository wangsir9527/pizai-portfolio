package com.jev.probe.pet.memory.db.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "knowledge_note", indices = [Index("sortOrdinal", unique = true)])
data class KnowledgeNoteEntity(
    @PrimaryKey val id: String,
    val title: String,
    val content: String,
    val tagsJson: String,
    val alwaysOn: Boolean,
    val enabled: Boolean,
    val updatedAt: Long,
    val sortOrdinal: Int
)

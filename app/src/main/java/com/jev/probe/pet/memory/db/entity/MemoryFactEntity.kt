package com.jev.probe.pet.memory.db.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "memory_fact", indices = [Index("kind")])
data class MemoryFactEntity(
    @PrimaryKey val id: String,
    val kind: String,
    val summary: String,
    val createdAt: Long,
    val updatedAt: Long
)

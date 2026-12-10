package com.jev.probe.pet.memory.db.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "chat_log",
    foreignKeys = [ForeignKey(
        entity = ContactEntity::class,
        parentColumns = ["id"],
        childColumns = ["contactId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index("contactId"), Index(value = ["contactId", "sequence"], unique = true)]
)
data class ChatLogEntity(
    @PrimaryKey val id: String,
    val contactId: String,
    val sequence: Int,
    val side: String,
    val text: String,
    val ts: Long,
    val app: String
)

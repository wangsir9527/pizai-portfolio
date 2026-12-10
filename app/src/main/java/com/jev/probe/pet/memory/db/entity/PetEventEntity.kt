package com.jev.probe.pet.memory.db.entity

import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "pet_event",
    primaryKeys = ["recordKind", "eventOrActionId"],
    indices = [Index("occurredAt")]
)
data class PetEventEntity(
    val recordKind: String,
    val eventOrActionId: String,
    val eventType: String?,
    val actionType: String?,
    val result: String?,
    val failureReason: String?,
    val occurredAt: String?,
    val opaqueSourceId: String?,
    val safePayloadJson: String
)

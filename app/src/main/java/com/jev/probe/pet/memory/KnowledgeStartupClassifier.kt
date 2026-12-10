package com.jev.probe.pet.memory

import com.jev.probe.pet.memory.db.entity.PetStateEntity

internal sealed interface KnowledgeMarkerClassification {
    data object Unstarted : KnowledgeMarkerClassification
    data class Completed(val manifestHash: String, val schemaVersion: Int) : KnowledgeMarkerClassification
    data object Invalid : KnowledgeMarkerClassification
    data object WipePending : KnowledgeMarkerClassification
}

internal object KnowledgeStartupClassifier {
    fun classify(
        state: PetStateEntity?,
        actualSchemaVersion: Int
    ): KnowledgeMarkerClassification {
        if (state != null && state.wipePhase != WipePhase.NONE.stored) {
            return KnowledgeMarkerClassification.WipePending
        }
        val marker = state ?: return KnowledgeMarkerClassification.Unstarted
        val values = listOf(
            marker.knowledgeImportVersion,
            marker.knowledgeImportHash,
            marker.knowledgeImportSchemaVersion
        )
        if (values.all { it == null }) return KnowledgeMarkerClassification.Unstarted
        val hash = marker.knowledgeImportHash
        return if (
            marker.knowledgeImportVersion == IMPORT_VERSION &&
            hash != null && HASH.matches(hash) &&
            marker.knowledgeImportSchemaVersion == SCHEMA_VERSION &&
            actualSchemaVersion == SCHEMA_VERSION
        ) {
            KnowledgeMarkerClassification.Completed(hash, SCHEMA_VERSION)
        } else KnowledgeMarkerClassification.Invalid
    }

    private const val IMPORT_VERSION = 1
    private const val SCHEMA_VERSION = 1
    private val HASH = Regex("[0-9a-f]{64}")
}

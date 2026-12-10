package com.jev.probe.pet.memory

internal enum class WipePhase(val stored: String) {
    NONE("NONE"),
    KNOWLEDGE_PENDING("KNOWLEDGE_PENDING"),
    ALL_KNOWLEDGE_PENDING("ALL_KNOWLEDGE_PENDING"),
    SECRET_PENDING("SECRET_PENDING")
}

internal object WipePhaseCodec {
    fun decode(raw: String): WipePhase? = WipePhase.entries.firstOrNull { it.stored == raw }
}

internal enum class WipeIntent(internal val pendingPhase: WipePhase) {
    KNOWLEDGE_AND_HISTORY(WipePhase.KNOWLEDGE_PENDING),
    ALL_LOCAL_DATA(WipePhase.ALL_KNOWLEDGE_PENDING)
}

internal data class LocalDataCounts(
    val notes: Int?,
    val contacts: Int?,
    val chatLogs: Int?,
    val memoryFacts: Int?,
    val petRecords: Int?,
    val hadRuntimeSnapshot: Boolean?
)

internal sealed interface WipePreview {
    data class Ready(val counts: LocalDataCounts) : WipePreview
    data object PendingRecovery : WipePreview
}

internal enum class CaptureRecovery { NOT_RUNNING, RESTARTED, RESTART_FAILED, LEFT_STOPPED }

internal enum class WipeFailure {
    RUNTIME_STOP_FAILED,
    STORAGE_UNAVAILABLE,
    LEGACY_DELETE_FAILED,
    BACKUP_DELETE_FAILED,
    DATABASE_VALIDATION_DELETE_FAILED,
    MODEL_SNAPSHOT_FAILED,
    SETTINGS_FAILED,
    KEYSTORE_FAILED,
    UNKNOWN_PHASE
}

internal sealed interface WipeResult {
    data object NoPendingWipe : WipeResult
    data class Completed(
        val intent: WipeIntent,
        val cleared: LocalDataCounts?,
        val capture: CaptureRecovery
    ) : WipeResult
    data class Incomplete(val intent: WipeIntent?, val reason: WipeFailure) : WipeResult
}

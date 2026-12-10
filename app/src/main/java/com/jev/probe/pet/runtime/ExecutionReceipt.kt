package com.jev.probe.pet.runtime

import com.jev.probe.pet.core.ActionRequestId
import com.jev.probe.pet.core.ActionType

enum class ReceiptFailureReason { DENIED_PERMISSION, CONFIRMATION_REQUIRED, SENSITIVE_SCENE,
    USER_FEEDBACK, BUDGET_EXHAUSTED, COOLDOWN, STALE_CONTEXT, DUPLICATE, BACKPRESSURE,
    STORAGE_DEGRADED, DISPATCH_ERROR, INVALID_EVIDENCE, CANCELLED }
enum class ReceiptSurface { PET, BUBBLE, OVERLAY, REPLY_PANEL, CONFIRMATION }

sealed interface ExecutionReceipt {
    val actionId: ActionRequestId
    val actionType: ActionType
    data class Succeeded(
        override val actionId: ActionRequestId,
        override val actionType: ActionType,
        /** Dispatcher evidence is transient and is never serialized. */
        val evidence: Map<String, String> = emptyMap(),
        val surface: ReceiptSurface? = null,
        val count: Int = 0
    ) : ExecutionReceipt
    data class Failed(override val actionId: ActionRequestId, override val actionType: ActionType,
        val reason: ReceiptFailureReason, val retryable: Boolean = false) : ExecutionReceipt
}

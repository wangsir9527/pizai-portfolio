package com.jev.probe.pet.runtime

import com.jev.probe.pet.core.ActionRequest
import com.jev.probe.pet.core.RuntimeContextKey

sealed interface ApprovedDispatch {
    val request: ActionRequest
    val expected: RuntimeContextKey?
    val gateRevision: Long
    fun isStillCurrent(): Boolean
}

/** UI dispatcher must be idempotent by ActionRequestId and check isStillCurrent before a side effect. */
fun interface PetActionDispatcher {
    suspend fun dispatch(approved: ApprovedDispatch): ExecutionReceipt
}

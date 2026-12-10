package com.jev.probe.pet.consumer

import com.jev.probe.pet.runtime.ApprovedDispatch
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovedDispatchContractTest {
    @Test fun `consumer cannot implement an unsealed dispatch capability`() {
        assertTrue(ApprovedDispatch::class.java.isSealed)
    }
}

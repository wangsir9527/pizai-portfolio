package com.jev.probe.pet.probe

import android.content.BroadcastReceiver
import com.jev.probe.probe.AccessibilityProbeService
import org.junit.Assert.assertFalse
import org.junit.Test

class ProbeEntrySecurityTest {
    @Test fun no_broadcast_receiver_can_start_capture_from_another_app() {
        assertFalse(AccessibilityProbeService::class.java.declaredFields.any {
            BroadcastReceiver::class.java.isAssignableFrom(it.type)
        })
    }
}

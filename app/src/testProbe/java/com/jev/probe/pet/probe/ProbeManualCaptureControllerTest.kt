package com.jev.probe.pet.probe

import com.jev.probe.probe.ProbeManualCaptureController
import com.jev.probe.probe.TargetKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProbeManualCaptureControllerTest {
    @Test fun ui_request_waits_for_user_to_switch_to_target_and_rejects_second_request() {
        var scheduled: (() -> Unit)? = null
        var delay = 0L
        var captures = 0
        var complete: (() -> Unit)? = null
        val controller = ProbeManualCaptureController(
            schedule = { ms, task -> delay = ms; scheduled = task },
            capture = { _, done -> captures++; complete = done }
        )
        assertTrue(controller.request(TargetKind.WECHAT_CHAT))
        assertEquals(8_000L, delay)
        assertEquals(0, captures)
        assertFalse(controller.request(TargetKind.SYSTEM_SETTINGS))
        scheduled!!.invoke()
        assertEquals(1, captures)
        complete!!.invoke()
        assertTrue(controller.request(TargetKind.SYSTEM_SETTINGS))
    }
}

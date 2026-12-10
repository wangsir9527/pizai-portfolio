package com.jev.probe.pet.overlay

import org.junit.Assert.assertEquals
import org.junit.Test

class OverlayBoundsWatcherTest {
    @Test fun only_changed_available_bounds_reclamp_and_close_stops_late_signals() {
        var area = AvailableBounds(0, 24, 1080, 2200)
        var reflows = 0
        val watcher = OverlayBoundsWatcher(AvailableBoundsProvider { area }) { reflows++ }
        watcher.prime()
        watcher.signal()
        assertEquals(0, reflows)
        area = AvailableBounds(0, 24, 1080, 1200) // keyboard / visible-area change
        watcher.signal()
        watcher.signal() // updateViewLayout may itself cause a global-layout callback
        assertEquals(1, reflows)
        area = AvailableBounds(0, 24, 700, 400) // rotation / new insets
        watcher.signal()
        assertEquals(2, reflows)
        watcher.close()
        area = AvailableBounds(0, 0, 700, 360)
        watcher.signal()
        assertEquals(2, reflows)
    }
}

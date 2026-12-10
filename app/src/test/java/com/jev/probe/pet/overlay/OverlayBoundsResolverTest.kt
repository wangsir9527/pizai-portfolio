package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.PresenceMode
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayBoundsResolverTest {
    private val resolver = OverlayBoundsResolver(8, 40, 0.9375f)

    @Test fun active_snap_threshold_is_inclusive_and_middle_stays_put() {
        val area = AvailableBounds(0, 24, 400, 800)
        for ((raw, expected) in listOf(48 to 8, 49 to 49, 200 to 200,
            288 to 328, 287 to 287, -100 to 8, 500 to 328)) {
            assertEquals("raw=$raw", expected,
                resolver.snapAfterDrag(raw, 300, 64, PresenceMode.ACTIVE, area).x)
        }
    }

    @Test fun expanded_peek_keeps_its_edge() {
        val area = AvailableBounds(0, 24, 400, 800)
        val r = OverlayBoundsResolver(8, 40, 1f)
        assertEquals(8, r.resolveExpanded(r.footAnchor(-24, 300, 64), 64, area).x)
        assertEquals(328, r.resolveExpanded(r.footAnchor(360, 300, 64), 64, area).x)
    }

    @Test fun drag_clamps_without_snapping() {
        val area = AvailableBounds(0, 24, 400, 800)
        val r = OverlayBoundsResolver(8, 40, 1f)
        assertEquals(200, r.clampDuringDrag(200, 300, 64, area).x)
        assertEquals(-24, r.clampDuringDrag(-100, -100, 64, area).x)
        assertEquals(32, r.clampDuringDrag(-100, -100, 64, area).y)
        assertEquals(360, r.clampDuringDrag(500, 900, 64, area).x)
        assertEquals(728, r.clampDuringDrag(500, 900, 64, area).y)
    }

    @Test fun density_scales_threshold_once() {
        for (scale in 1..3) {
            val r = OverlayBoundsResolver(8 * scale, 40 * scale, 1f, 48 * scale)
            val area = AvailableBounds(0, 24 * scale, 400 * scale, 800 * scale)
            assertEquals(8 * scale, r.snapAfterDrag(48 * scale, 300 * scale,
                64 * scale, PresenceMode.ACTIVE, area).x)
            assertEquals(49 * scale, r.snapAfterDrag(49 * scale, 300 * scale,
                64 * scale, PresenceMode.ACTIVE, area).x)
        }
    }

    @Test fun narrow_area_and_midpoint_choose_deterministically() {
        val area = AvailableBounds(10, 20, 58, 90)
        val r = OverlayBoundsResolver(8, 40, 1f)
        val dragged = r.clampDuringDrag(1000, 1000, 64, area)
        assertTrue(dragged.anchor.x in 10..58)
        assertTrue(dragged.anchor.y in 20..90)
        val midpoint = r.snapAfterDrag(2, 30, 64, PresenceMode.LOW_DISTURBANCE, area)
        assertEquals(-14, midpoint.x)
        assertEquals(18, r.resolveExpanded(midpoint.anchor, 64, area).x)
    }

    @Test fun low_disturbance_peeks_exactly_40_px_on_nearest_safe_edge() {
        val bounds = AvailableBounds(0, 24, 1080, 2200)
        val right = resolver.resolve(PetAnchor(1050, 500), 64, PresenceMode.LOW_DISTURBANCE, bounds)
        assertEquals(1040, right.x)
        assertEquals(40, bounds.right - right.x)
        val left = resolver.resolve(PetAnchor(20, 500), 64, PresenceMode.LOW_DISTURBANCE, bounds)
        assertEquals(-24, left.x)
        assertEquals(40, left.x + left.width - bounds.left)
    }

    @Test fun active_mode_reclamps_foot_above_keyboard_and_after_rotation() {
        val portrait = resolver.resolve(PetAnchor(1070, 1800), 64, PresenceMode.ACTIVE,
            AvailableBounds(0, 50, 1080, 1200))
        assertEquals(1008, portrait.x)
        assertEquals(1128, portrait.y)
        assertEquals(portrait.y + 60, portrait.anchor.y)
        val landscape = resolver.resolve(portrait.anchor, 64, PresenceMode.ACTIVE,
            AvailableBounds(0, 24, 700, 400))
        assertTrue(landscape.x >= 8 && landscape.x + 64 <= 692)
        assertTrue(landscape.y >= 32 && landscape.y + 64 <= 392)
    }

    @Test fun drag_end_snaps_left_or_right_and_saves_actual_foot_anchor() {
        val bounds = AvailableBounds(10, 30, 1010, 2030)
        val left = resolver.snapAfterDrag(50, 400, 64, PresenceMode.LOW_DISTURBANCE, bounds)
        val right = resolver.snapAfterDrag(800, 500, 64, PresenceMode.LOW_DISTURBANCE, bounds)
        assertEquals(-14, left.x)
        assertEquals(970, right.x)
        assertEquals(left.y + 60, left.anchor.y)
        assertEquals(right.y + 60, right.anchor.y)
    }

    @Test fun dp_size_and_peek_scale_once_across_densities() {
        for (density in listOf(1f, 2f, 3f)) {
            val size = (64 * density).roundToInt()
            val peek = (40 * density).roundToInt()
            val scaled = OverlayBoundsResolver((8 * density).roundToInt(), peek, 0.9375f)
            val bounds = AvailableBounds(0, 0, (1080 * density).roundToInt(), (2200 * density).roundToInt())
            val result = scaled.resolve(PetAnchor(bounds.right, bounds.bottom / 2), size,
                PresenceMode.LOW_DISTURBANCE, bounds)
            assertEquals(peek, bounds.right - result.x)
            assertEquals(size, result.width)
        }
    }

    @Test fun content_placement_is_clamped_to_safe_bounds_after_ime_change() {
        val bounds = AvailableBounds(0, 50, 1080, 1000)
        val pet = resolver.resolve(PetAnchor(1050, 980), 64, PresenceMode.ACTIVE, bounds)
        val content = resolver.placeContent(pet, 316, 400, bounds)
        assertTrue(content.x >= bounds.left + 8)
        assertTrue(content.x + content.width <= bounds.right - 8)
        assertTrue(content.y >= bounds.top + 8)
        assertTrue(content.y + content.height <= bounds.bottom - 8)
    }

    @Test fun extremely_narrow_area_keeps_foot_within_available_bounds() {
        val bounds = AvailableBounds(10, 20, 58, 90)
        val placed = resolver.resolve(PetAnchor(400, 400), 64, PresenceMode.ACTIVE, bounds)
        assertTrue(placed.anchor.x in bounds.left..bounds.right)
        assertTrue(placed.anchor.y in bounds.top..bounds.bottom)
    }

    @Test fun cropped_sprite_foot_anchor_is_shared_by_drag_and_resolve() {
        val cropped = OverlayBoundsResolver(8, 40, SpriteEnvelope.footYRatio)
        val rawFoot = cropped.footAnchor(200, 300, 64)
        assertEquals(PetAnchor(232, 364), rawFoot)
        val snapped = cropped.snapAfterDrag(200, 300, 64, PresenceMode.ACTIVE,
            AvailableBounds(0, 0, 1080, 2200))
        assertEquals(rawFoot, snapped.anchor)
        assertEquals(PetAnchor(132, 260), AppSettingsPetPositionStore.migrateLegacy(100, 200, 64))
    }
}

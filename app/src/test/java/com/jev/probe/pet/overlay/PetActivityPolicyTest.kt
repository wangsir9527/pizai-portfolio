package com.jev.probe.pet.overlay

import com.jev.probe.pet.core.PresenceMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PetActivityPolicyTest {
    @Test fun defaultChatInputReserveDoesNotOverflowForExtremeSpriteSize() {
        val size = 700_000_000
        val p = WindowPlacement(8, 1_000_000_000, size, size,
            PetAnchor(350_000_008, 1_700_000_000))
        assertNull(PetActivityPolicy.route(home.copy(scene = PetScene.CHAT), p,
            AvailableBounds(0, 0, 2_000_000_000, 2_000_000_000), size, 8, 0f))
    }
    private val area = AvailableBounds(0, 24, 400, 800)
    private val home = PetActivityContext(PetScene.HOME, PetInputState.CLEAR,
        PresenceMode.ACTIVE, false, false, true, true)
    private fun placement(x: Int = 328, y: Int = 700, size: Int = 64) =
        WindowPlacement(x, y, size, size, PetAnchor(x + size / 2, y + size))

    // Catches a missing context gate or accidentally enabling a denied scene/mode.
    @Test fun deniedContextsNeverCreateRoutes() {
        val denied = listOf(
            home.copy(scene = PetScene.OTHER), home.copy(scene = PetScene.UNKNOWN),
            home.copy(scene = PetScene.SENSITIVE), home.copy(input = PetInputState.UNKNOWN),
            home.copy(input = PetInputState.BLOCKED), home.copy(fixedPosition = true),
            home.copy(interactive = true), home.copy(unlocked = false),
            home.copy(permitted = false),
            home.copy(scene = PetScene.CHAT, mode = PresenceMode.LOW_DISTURBANCE))
        for (context in denied) {
            assertNull("context=$context", PetActivityPolicy.route(
                context, placement(), area, 64, 8, 0.5f))
        }
    }

    // Catches an empty policy or a route that attempts to reposition vertically.
    @Test fun homeCreatesShortHorizontalRoutesInBothModes() {
        for (mode in PresenceMode.entries) {
            val route = PetActivityPolicy.route(home.copy(mode = mode),
                placement(), area, 64, 8, 0.5f)
            assertNotNull("mode=$mode", route)
            route!!
            assertEquals(700, route.target.y)
            assertTrue(route.target.x in 264..327)
            assertEquals(AmbientPose.WALK_LEFT, route.pose)
            assertTrue(route.durationMs in 2_000L..6_000L)
        }
    }

    // Catches zero or out-of-budget waits and an accidental mode inversion.
    @Test fun waitingBudgetsMatchBothModes() {
        assertEquals(60_000L, PetActivityPolicy.nextDelayMs(PresenceMode.LOW_DISTURBANCE, 0f))
        assertEquals(20_000L, PetActivityPolicy.nextDelayMs(PresenceMode.ACTIVE, 0f))
        assertTrue(PetActivityPolicy.nextDelayMs(PresenceMode.LOW_DISTURBANCE, 0.999f)
            in 60_000L..120_000L)
        assertTrue(PetActivityPolicy.nextDelayMs(PresenceMode.ACTIVE, 0.999f)
            in 20_000L..45_000L)
        assertTrue(PetActivityPolicy.nextDelayMs(PresenceMode.LOW_DISTURBANCE, 0.99999994f)
            in 119_000L..120_000L)
        assertTrue(PetActivityPolicy.nextDelayMs(PresenceMode.ACTIVE, 0.99999994f)
            in 44_000L..45_000L)
    }

    // Catches moving a pet down through the screen body to reach a safe destination.
    @Test fun unsafeHomeSourceDoesNotMoveIntoTheBelt() {
        assertNull(PetActivityPolicy.route(home, placement(y = 300), area, 64, 8, 0.5f))
        assertNull(PetActivityPolicy.route(home.copy(mode = PresenceMode.LOW_DISTURBANCE),
            placement(x = 360), area, 64, 8, 0.5f))
    }

    // Catches permitting the chat body, crossing sides, or ignoring the input reserve.
    @Test fun activeChatStaysInItsOriginalScreenEdgeBand() {
        val chat = home.copy(scene = PetScene.CHAT)
        for (random in listOf(0f, 0.25f, 0.5f, 0.99999994f)) {
            for (x in listOf(8, 32, 304, 328)) {
                val route = PetActivityPolicy.route(chat, placement(x, 400),
                    area, 64, 8, random)!!
                val band = if (x <= 32) 8..32 else 304..328
                assertTrue("source=$x target=${route.target}", route.target.x in band)
                assertEquals(400, route.target.y)
                assertTrue(route.target.x != x)
                assertEquals(if (route.target.x < x) AmbientPose.WALK_LEFT
                    else AmbientPose.WALK_RIGHT, route.pose)
                // Every intermediate point lies in the same convex safe interval.
                for (step in 0..10) {
                    val intermediateX = x + (route.target.x - x) * step / 10
                    assertTrue(intermediateX in band)
                }
            }
        }
        assertNull(PetActivityPolicy.route(chat, placement(33, 400), area, 64, 8, 0.5f))
        assertNull(PetActivityPolicy.route(chat, placement(303, 400), area, 64, 8, 0.5f))
        assertNull(PetActivityPolicy.route(chat, placement(200, 400), area, 64, 8, 0.5f))
    }

    // Catches inclusive boundary errors and unsafe source-to-endpoint adjustments.
    @Test fun homeFootAndWindowBoundariesAreInclusive() {
        assertNotNull(PetActivityPolicy.route(home, placement(y = 348), area, 64, 8, 0f))
        assertNull(PetActivityPolicy.route(home, placement(y = 347), area, 64, 8, 0f))
        assertNotNull(PetActivityPolicy.route(home, placement(y = 728), area, 64, 8, 0f))
        assertNull(PetActivityPolicy.route(home, placement(y = 729), area, 64, 8, 0f))
        assertNull(PetActivityPolicy.route(home, placement(x = 7), area, 64, 8, 0f))
        assertNull(PetActivityPolicy.route(home, placement(x = 329), area, 64, 8, 0f))
    }

    // Catches letting the pet touch the chat input area or escape the top inset.
    @Test fun chatExcludesTheBottomInputReserveAndTopInset() {
        val chat = home.copy(scene = PetScene.CHAT)
        assertNotNull(PetActivityPolicy.route(chat, placement(y = 624), area, 64, 8, 0f))
        assertNull(PetActivityPolicy.route(chat, placement(y = 625), area, 64, 8, 0f))
        assertNotNull(PetActivityPolicy.route(chat, placement(y = 32), area, 64, 8, 0f))
        assertNull(PetActivityPolicy.route(chat, placement(y = 31), area, 64, 8, 0f))
    }

    // Catches hard-coded origins or treating dp budgets as unscaled pixels.
    @Test fun translatedHighDensityChatUsesTheSuppliedPixelBudgets() {
        val shifted = AvailableBounds(100, 200, 1300, 2600)
        val chat = home.copy(scene = PetScene.CHAT)
        for (x in listOf(124, 196, 1012, 1084)) {
            val route = PetActivityPolicy.route(chat, placement(x, 2000, 192),
                shifted, 192, 24, 0.999f, edgeTravelPx = 96, inputReservePx = 336)!!
            assertTrue(route.target.x in if (x <= 196) 124..196 else 1012..1084)
            assertEquals(2000, route.target.y)
        }
        assertNotNull(PetActivityPolicy.route(chat, placement(1084, 2072, 192),
            shifted, 192, 24, 0f, 96, 336))
        assertNull(PetActivityPolicy.route(chat, placement(1084, 2073, 192),
            shifted, 192, 24, 0f, 96, 336))
    }

    // Catches lost screen offsets when selecting the desktop lower half.
    @Test fun translatedHomeUsesTheAvailableAreaLowerHalf() {
        val shifted = AvailableBounds(100, 200, 500, 1000)
        assertNotNull(PetActivityPolicy.route(home, placement(428, 536), shifted, 64, 8, 0f))
        assertNull(PetActivityPolicy.route(home, placement(428, 535), shifted, 64, 8, 0f))
    }

    // Catches random clamping or NaN conversion silently creating an unsafe route.
    @Test fun malformedRandomIsRejected() {
        for (random in listOf(-0.01f, 1f, Float.NaN, Float.POSITIVE_INFINITY,
            Float.NEGATIVE_INFINITY)) {
            assertNull(PetActivityPolicy.route(home, placement(), area, 64, 8, random))
            for (mode in PresenceMode.entries) {
                var rejected = false
                try { PetActivityPolicy.nextDelayMs(mode, random) }
                catch (_: IllegalArgumentException) { rejected = true }
                assertTrue("mode=$mode random=$random", rejected)
            }
        }
    }

    // Catches zero distance, missing geometry validation and inverted safe rectangles.
    @Test fun invalidOrInsufficientGeometryNeverCreatesRoute() {
        for ((size, margin, edge, reserve) in listOf(
            listOf(0, 8, 32, 112), listOf(-1, 8, 32, 112),
            listOf(64, -1, 32, 112), listOf(64, 8, -1, 112),
            listOf(64, 8, 32, -1), listOf(64, Int.MAX_VALUE, 32, 112))) {
            assertNull(PetActivityPolicy.route(home, placement(), area,
                size, margin, 0f, edge, reserve))
        }
        assertNull(PetActivityPolicy.route(home, placement().copy(width = 63), area, 64, 8, 0f))
        assertNull(PetActivityPolicy.route(home, placement().copy(height = 63), area, 64, 8, 0f))
        assertNull(PetActivityPolicy.route(home, placement().copy(anchor = PetAnchor(0, 0)),
            area, 64, 8, 0f))
        assertNull(PetActivityPolicy.route(home, placement(8, 700),
            AvailableBounds(0, 24, 80, 800), 64, 8, 0f))
        assertNull(PetActivityPolicy.route(home, placement(8, 32),
            AvailableBounds(0, 24, 400, 90), 64, 8, 0f))
        val chat = home.copy(scene = PetScene.CHAT)
        assertNull(PetActivityPolicy.route(chat, placement(8, 400), area, 64, 8, 0f, 8))
        assertNull(PetActivityPolicy.route(chat, placement(8, 400), area, 64, 8, 0f, 0))
        assertNull(PetActivityPolicy.route(chat, placement(8, 32), area, 64, 8, 0f, 32, 720))
        assertNull(PetActivityPolicy.route(chat, placement(8, 400),
            AvailableBounds(0, 24, 120, 800), 64, 8, 0f))
    }

    // Catches zero movement from the random minimum and routes longer than one sprite.
    @Test fun randomExtremesCreateNonzeroShortHomeRoutesAndBoundedDurations() {
        for (random in listOf(0f, 0.99999994f)) {
            for (x in listOf(8, 200, 328)) {
                val route = PetActivityPolicy.route(home, placement(x), area, 64, 8, random)!!
                assertEquals(700, route.target.y)
                assertTrue(kotlin.math.abs(route.target.x - x) in 1..64)
                assertTrue(route.target.x in 8..328)
                assertTrue(route.durationMs in 2_000L..6_000L)
            }
        }
    }

    // Catches Int overflow in bounds or route coordinate arithmetic.
    @Test fun largeCoordinatesRemainSafeWithoutIntegerOverflow() {
        val shifted = AvailableBounds(Int.MAX_VALUE - 400, Int.MAX_VALUE - 800,
            Int.MAX_VALUE, Int.MAX_VALUE)
        val p = placement(Int.MAX_VALUE - 72, Int.MAX_VALUE - 100)
        val route = PetActivityPolicy.route(home, p, shifted, 64, 8, 0.5f)!!
        assertTrue(route.target.x in (Int.MAX_VALUE - 392)..(Int.MAX_VALUE - 72))
        assertEquals(Int.MAX_VALUE - 100, route.target.y)
        assertNull(PetActivityPolicy.route(home, placement(Int.MAX_VALUE - 10),
            shifted, 64, 8, 0.5f))
    }
}

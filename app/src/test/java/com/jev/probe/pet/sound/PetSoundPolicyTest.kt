package com.jev.probe.pet.sound

import org.junit.Assert.assertEquals
import org.junit.Test

class PetSoundPolicyTest {
    private val day = "2026-10-10"
    private val now = 10_000_000L
    private val enabled = PetSoundSettings(interaction = true, proactive = true)
    private val safe = PetSoundEnvironment(true, true, true, true, false,
        true, true, true, true, true, true, proactiveAllowed = true)
    private val interaction = PetSoundRequest("touch-1", PetSoundId.AFFECTION, PetSoundTrigger.INTERACTION)
    private val proactive = PetSoundRequest("active-1", PetSoundId.GREETING, PetSoundTrigger.PROACTIVE)
    private val preview = PetSoundRequest("preview-1", PetSoundId.PROTEST, PetSoundTrigger.PREVIEW)

    private fun decide(request: PetSoundRequest = interaction,
        settings: PetSoundSettings = enabled, environment: PetSoundEnvironment = safe,
        budget: PetSoundBudget = PetSoundBudget(), epochMs: Long = now, date: String = day
    ) = PetSoundPolicy.decide(settings, environment, budget, request, epochMs, date)

    @Test fun defaultSettingsDisableInteractionAndProactive() {
        assertEquals(PetSoundResult.DISABLED, decide(settings = PetSoundSettings()))
        assertEquals(PetSoundResult.DISABLED, decide(proactive, settings = PetSoundSettings()))
    }

    @Test fun triggerSwitchesAreIndependent() {
        assertEquals(PetSoundResult.STARTED, decide(settings = PetSoundSettings(interaction = true)))
        assertEquals(PetSoundResult.DISABLED, decide(proactive, settings = PetSoundSettings(interaction = true)))
        assertEquals(PetSoundResult.STARTED, decide(proactive, settings = PetSoundSettings(proactive = true)))
        assertEquals(PetSoundResult.DISABLED, decide(settings = PetSoundSettings(proactive = true)))
    }

    @Test fun previewBypassesOnlyTriggerSwitches() {
        assertEquals(PetSoundResult.STARTED, decide(preview, settings = PetSoundSettings(),
            environment = safe.copy(activeMode = false, home = false)))
    }

    @Test fun previewDoesNotBypassUnknownSystemState() {
        val environment = PetSoundEnvironment(false, true, true, true, false,
            true, true, true, true, true, true)
        assertEquals(PetSoundResult.SUPPRESSED, PetSoundPolicy.decide(
            PetSoundSettings(), environment, PetSoundBudget(),
            PetSoundRequest("preview-1", PetSoundId.GREETING, PetSoundTrigger.PREVIEW),
            100_000L, "2026-10-10"))
    }

    @Test fun everyTriggerRespectsMuteAndZeroVolume() {
        for (request in listOf(interaction, proactive, preview)) {
            assertEquals(request.trigger.name, PetSoundResult.DISABLED,
                decide(request, settings = enabled.copy(muted = true)))
            assertEquals(request.trigger.name, PetSoundResult.DISABLED,
                decide(request, settings = enabled.copy(volumePercent = 0)))
        }
    }

    @Test fun outOfRangeVolumeIsRejectedForEveryTrigger() {
        for (volume in listOf(-1, Int.MIN_VALUE, 101, Int.MAX_VALUE)) {
            for (request in listOf(interaction, proactive, preview)) {
                assertEquals("$volume / ${request.trigger}", PetSoundResult.DISABLED,
                    decide(request, settings = enabled.copy(volumePercent = volume)))
            }
        }
    }

    @Test fun validPositiveVolumeAllowsAdmission() {
        for (volume in listOf(1, 20, 100)) {
            assertEquals(PetSoundResult.STARTED, decide(settings = enabled.copy(volumePercent = volume)))
        }
    }

    @Test fun allSystemRestrictionsSuppressEveryTrigger() {
        val restrictions = listOf(
            "unknown" to safe.copy(known = false),
            "silent or vibrate" to safe.copy(ringerNormal = false),
            "dnd" to safe.copy(dndAllowsAll = false),
            "communication" to safe.copy(audioModeNormal = false),
            "external media" to safe.copy(externalMediaActive = true),
            "inaudible stream" to safe.copy(streamAudible = false),
            "locked" to safe.copy(unlocked = false),
            "hidden" to safe.copy(visible = false),
            "permission revoked" to safe.copy(permitted = false)
        )
        for ((name, environment) in restrictions) {
            for (request in listOf(interaction, proactive, preview)) {
                assertEquals("$name / ${request.trigger}", PetSoundResult.SUPPRESSED,
                    decide(request, environment = environment))
            }
        }
    }

    @Test fun proactiveRequiresBothActiveModeAndHome() {
        for (environment in listOf(safe.copy(activeMode = false), safe.copy(home = false),
            safe.copy(activeMode = false, home = false))) {
            assertEquals(PetSoundResult.SUPPRESSED, decide(proactive, environment = environment))
            assertEquals(PetSoundResult.STARTED, decide(interaction, environment = environment))
            assertEquals(PetSoundResult.STARTED, decide(preview, environment = environment))
        }
    }

    @Test fun interactionAndPreviewShareFiveSecondBoundary() {
        val budget = PetSoundBudget(day, lastInteractionEpochMs = now)
        for (request in listOf(interaction, preview)) {
            assertEquals(PetSoundResult.COOLDOWN, decide(request, budget = budget, epochMs = now + 4_999))
            assertEquals(PetSoundResult.STARTED, decide(request, budget = budget, epochMs = now + 5_000))
        }
    }

    @Test fun previewReservationAlsoThrottlesInteraction() {
        val reserved = PetSoundPolicy.reserve(PetSoundBudget(), preview, now, day)
        assertEquals(PetSoundBudget(day, 0, 0, now), reserved)
        assertEquals(PetSoundResult.COOLDOWN, decide(budget = reserved, epochMs = now + 4_999))
        assertEquals(PetSoundResult.STARTED, decide(budget = reserved, epochMs = now + 5_000))
    }

    @Test fun proactiveThirtyMinuteBoundary() {
        val budget = PetSoundBudget(day, 1, now)
        assertEquals(PetSoundResult.COOLDOWN, decide(proactive, budget = budget, epochMs = now + 1_799_000))
        assertEquals(PetSoundResult.COOLDOWN, decide(proactive, budget = budget, epochMs = now + 1_799_999))
        assertEquals(PetSoundResult.STARTED, decide(proactive, budget = budget, epochMs = now + 1_800_000))
    }

    @Test fun thirdProactiveReservationExhaustsDailyBudget() {
        var budget = PetSoundBudget()
        for (index in 0..2) {
            val time = now + index * 1_800_000L
            assertEquals(PetSoundResult.STARTED, decide(proactive, budget = budget, epochMs = time))
            budget = PetSoundPolicy.reserve(budget, proactive, time, day)
        }
        assertEquals(PetSoundBudget(day, 3, 13_600_000L, 0), budget)
        assertEquals(PetSoundResult.BUDGET, decide(proactive, budget = budget, epochMs = 15_400_000L))
    }

    @Test fun exhaustedProactiveBudgetDoesNotBlockInteractionOrPreview() {
        val budget = PetSoundBudget(day, 3, now)
        assertEquals(PetSoundResult.STARTED, decide(interaction, budget = budget))
        assertEquals(PetSoundResult.STARTED, decide(preview, budget = budget))
        assertEquals(PetSoundBudget(day, 3, now, now), PetSoundPolicy.reserve(budget, preview, now, day))
    }

    @Test fun proactiveAndInteractionCooldownsAreIndependent() {
        assertEquals(PetSoundResult.STARTED, decide(proactive,
            budget = PetSoundBudget(day, lastInteractionEpochMs = now)))
        assertEquals(PetSoundResult.STARTED, decide(budget = PetSoundBudget(day, 1, now)))
        assertEquals(PetSoundBudget(day, 1, now, now), PetSoundPolicy.reserve(
            PetSoundBudget(day, lastInteractionEpochMs = now), proactive, now, day))
    }

    @Test fun midnightResetsDailyCountButPreservesProactiveCooldown() {
        val budget = PetSoundBudget("2026-10-09", 3, now)
        assertEquals(PetSoundResult.COOLDOWN, decide(proactive, budget = budget, epochMs = now + 1))
        assertEquals(PetSoundResult.STARTED, decide(proactive, budget = budget, epochMs = now + 1_800_000))
        assertEquals(PetSoundBudget(day, 1, 11_800_000L, 0),
            PetSoundPolicy.reserve(budget, proactive, now + 1_800_000, day))
    }

    @Test fun previewAcrossMidnightDoesNotEraseProactiveCooldown() {
        val budget = PetSoundBudget("2026-10-09", 3, now)
        val reserved = PetSoundPolicy.reserve(budget, preview, now + 1, day)
        assertEquals(PetSoundBudget(day, 0, now, 10_000_001L), reserved)
        assertEquals(PetSoundResult.COOLDOWN, decide(proactive, budget = reserved, epochMs = now + 2))
        assertEquals(PetSoundResult.STARTED, decide(proactive, budget = reserved, epochMs = now + 1_800_000))
    }

    @Test fun midnightDoesNotEraseInteractionCooldown() {
        val budget = PetSoundBudget("2026-10-09", lastInteractionEpochMs = now)
        assertEquals(PetSoundResult.COOLDOWN, decide(preview, budget = budget, epochMs = now + 4_999))
        assertEquals(PetSoundResult.STARTED, decide(preview, budget = budget, epochMs = now + 5_000))
    }

    @Test fun callerSuppliesBeijingDayIndependentlyOfEpoch() {
        val budget = PetSoundBudget("2026-10-10", 3, 100_000L)
        assertEquals(PetSoundResult.BUDGET, decide(proactive, budget = budget, epochMs = 2_000_000L))
        assertEquals(PetSoundResult.STARTED, decide(proactive, budget = budget,
            epochMs = 2_000_000L, date = "2026-10-11"))
    }

    @Test fun futureBudgetDaySuppressesAllTriggersWithoutResetting() {
        val budget = PetSoundBudget("2026-10-11", 3, now)
        for (request in listOf(interaction, proactive, preview)) {
            assertEquals(PetSoundResult.SUPPRESSED, decide(request, budget = budget))
            assertEquals(budget, PetSoundPolicy.reserve(budget, request, now, day))
        }
    }

    @Test fun futureTimestampsSuppressEvenAcrossMidnight() {
        for (budget in listOf(PetSoundBudget("2026-10-09", 1, now + 1),
            PetSoundBudget("2026-10-09", lastInteractionEpochMs = now + 1))) {
            for (request in listOf(interaction, proactive, preview)) {
                assertEquals(PetSoundResult.SUPPRESSED, decide(request, budget = budget))
                assertEquals(budget, PetSoundPolicy.reserve(budget, request, now, day))
            }
        }
    }

    @Test fun nonPositiveEpochIsSafelyRejected() {
        for (epoch in listOf(0L, -1L, Long.MIN_VALUE)) {
            for (request in listOf(interaction, proactive, preview)) {
                assertEquals(PetSoundResult.SUPPRESSED, decide(request, epochMs = epoch))
                assertEquals(PetSoundBudget(), PetSoundPolicy.reserve(PetSoundBudget(), request, epoch, day))
            }
        }
    }

    @Test fun malformedCallerDaysAreRejected() {
        for (date in listOf("", "2026-10-1", "2026-02-30", "garbage", "2026-10-10 ",
            "2026-10-10T00:00:00", "+10000-10-10")) {
            assertEquals(date, PetSoundResult.SUPPRESSED, decide(proactive, date = date))
            assertEquals(PetSoundBudget(), PetSoundPolicy.reserve(PetSoundBudget(), proactive, now, date))
        }
    }

    @Test fun corruptBudgetsCannotBeResetByMidnight() {
        val budgets = listOf(
            PetSoundBudget("garbage"), PetSoundBudget("2026-02-30"),
            PetSoundBudget("2026-10-9"), PetSoundBudget("2026-10-09", -1),
            PetSoundBudget("2026-10-09", 4, now),
            PetSoundBudget("2026-10-09", Int.MAX_VALUE, now),
            PetSoundBudget("2026-10-09", 1, -1),
            PetSoundBudget("2026-10-09", lastInteractionEpochMs = -1),
            PetSoundBudget("2026-10-09", 1, 0),
            PetSoundBudget("", 1, now), PetSoundBudget("", lastProactiveEpochMs = now),
            PetSoundBudget("", lastInteractionEpochMs = now)
        )
        for (budget in budgets) {
            for (request in listOf(interaction, proactive, preview)) {
                assertEquals(budget.toString(), PetSoundResult.SUPPRESSED, decide(request, budget = budget))
                assertEquals(budget, PetSoundPolicy.reserve(budget, request, now, day))
            }
        }
    }

    @Test fun longExtremesDoNotOverflowCooldownArithmetic() {
        assertEquals(PetSoundResult.STARTED, decide(proactive,
            budget = PetSoundBudget(day, 1, 1), epochMs = Long.MAX_VALUE))
        assertEquals(PetSoundResult.STARTED, decide(
            budget = PetSoundBudget(day, lastInteractionEpochMs = 1), epochMs = Long.MAX_VALUE))
        assertEquals(PetSoundResult.COOLDOWN, decide(proactive,
            budget = PetSoundBudget(day, 1, Long.MAX_VALUE - 1_799_999), epochMs = Long.MAX_VALUE))
        assertEquals(PetSoundResult.STARTED, decide(proactive,
            budget = PetSoundBudget(day, 1, Long.MAX_VALUE - 1_800_000), epochMs = Long.MAX_VALUE))
        assertEquals(PetSoundResult.COOLDOWN, decide(
            budget = PetSoundBudget(day, lastInteractionEpochMs = Long.MAX_VALUE - 4_999), epochMs = Long.MAX_VALUE))
        assertEquals(PetSoundResult.STARTED, decide(
            budget = PetSoundBudget(day, lastInteractionEpochMs = Long.MAX_VALUE - 5_000), epochMs = Long.MAX_VALUE))
        assertEquals(PetSoundResult.SUPPRESSED, decide(
            budget = PetSoundBudget(day, lastInteractionEpochMs = Long.MIN_VALUE), epochMs = Long.MAX_VALUE))
    }

    @Test fun defaultBudgetDoesNotImposeEpochOriginCooldown() {
        for (request in listOf(interaction, proactive, preview)) {
            assertEquals(PetSoundResult.STARTED, decide(request, epochMs = 1L))
        }
        assertEquals(PetSoundBudget(day, 1, 1L, 0), PetSoundPolicy.reserve(PetSoundBudget(), proactive, 1L, day))
    }

    @Test fun reserveRefusesCooldownAndExhaustedRequests() {
        val full = PetSoundBudget(day, 3, now)
        assertEquals(full, PetSoundPolicy.reserve(full, proactive, now + 1_800_000, day))
        val cooling = PetSoundBudget(day, 1, now, now)
        for (request in listOf(interaction, proactive, preview)) {
            assertEquals(cooling, PetSoundPolicy.reserve(cooling, request, now + 1, day))
        }
    }

    @Test fun changingSettingsDoesNotResetExistingBudget() {
        val budget = PetSoundBudget(day, 3, now, now)
        assertEquals(PetSoundResult.DISABLED, decide(proactive, settings = PetSoundSettings(), budget = budget))
        assertEquals(PetSoundResult.BUDGET, decide(proactive, budget = budget, epochMs = now + 1_800_000))
        assertEquals(PetSoundResult.COOLDOWN, decide(preview, settings = PetSoundSettings(), budget = budget))
        assertEquals(PetSoundBudget(day, 3, now, now), budget)
    }

    @Test fun reservationIsImmutableAndReloadedValuesEnforceBudget() {
        val original = PetSoundBudget(day, 2, 1_000_000L, 2_000_000L)
        val reserved = PetSoundPolicy.reserve(original, proactive, now, day)
        assertEquals(PetSoundBudget(day, 3, now, 2_000_000L), reserved)
        assertEquals(PetSoundBudget(day, 2, 1_000_000L, 2_000_000L), original)
        // A fresh value simulates loading persisted fields; no policy-local counters are needed.
        val reloaded = PetSoundBudget(day, 3, now, 2_000_000L)
        assertEquals(PetSoundResult.BUDGET, decide(proactive, budget = reloaded, epochMs = now + 1_800_000))
    }
}

package com.jev.probe.pet.sound

import java.time.LocalDate
import java.time.format.DateTimeParseException

enum class PetSoundId { GREETING, AFFECTION, PROTEST }
enum class PetSoundTrigger { INTERACTION, PROACTIVE, PREVIEW }
data class PetSoundSettings(val interaction:Boolean=false,val proactive:Boolean=false,val muted:Boolean=false,val volumePercent:Int=20)
data class PetSoundEnvironment(val known:Boolean,val ringerNormal:Boolean,val dndAllowsAll:Boolean,val audioModeNormal:Boolean,val externalMediaActive:Boolean,val streamAudible:Boolean,val unlocked:Boolean,val visible:Boolean,val permitted:Boolean,val activeMode:Boolean,val home:Boolean,
    val proactiveAllowed: Boolean = false)
data class PetSoundBudget(val day:String="",val proactiveCount:Int=0,val lastProactiveEpochMs:Long=0,val lastInteractionEpochMs:Long=0)
data class PetSoundRequest(val id:String,val sound:PetSoundId,val trigger:PetSoundTrigger)
enum class PetSoundResult { STARTED, DISABLED, SUPPRESSED, COOLDOWN, BUDGET, DUPLICATE, NOT_READY, FAILED, CLOSED }
interface PetSoundEngine { fun ready(sound:PetSoundId):Boolean; fun play(sound:PetSoundId,volume:Float):Boolean; fun stop(); fun close() }
interface PetSoundBudgetStore { fun load():PetSoundBudget; fun save(value:PetSoundBudget):Boolean }

object PetSoundPolicy {
    private const val INTERACTION_COOLDOWN_MS = 5_000L
    private const val PROACTIVE_COOLDOWN_MS = 1_800_000L
    private const val DAILY_PROACTIVE_LIMIT = 3

    /** STARTED means admission only; the executor must persist a reservation before playing. */
    fun decide(settings: PetSoundSettings, environment: PetSoundEnvironment,
        budget: PetSoundBudget, request: PetSoundRequest, epochMs: Long, day: String
    ): PetSoundResult {
        // Reject out-of-range volume rather than letting an executor amplify it.
        if (settings.muted || settings.volumePercent !in 1..100 ||
            (request.trigger == PetSoundTrigger.INTERACTION && !settings.interaction) ||
            (request.trigger == PetSoundTrigger.PROACTIVE && !settings.proactive)) {
            return PetSoundResult.DISABLED
        }
        if (!environment.known || !environment.ringerNormal || !environment.dndAllowsAll ||
            !environment.audioModeNormal || environment.externalMediaActive ||
            !environment.streamAudible || !environment.unlocked || !environment.visible ||
            !environment.permitted || (request.trigger == PetSoundTrigger.PROACTIVE &&
                (!environment.activeMode || !environment.home || !environment.proactiveAllowed))) {
            return PetSoundResult.SUPPRESSED
        }
        return budgetAdmission(budget, request.trigger, epochMs, day)
    }

    /**
     * Only call after decide returned STARTED for the same snapshot. This method cannot
     * recheck settings/environment; it defensively refuses invalid accounting inputs.
     * The caller owns durable state: replacing it with defaults would lose reservations.
     */
    fun reserve(budget: PetSoundBudget, request: PetSoundRequest, epochMs: Long,
        day: String
    ): PetSoundBudget {
        if (budgetAdmission(budget, request.trigger, epochMs, day) != PetSoundResult.STARTED) {
            return budget
        }
        val count = if (budget.day == day) budget.proactiveCount else 0
        return when (request.trigger) {
            PetSoundTrigger.PROACTIVE -> budget.copy(
                day = day, proactiveCount = count + 1, lastProactiveEpochMs = epochMs)
            PetSoundTrigger.INTERACTION, PetSoundTrigger.PREVIEW -> budget.copy(
                day = day, proactiveCount = count, lastInteractionEpochMs = epochMs)
        }
    }

    private fun budgetAdmission(budget: PetSoundBudget, trigger: PetSoundTrigger,
        epochMs: Long, day: String
    ): PetSoundResult {
        if (!validBudget(budget, epochMs, day)) return PetSoundResult.SUPPRESSED
        if (trigger == PetSoundTrigger.PROACTIVE) {
            if (budget.day == day && budget.proactiveCount >= DAILY_PROACTIVE_LIMIT) {
                return PetSoundResult.BUDGET
            }
            if (coolingDown(budget.lastProactiveEpochMs, epochMs, PROACTIVE_COOLDOWN_MS)) {
                return PetSoundResult.COOLDOWN
            }
        } else if (coolingDown(budget.lastInteractionEpochMs, epochMs, INTERACTION_COOLDOWN_MS)) {
            return PetSoundResult.COOLDOWN
        }
        return PetSoundResult.STARTED
    }

    private fun validBudget(budget: PetSoundBudget, epochMs: Long, day: String): Boolean {
        val today = isoDay(day) ?: return false
        if (epochMs <= 0 || budget.proactiveCount !in 0..DAILY_PROACTIVE_LIMIT ||
            budget.lastProactiveEpochMs < 0 || budget.lastInteractionEpochMs < 0 ||
            budget.lastProactiveEpochMs > epochMs || budget.lastInteractionEpochMs > epochMs) {
            return false
        }
        // An empty day is a new budget only when no previous usage was recorded.
        if (budget.day.isEmpty()) return budget == PetSoundBudget()
        val storedDay = isoDay(budget.day) ?: return false
        return !storedDay.isAfter(today) &&
            (budget.proactiveCount == 0 || budget.lastProactiveEpochMs > 0)
    }

    private fun isoDay(value: String): LocalDate? {
        if (value.length != 10) return null
        return try {
            LocalDate.parse(value).takeIf { it.toString() == value }
        } catch (_: DateTimeParseException) {
            null
        }
    }

    private fun coolingDown(last: Long, now: Long, interval: Long): Boolean {
        // Both values were validated in 0..Long.MAX_VALUE with last <= now. Subtracting
        // avoids overflow from last + interval; zero means no prior reservation.
        return last > 0 && now - last < interval
    }
}

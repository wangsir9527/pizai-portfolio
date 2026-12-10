package com.jev.probe.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import com.jev.probe.pet.core.PresenceMode
import com.jev.probe.pet.overlay.PresenceModeCodec
import kotlin.concurrent.withLock
import com.jev.probe.pet.sound.PetSoundSettings
import com.jev.probe.pet.sound.PetSoundBudget
import com.jev.probe.pet.sound.PetSoundBudgetStore

class AppSettings internal constructor(
    private val prefs: SharedPreferences,
    private val lock: ModelSettingsLock
) : AppSettingsStore {
    init {
        lock.initializeCaptureEnabled(prefs.getBoolean(K_ENABLED, true))
    }

    internal constructor(prefs: SharedPreferences) : this(prefs, ModelSettingsLock())

    constructor(context: Context) : this(
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        ModelSettingsLockRegistry.forContext(context)
    )

    val enabled: Boolean
        get() = lock.captureEnabledSnapshot()

    internal fun writeCaptureEnabled(value: Boolean): CaptureEnabledWriteResult =
        lock.delegate.withLock {
            if (lock.wipeBlocked) return@withLock CaptureEnabledWriteResult.Blocked
            val previous = lock.captureEnabledSnapshot()
            val committed = runCatching {
                prefs.edit().putBoolean(K_ENABLED, value).commit()
            }.getOrDefault(false)
            val verified = committed &&
                runCatching { prefs.all[K_ENABLED] == value }.getOrDefault(false)
            if (verified) {
                lock.publishCaptureEnabled(value)
                CaptureEnabledWriteResult.Saved
            } else {
                restorePreviousEnabledLocked(previous)
                CaptureEnabledWriteResult.Failed
            }
        }

    @SuppressLint("ApplySharedPref")
    private fun restorePreviousEnabledLocked(previous: Boolean) {
        val restored = runCatching {
            val committed = prefs.edit().putBoolean(K_ENABLED, previous).commit()
            committed && prefs.all[K_ENABLED] == previous
        }.getOrDefault(false)
        if (!restored) {
            runCatching { prefs.edit().putBoolean(K_ENABLED, previous).apply() }
        }
    }

    val relationship: String
        get() = prefs.getString(K_RELATIONSHIP, DEFAULT_RELATIONSHIP) ?: DEFAULT_RELATIONSHIP

    val whitelist: Set<String>
        get() = prefs.getStringSet(K_WHITELIST, emptySet())?.toSet() ?: emptySet()

    val autoAnalyze: Boolean
        get() = prefs.getBoolean(K_AUTO_ANALYZE, true)

    val ocrFallback: Boolean
        get() = prefs.getBoolean(K_OCR_FALLBACK, true)

    val ocrAutoAnalyze: Boolean
        get() = prefs.getBoolean(K_OCR_AUTO, false)

    val contextEnabled: Boolean
        get() = prefs.getBoolean(K_CONTEXT_ENABLED, false)

    val contextHistoryCount: Int
        get() = prefs.getInt(K_CONTEXT_COUNT, 30).coerceIn(0, 100)

    val overlayOpacity: Int
        get() = prefs.getInt(K_OVERLAY_OPACITY, 92).coerceIn(60, 100)

    val petPresenceMode: PresenceMode
        get() = PresenceModeCodec.decode(prefs.getString(K_PET_PRESENCE_MODE, null))

    val petFixedPosition: Boolean
        get() = prefs.getBoolean(K_PET_FIXED_POSITION, false)

    val petSound: PetSoundSettings
        get() = lock.delegate.withLock {
            runCatching {
                val all = prefs.all
                PetSoundSettings(
                    (all[K_SOUND_INTERACTION] ?: false) as Boolean,
                    (all[K_SOUND_PROACTIVE] ?: false) as Boolean,
                    (all[K_SOUND_MUTED] ?: false) as Boolean,
                    ((all[K_SOUND_VOLUME] ?: 20) as Int).coerceIn(0, 100))
            }.getOrElse { PetSoundSettings(muted = true, volumePercent = 0) }
        }

    val soundBudgetStore: PetSoundBudgetStore = object : PetSoundBudgetStore {
        override fun load(): PetSoundBudget = lock.delegate.withLock {
            if (lock.wipeBlocked) return@withLock INVALID_BUDGET
            runCatching {
                val all = prefs.all.filterKeys { it.startsWith(BUDGET_PREFIX) }
                if (all.isEmpty()) PetSoundBudget()
                else if (all.keys != BUDGET_KEYS) INVALID_BUDGET
                else PetSoundBudget(all.getValue(K_BUDGET_DAY) as String,
                    all.getValue(K_BUDGET_COUNT) as Int,
                    all.getValue(K_BUDGET_PROACTIVE) as Long,
                    all.getValue(K_BUDGET_INTERACTION) as Long)
            }.getOrDefault(INVALID_BUDGET)
        }

        override fun save(value: PetSoundBudget): Boolean = lock.delegate.withLock {
            if (lock.wipeBlocked) return@withLock false
            runCatching {
                val committed = prefs.edit()
                    .putString(K_BUDGET_DAY, value.day)
                    .putInt(K_BUDGET_COUNT, value.proactiveCount)
                    .putLong(K_BUDGET_PROACTIVE, value.lastProactiveEpochMs)
                    .putLong(K_BUDGET_INTERACTION, value.lastInteractionEpochMs).commit()
                committed && load() == value
            }.getOrDefault(false)
        }
    }

    /** One-key mutation: a stale settings page must not overwrite newer sound options. */
    fun writePetSoundMuted(muted: Boolean): AppSettingsSaveResult = lock.delegate.withLock {
        if (lock.wipeBlocked) return@withLock AppSettingsSaveResult.Failed
        val saved = runCatching {
            prefs.edit().putBoolean(K_SOUND_MUTED, muted).commit() && prefs.all[K_SOUND_MUTED] == muted
        }.getOrDefault(false)
        if (saved) AppSettingsSaveResult.Saved else AppSettingsSaveResult.Failed
    }

    /** Foreground pet control updates only audio options, preserving other settings. */
    fun writePetSoundInteraction(enabled: Boolean): AppSettingsSaveResult = lock.delegate.withLock {
        if (lock.wipeBlocked) return@withLock AppSettingsSaveResult.Failed
        val previous = petSound
        val desired = previous.copy(interaction = enabled,
            muted = if (enabled) false else previous.muted,
            volumePercent = if (enabled && previous.volumePercent == 0) 35 else previous.volumePercent)
        val saved = runCatching {
            prefs.edit().putBoolean(K_SOUND_INTERACTION, desired.interaction)
                .putBoolean(K_SOUND_MUTED, desired.muted)
                .putInt(K_SOUND_VOLUME, desired.volumePercent).commit() && petSound == desired
        }.getOrDefault(false)
        if (saved) AppSettingsSaveResult.Saved else AppSettingsSaveResult.Failed
    }

    fun currentDraft(): AppSettingsDraft = lock.delegate.withLock {
        AppSettingsDraft(relationship, whitelist, autoAnalyze, ocrFallback, ocrAutoAnalyze,
            contextEnabled, contextHistoryCount, overlayOpacity, petPresenceMode, petFixedPosition, petSound)
    }

    val petAnchorX: Int?
        get() = intOrNull(K_PET_ANCHOR_X)

    val petAnchorY: Int?
        get() = intOrNull(K_PET_ANCHOR_Y)

    val bubbleX: Int
        get() = prefs.getInt(K_BUBBLE_X, -1)

    val bubbleY: Int
        get() = prefs.getInt(K_BUBBLE_Y, -1)

    override fun replace(draft: AppSettingsDraft): AppSettingsSaveResult {
        return lock.delegate.withLock {
            if (lock.wipeBlocked) return@withLock AppSettingsSaveResult.Failed
            val committed = runCatching { Companion.putDraft(prefs.edit(), draft).commit() }.getOrDefault(false)
            if (committed) AppSettingsSaveResult.Saved else AppSettingsSaveResult.Failed
        }
    }

    fun savePetAnchor(x: Int, y: Int) {
        lock.delegate.withLock {
            if (!lock.wipeBlocked) {
                prefs.edit()
                    .putInt(K_PET_ANCHOR_X, x)
                    .putInt(K_PET_ANCHOR_Y, y)
                    .apply()
            }
        }
    }

    fun isAllowed(title: String?): Boolean {
        val allowed = whitelist
        if (allowed.isEmpty()) return true
        if (title == null) return false
        return allowed.any(title::contains)
    }

    private fun intOrNull(key: String): Int? =
        if (prefs.contains(key)) prefs.getInt(key, 0) else null

    companion object {
        const val PREFS_NAME = "jev_assistant"
        const val DEFAULT_RELATIONSHIP =
            "对方是我的伴侣；from=me 的是我发的，from=other 的是对方发的"

        internal fun putDraft(
            editor: SharedPreferences.Editor,
            draft: AppSettingsDraft
        ): SharedPreferences.Editor = editor
            .putString(K_RELATIONSHIP, draft.relationship)
            .putStringSet(K_WHITELIST, draft.whitelist.toSet())
            .putBoolean(K_AUTO_ANALYZE, draft.autoAnalyze)
            .putBoolean(K_OCR_FALLBACK, draft.ocrFallback)
            .putBoolean(K_OCR_AUTO, draft.ocrAutoAnalyze)
            .putBoolean(K_CONTEXT_ENABLED, draft.contextEnabled)
            .putInt(K_CONTEXT_COUNT, draft.contextHistoryCount.coerceIn(0, 100))
            .putInt(K_OVERLAY_OPACITY, draft.overlayOpacity.coerceIn(60, 100))
            .putString(K_PET_PRESENCE_MODE, PresenceModeCodec.encode(draft.petPresenceMode))
            .putBoolean(K_PET_FIXED_POSITION, draft.petFixedPosition)
            .putBoolean(K_SOUND_INTERACTION, draft.petSound.interaction)
            .putBoolean(K_SOUND_PROACTIVE, draft.petSound.proactive)
            .putBoolean(K_SOUND_MUTED, draft.petSound.muted)
            .putInt(K_SOUND_VOLUME, draft.petSound.volumePercent.coerceIn(0, 100))

        internal fun matchesReconfiguredMap(
            all: Map<String, *>,
            draft: AppSettingsDraft,
            markerKey: String,
            markerVersion: Int
        ): Boolean {
            val expected = mapOf<String, Any>(
                markerKey to markerVersion,
                K_RELATIONSHIP to draft.relationship,
                K_WHITELIST to draft.whitelist.toSet(),
                K_AUTO_ANALYZE to draft.autoAnalyze,
                K_OCR_FALLBACK to draft.ocrFallback,
                K_OCR_AUTO to draft.ocrAutoAnalyze,
                K_CONTEXT_ENABLED to draft.contextEnabled,
                K_CONTEXT_COUNT to draft.contextHistoryCount.coerceIn(0, 100),
                K_OVERLAY_OPACITY to draft.overlayOpacity.coerceIn(60, 100),
                K_PET_PRESENCE_MODE to PresenceModeCodec.encode(draft.petPresenceMode),
                K_PET_FIXED_POSITION to draft.petFixedPosition,
                K_SOUND_INTERACTION to draft.petSound.interaction,
                K_SOUND_PROACTIVE to draft.petSound.proactive,
                K_SOUND_MUTED to draft.petSound.muted,
                K_SOUND_VOLUME to draft.petSound.volumePercent.coerceIn(0, 100)
            )
            return all == expected
        }

        private const val K_ENABLED = "enabled"
        private const val K_RELATIONSHIP = "relationship"
        private const val K_WHITELIST = "whitelist"
        private const val K_AUTO_ANALYZE = "auto_analyze"
        private const val K_OCR_FALLBACK = "ocr_fallback"
        private const val K_OCR_AUTO = "ocr_auto_analyze"
        private const val K_CONTEXT_ENABLED = "context_enabled"
        private const val K_CONTEXT_COUNT = "context_history_count"
        private const val K_OVERLAY_OPACITY = "overlay_opacity"
        private const val K_PET_PRESENCE_MODE = "pet_presence_mode"
        private const val K_PET_FIXED_POSITION = "pet_fixed_position"
        private const val K_SOUND_INTERACTION = "pet_sound_interaction"
        private const val K_SOUND_PROACTIVE = "pet_sound_proactive"
        private const val K_SOUND_MUTED = "pet_sound_muted"
        private const val K_SOUND_VOLUME = "pet_sound_volume"
        private const val BUDGET_PREFIX = "pet_sound_budget_"
        private const val K_BUDGET_DAY = "pet_sound_budget_day"
        private const val K_BUDGET_COUNT = "pet_sound_budget_count"
        private const val K_BUDGET_PROACTIVE = "pet_sound_budget_proactive_epoch"
        private const val K_BUDGET_INTERACTION = "pet_sound_budget_interaction_epoch"
        private val BUDGET_KEYS = setOf(K_BUDGET_DAY, K_BUDGET_COUNT, K_BUDGET_PROACTIVE, K_BUDGET_INTERACTION)
        // Task1 policy explicitly refuses a negative count. Partial/type-corrupt state
        // is never silently replaced by an unused budget; future/rollback checks stay there.
        private val INVALID_BUDGET = PetSoundBudget(proactiveCount = -1)
        private const val K_PET_ANCHOR_X = "pet_anchor_x"
        private const val K_PET_ANCHOR_Y = "pet_anchor_y"
        private const val K_BUBBLE_X = "bubble_x"
        private const val K_BUBBLE_Y = "bubble_y"
    }
}

internal enum class CaptureEnabledWriteResult { Saved, Blocked, Failed }

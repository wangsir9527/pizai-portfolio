package com.jev.probe.settings

import com.jev.probe.pet.core.PresenceMode
import com.jev.probe.security.SecretId
import com.jev.probe.pet.sound.PetSoundSettings

data class LegacyModelSnapshot(
    val migrationVersion: Int,
    val openRouterKey: String,
    val judgeKey: String,
    val replyKey: String,
    val visionKey: String,
    val judge: EndpointSettings,
    val reply: EndpointSettings,
    val vision: EndpointSettings
) {
    fun toDraft() = SettingsDraft(
        judge = judge,
        reply = reply,
        vision = vision,
        keys = mapOf(
            SecretId.JUDGE_API_KEY to judgeKey.ifBlank { openRouterKey },
            SecretId.REPLY_API_KEY to replyKey,
            SecretId.VISION_API_KEY to visionKey
        )
    )
}

interface LegacySecretPreferences {
    fun snapshot(): LegacyModelSnapshot
    fun commitUncertain(): Boolean
    fun compareAndCommitMigration(expected: LegacyModelSnapshot): LegacyCommitResult
    fun clearForWipe(): Boolean = false
    fun isClearedForWipe(): Boolean = false
    fun replaceAppSettingsForReconfigure(draft: AppSettingsDraft): Boolean = false
    fun isConfiguredAfterWipe(draft: AppSettingsDraft): Boolean = false
}

enum class LegacyCommitResult { COMMITTED, STALE, FAILED_UNCERTAIN }

data class AppSettingsDraft(
    val relationship: String,
    val whitelist: Set<String>,
    val autoAnalyze: Boolean,
    val ocrFallback: Boolean,
    val ocrAutoAnalyze: Boolean,
    val contextEnabled: Boolean,
    val contextHistoryCount: Int,
    val overlayOpacity: Int,
    val petPresenceMode: PresenceMode,
    val petFixedPosition: Boolean = false,
    val petSound: PetSoundSettings = PetSoundSettings()
) {
    companion object {
        val Default = AppSettingsDraft(
            relationship = "",
            whitelist = emptySet(),
            autoAnalyze = true,
            ocrFallback = true,
            ocrAutoAnalyze = false,
            contextEnabled = false,
            contextHistoryCount = 30,
            overlayOpacity = 92,
            petPresenceMode = PresenceMode.LOW_DISTURBANCE,
            petFixedPosition = false
        )
    }
}

enum class AppSettingsSaveResult { Saved, Failed }

interface AppSettingsStore {
    fun replace(draft: AppSettingsDraft): AppSettingsSaveResult
}

internal fun updateVisibleModelSettings(
    saved: SettingsDraft,
    judge: EndpointSettings,
    reply: EndpointSettings,
    judgeKey: String,
    replyKey: String
): SettingsDraft = saved.copy(
    judge = judge,
    reply = reply,
    keys = saved.keys + mapOf(
        SecretId.JUDGE_API_KEY to judgeKey,
        SecretId.REPLY_API_KEY to replyKey
    )
)

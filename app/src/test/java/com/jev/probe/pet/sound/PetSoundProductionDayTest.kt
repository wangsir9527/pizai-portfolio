package com.jev.probe.pet.sound

import android.app.KeyguardManager
import android.app.NotificationManager
import android.media.AudioManager
import android.media.SoundPool
import android.os.PowerManager
import com.jev.probe.settings.AppSettings
import com.jev.probe.settings.AppSettingsDraft
import java.time.Instant
import java.util.TimeZone
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode

/** Real application factory, audio adapter, player and persistence; only clock and platform I/O are controlled. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [PetSoundProductionDayTest.PoolBuilder::class])
@LooperMode(LooperMode.Mode.PAUSED)
@Suppress("DEPRECATION")
class PetSoundProductionDayTest {
    @Implements(SoundPool.Builder::class)
    class PoolBuilder {
        companion object { lateinit var pool: SoundPool }
        @Implementation fun build(): SoundPool = SoundPool(1, AudioManager.STREAM_SYSTEM, 0).also { pool = it }
    }
    private val safe = PetSoundEnvironment(true,true,true,true,false,true,true,true,true,true,true, proactiveAllowed = true)
    private var epoch = Instant.parse("2026-10-10T12:00:00Z").toEpochMilli()
    private fun at(iso: String) { epoch = Instant.parse(iso).toEpochMilli() }
    private fun fixture(block: (AppSettings, PetSoundSession, PetSoundSession.OwnerToken) -> Unit) {
        val originalZone = TimeZone.getDefault()
        val context = RuntimeEnvironment.getApplication()
        val settings = AppSettings(context)
        settings.replace(AppSettingsDraft.Default.copy(petSound = PetSoundSettings(proactive = true)))
        val audio = context.getSystemService(AudioManager::class.java)
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        audio.mode = AudioManager.MODE_NORMAL
        shadowOf(audio).setIsMusicActive(false)
        shadowOf(audio).setStreamVolume(5)
        val notification = context.getSystemService(NotificationManager::class.java)
        shadowOf(notification).setNotificationPolicyAccessGranted(true)
        notification.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL)
        shadowOf(context.getSystemService(PowerManager::class.java)).setIsInteractive(true)
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(false)
        val session = PetSoundSession.get(context)
        // Replace only the existing clock boundary; retain the factory's actual local-day wiring.
        PetSoundSession::class.java.getDeclaredField("nowEpochMs").apply { isAccessible = true }
            .set(session, { epoch })
        val owner = session.acquire(safe)
        PetSoundId.entries.forEach { shadowOf(PoolBuilder.pool).notifyResourceLoaded(PetSoundCatalog.clip(it).rawRes, true) }
        try { block(settings, session, owner) }
        finally { session.release(owner); TimeZone.setDefault(originalZone) }
    }
    private fun request(session: PetSoundSession, owner: PetSoundSession.OwnerToken, id: String) =
        session.request(owner, PetSoundRequest(id, PetSoundId.GREETING, PetSoundTrigger.PROACTIVE))

    @Test fun productionBudgetIgnoresDefaultZoneChangesWithinOneShanghaiDay() = fixture { settings, session, owner ->
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Honolulu"))
        at("2026-10-10T12:00:00Z")
        assertEquals(PetSoundResult.STARTED, request(session, owner, "first"))
        assertEquals("2026-10-10", settings.soundBudgetStore.load().day)
        TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"))
        at("2026-10-10T12:29:59Z")
        assertEquals(PetSoundResult.COOLDOWN, request(session, owner, "cooldown"))
        at("2026-10-10T12:30:00Z")
        assertEquals(PetSoundResult.STARTED, request(session, owner, "second"))
        assertEquals("2026-10-10", settings.soundBudgetStore.load().day)
        at("2026-10-10T13:00:00Z")
        assertEquals(PetSoundResult.STARTED, request(session, owner, "third"))
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        at("2026-10-10T13:30:00Z")
        assertEquals(PetSoundResult.BUDGET, request(session, owner, "fourth"))
        assertEquals(3, settings.soundBudgetStore.load().proactiveCount)
    }

    @Test fun productionBudgetResetsAtShanghaiMidnightWhileCooldownSurvives() = fixture { settings, session, owner ->
        TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"))
        assertTrue(settings.soundBudgetStore.save(PetSoundBudget("2026-10-10", 3,
            Instant.parse("2026-10-10T15:45:00Z").toEpochMilli())))
        at("2026-10-10T15:59:59Z")
        assertEquals(PetSoundResult.BUDGET, request(session, owner, "before-midnight"))
        at("2026-10-10T16:00:00Z")
        assertEquals(PetSoundResult.COOLDOWN, request(session, owner, "midnight"))
        at("2026-10-10T16:15:00Z")
        assertEquals(PetSoundResult.STARTED, request(session, owner, "new-day"))
        assertEquals("2026-10-11", settings.soundBudgetStore.load().day)
        assertEquals(1, settings.soundBudgetStore.load().proactiveCount)
    }
}

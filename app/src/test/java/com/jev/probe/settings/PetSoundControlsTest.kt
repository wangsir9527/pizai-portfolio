package com.jev.probe.settings

import com.jev.probe.pet.sound.*
import org.junit.Assert.*
import org.junit.Test

class PetSoundControlsTest {
    private val safe = PetSoundEnvironment(true, true, true, true, false, true, true, true, true, true, true)
    private class Engine : PetSoundEngine {
        var audible = false
        val volumes = mutableListOf<Float>()
        override fun ready(sound: PetSoundId) = true
        override fun play(sound: PetSoundId, volume: Float): Boolean {
            audible = true; volumes += volume; return true
        }
        override fun stop() { audible = false }
        override fun close() { audible = false }
    }
    @Test fun previewConsumesOnlyDraftVolumeAndNeverWritesOtherDraftFields() {
        val prefs = MapSharedPreferences()
        val settings = AppSettings(prefs)
        val engine = Engine()
        var time = 100_000L
        val session = PetSoundSession(settings, { _, _ -> PetSoundResources(engine, object : PetSoundAudioMonitor {
            override fun snapshot(host: PetSoundEnvironment) = host
            override fun close() = Unit
        }) }, { time }, { "2026-10-10" })
        val token = session.acquire(safe)
        val before = prefs.all
        assertEquals(PetSoundResult.DISABLED, session.preview(token, "zero", PetSoundId.GREETING, 0))
        assertTrue(engine.volumes.isEmpty())
        assertEquals(before, prefs.all)
        assertEquals(PetSoundResult.STARTED, session.preview(token, "draft", PetSoundId.AFFECTION, 73))
        assertEquals(listOf(0.73f), engine.volumes)
        assertEquals(PetSoundSettings(), settings.petSound)
        session.setMuted(true)
        time += 5_000
        assertEquals(PetSoundResult.DISABLED, session.preview(token, "muted", PetSoundId.PROTEST, 100))
        assertFalse(engine.audible)
        session.release(token)
    }

    @Test fun failedMuteStopsBeforeWriteAndSurvivesOwnerReleaseReacquireAndEnvironmentUpdates() {
        val backing = MapSharedPreferences()
        var fail = false
        var silentAtWrite = false
        val engines = mutableListOf<Engine>()
        val prefs = object : android.content.SharedPreferences by backing {
            override fun edit(): android.content.SharedPreferences.Editor {
                val editor = backing.edit()
                return object : android.content.SharedPreferences.Editor by editor {
                    override fun putBoolean(key: String?, value: Boolean): android.content.SharedPreferences.Editor {
                        editor.putBoolean(key, value)
                        return this
                    }
                    override fun commit(): Boolean {
                        if (fail) {
                            silentAtWrite = !engines.last().audible
                            return false
                        }
                        return editor.commit()
                    }
                }
            }
        }
        val settings = AppSettings(prefs)
        settings.replace(AppSettingsDraft.Default.copy(petSound = PetSoundSettings(true, true)))
        var time = 100_000L
        val session = PetSoundSession(settings, { _, _ ->
            val engine = Engine(); engines += engine
            PetSoundResources(engine, object : PetSoundAudioMonitor {
                override fun snapshot(host: PetSoundEnvironment) = host
                override fun close() = Unit
            })
        }, { time }, { "2026-10-10" })
        var owner = session.acquire(safe)
        assertEquals(PetSoundResult.STARTED, session.preview(owner, "first", PetSoundId.GREETING, 20))
        fail = true
        assertEquals(AppSettingsSaveResult.Failed, session.setMuted(true))
        assertTrue("stop must precede the failed disk write", silentAtWrite)
        assertFalse(settings.petSound.muted)
        session.release(owner)
        owner = session.acquire(safe)
        session.updateEnvironment(owner, safe)
        time += 5_000
        assertEquals(PetSoundResult.DISABLED, session.preview(owner, "new-preview", PetSoundId.GREETING, 100))
        assertEquals(PetSoundResult.DISABLED, session.request(owner,
            PetSoundRequest("new-service", PetSoundId.GREETING, PetSoundTrigger.INTERACTION)))
        assertTrue(engines.last().volumes.isEmpty())
        fail = false
        assertEquals(AppSettingsSaveResult.Saved, session.setMuted(false))
        assertEquals(PetSoundResult.STARTED, session.preview(owner, "after-save", PetSoundId.PROTEST, 20))
        session.release(owner)
    }
}

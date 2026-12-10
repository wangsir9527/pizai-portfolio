package com.jev.probe.settings

import android.content.SharedPreferences
import android.content.res.Configuration
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.jev.probe.SettingsActivity
import com.jev.probe.pet.sound.*
import com.jev.probe.security.SecretCodec
import com.jev.probe.security.SecretId
import com.jev.probe.security.SecretMigrationResult
import com.jev.probe.security.SharedPreferencesLegacySecrets
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class SettingsSoundSafetyTest {
    private val safe = PetSoundEnvironment(true,true,true,true,false,true,true,true,true,true,true)
    private fun views(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun preview(card: View) = views(card).filterIsInstance<Button>().first { it.text == "试听轻招呼" }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun activityNormalSaveReleasesQuietOnlyWhenAppSettingsActuallySave() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            for (modelSaved in listOf(false, true)) {
                val backing = MapSharedPreferences()
                var fail = false
                val prefs = object : SharedPreferences by backing {
                    override fun edit(): SharedPreferences.Editor {
                        val editor = backing.edit()
                        return java.lang.reflect.Proxy.newProxyInstance(SharedPreferences.Editor::class.java.classLoader,
                            arrayOf(SharedPreferences.Editor::class.java)) { proxy, method, arguments ->
                            if (method.name == "commit" && fail) false else {
                                val result = method.invoke(editor, *(arguments ?: emptyArray()))
                                if (result is SharedPreferences.Editor) proxy else result
                            }
                        } as SharedPreferences.Editor
                    }
                }
                val settings = AppSettings(prefs)
                val context = RuntimeEnvironment.getApplication()
                val audio = SoundTestHardware(context, settings)
                val runtime = newModelRuntime(context)
                val modelResult = if (modelSaved) SettingsSaveResult.Saved(1)
                    else SettingsSaveResult.Failed(SettingsFailure.STORAGE_FAILURE)
                setField(runtime, "saver", SettingsSaver({ SecretMigrationResult.Ready(1) },
                    object : ModelSettingsStore {
                        override suspend fun replaceValidated(draft: SettingsDraft) = modelResult
                    }, settings, Dispatchers.Unconfined))
                val controller = Robolectric.buildActivity(SettingsActivity::class.java).create().start().resume()
                val activity = controller.get()
                try {
                    cancelStartupAndBuild(activity, settings, runtime, cleared = false)
                    preview(activity.window.decorView).performClick()
                    assertTrue(audio.audible)
                    fail = true
                    views(activity.window.decorView).filterIsInstance<Switch>().last().performClick()
                    assertFalse(settings.petSound.muted)
                    assertFalse(audio.audible)
                    clickSave(activity); runCurrent()
                    preview(activity.window.decorView).performClick()
                    assertEquals("app failure must not release quiet even when model saved=$modelSaved", 1, audio.plays.size)
                    assertFalse(audio.audible)
                    // Reload the last saved unmuted draft, as reopening the settings page does.
                    cancelStartupAndBuild(activity, settings, runtime, cleared = false)
                    preview(activity.window.decorView).performClick()
                    assertFalse("reloading saved defaults cannot clear a failed mute latch", audio.audible)
                    fail = false
                    clickSave(activity); runCurrent()
                    org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                        .idleFor(java.time.Duration.ofSeconds(5))
                    preview(activity.window.decorView).performClick()
                    assertTrue("successful app save releases quiet independently of model saved=$modelSaved", audio.audible)
                    assertEquals(2, audio.plays.size)
                } finally { controller.pause().stop().destroy() }
            }
        } finally { Dispatchers.resetMain() }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun activityClearedSaveKeepsQuietOnFailureAndReleasesAfterDedicatedSuccess() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val context = RuntimeEnvironment.getApplication()
            val backing = MapSharedPreferences()
            val settings = AppSettings(backing)
            val audio = SoundTestHardware(context, settings)
            backing.commitResult = false
            assertEquals(AppSettingsSaveResult.Failed, audio.session.setMuted(true))
            backing.commitResult = true
            val lock = ModelSettingsLock()
            val legacy = SharedPreferencesLegacySecrets(backing, lock)
            assertTrue(legacy.clearForWipe())
            val file = object : ModelSettingsFile {
                var bytes: ByteArray? = CLEARED_BYTES
                override fun exists() = bytes != null
                override fun read() = bytes?.clone()
                override fun replace(content: ByteArray) { bytes = content.clone() }
                override fun restore(previous: ByteArray?): Boolean { bytes = previous?.clone(); return true }
                override fun clearToTombstone(): Boolean { bytes = CLEARED_BYTES; return true }
                override fun isExactTombstone() = bytes?.contentEquals(CLEARED_BYTES) == true
            }
            val codec = object : SecretCodec {
                override fun seal(id: SecretId, plaintext: String) = "${id.name}:$plaintext"
                override fun open(id: SecretId, blob: String) = blob.removePrefix("${id.name}:")
            }
            val runtime = newModelRuntime(context)
            setField(runtime, "legacy", legacy)
            setField(runtime, "store", AtomicModelSettingsStore(file, codec, runtime.provider,
                lock, { true }, Dispatchers.Unconfined))
            // A wrong normal-route dispatch fails observably; it cannot accidentally satisfy this test.
            setField(runtime, "saver", SettingsSaver({ error("cleared save used normal route") },
                object : ModelSettingsStore {
                    override suspend fun replaceValidated(draft: SettingsDraft): SettingsSaveResult = error("normal route")
                }, settings, Dispatchers.Unconfined))
            val controller = Robolectric.buildActivity(SettingsActivity::class.java).create().start().resume()
            val activity = controller.get()
            try {
                cancelStartupAndBuild(activity, settings, runtime, cleared = true)
                clickSave(activity); runCurrent()
                assertTrue(file.isExactTombstone())
                preview(activity.window.decorView).performClick()
                assertTrue("failed dedicated save must preserve quiet", audio.plays.isEmpty())
                assertFalse(audio.audible)
                // The blank cleared draft fails validation until a new judge key is supplied.
                val key = SettingsActivity::class.java.getDeclaredField("judgeKeyEdit")
                    .apply { isAccessible = true }.get(activity) as android.widget.EditText
                key.setText("synthetic-test-key")
                clickSave(activity); runCurrent()
                assertFalse(file.isExactTombstone())
                assertNotNull(runtime.currentDraft())
                assertFalse(settings.petSound.muted)
                preview(activity.window.decorView).performClick()
                assertTrue("only dedicated Saved releases quiet", audio.audible)
                assertEquals(1, audio.plays.size)
            } finally { controller.pause().stop().destroy() }
        } finally { Dispatchers.resetMain() }
    }

    private fun setField(target: Any, name: String, value: Any) {
        target.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(target, value)
    }

    private fun newModelRuntime(context: android.content.Context) = ModelSettingsRuntime::class.java
        .getDeclaredConstructor(android.content.Context::class.java).apply { isAccessible = true }.newInstance(context)

    private fun cancelStartupAndBuild(activity: SettingsActivity, settings: AppSettings,
        runtime: ModelSettingsRuntime, cleared: Boolean) {
        val scope = SettingsActivity::class.java.getDeclaredField("scope")
            .apply { isAccessible = true }.get(activity) as CoroutineScope
        scope.coroutineContext.cancelChildren()
        setField(activity, "appSettings", settings)
        setField(activity, "modelSettings", runtime)
        SettingsActivity::class.java.getDeclaredMethod("buildSettings", SettingsDraft::class.java,
            AppSettingsDraft::class.java, Boolean::class.javaPrimitiveType, String::class.java)
            .apply { isAccessible = true }.invoke(activity, SettingsLocalDataPresentation.blankModelDraft(),
                settings.currentDraft(), cleared, null)
    }

    private fun clickSave(activity: SettingsActivity) {
        val save = views(activity.window.decorView).filterIsInstance<TextView>()
            .single { it.text.toString() == "保存全部设置" }
        assertTrue(save.performClick())
    }

    @Test fun failedMuteThroughActualSwitchStaysQuietAfterLeavingAndChangingOwnersUntilSuccessfulSave() {
        val context = RuntimeEnvironment.getApplication()
        val backing = MapSharedPreferences()
        var fail = false
        val prefs = object : SharedPreferences by backing {
            override fun edit(): SharedPreferences.Editor {
                val editor = backing.edit()
                return object : SharedPreferences.Editor by editor {
                    override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                        editor.putBoolean(key, value); return this
                    }
                    override fun commit() = if (fail) false else editor.commit()
                }
            }
        }
        val settings = AppSettings(prefs)
        settings.replace(AppSettingsDraft.Default.copy(petSound = PetSoundSettings(interaction = true)))
        backing.seed("model_base", "saved-endpoint")
        val hardware = SoundTestHardware(context, settings)
        val card = PetSoundSettingsCard(context, settings.petSound, hardware.session, SettingsMutationGate())
        card.resume(); preview(card).performClick()
        assertTrue(hardware.audible)
        fail = true
        views(card).filterIsInstance<Switch>().last().performClick()
        assertFalse(hardware.audible)
        assertFalse(settings.petSound.muted)
        assertTrue(card.draft.muted)
        assertTrue(views(card).filterIsInstance<TextView>().any { it.text.contains("未保存") })
        card.pause()
        val service = hardware.session.acquire(safe)
        hardware.session.updateEnvironment(service, safe)
        assertEquals(PetSoundResult.DISABLED, hardware.session.request(service,
            PetSoundRequest("service-after-failed-mute", PetSoundId.GREETING, PetSoundTrigger.INTERACTION)))
        hardware.session.release(service)
        val reopened = PetSoundSettingsCard(context, settings.petSound, hardware.session, SettingsMutationGate())
        reopened.resume()
        views(reopened).filterIsInstance<SeekBar>().single().progress = 100
        preview(reopened).performClick()
        assertEquals(1, hardware.plays.size)
        assertFalse(hardware.audible)
        assertEquals("saved-endpoint", backing.getString("model_base", null))
        fail = false
        assertEquals(AppSettingsSaveResult.Saved, settings.replace(settings.currentDraft()))
        hardware.session.onSettingsSaved()
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(5))
        preview(reopened).performClick()
        assertTrue(hardware.audible)
        assertEquals(1f, hardware.plays.last().second)
        reopened.pause()
    }

    @Test fun pausedPreviewCannotStopNewOwnerAndBusyControlsExposeDisabledState() {
        val context = RuntimeEnvironment.getApplication()
        val hardware = SoundTestHardware(context)
        lateinit var card: PetSoundSettingsCard
        val gate = SettingsMutationGate { card.setBusy(it) }
        card = PetSoundSettingsCard(context, PetSoundSettings(), hardware.session, gate)
        card.resume()
        val ticket = requireNotNull(gate.begin())
        assertTrue(views(card).filter { it is Button || it is Switch || it is SeekBar }.all { !it.isEnabled })
        gate.complete(ticket) {}
        assertTrue(preview(card).isEnabled)
        card.pause()
        val replacement = hardware.session.acquire(safe)
        assertEquals(PetSoundResult.STARTED, hardware.session.preview(replacement, "replacement", PetSoundId.AFFECTION, 30))
        preview(card).performClick(); card.pause()
        assertEquals(1, hardware.plays.size)
        assertTrue(hardware.audible)
        hardware.session.release(replacement)
    }

    @Test fun loadingFailureAndSuppressionStayLocalAndNeverQueueOldPreview() {
        val context = RuntimeEnvironment.getApplication()
        val hardware = SoundTestHardware(context)
        val card = PetSoundSettingsCard(context, PetSoundSettings(), hardware.session, SettingsMutationGate())
        card.resume()
        hardware.engines.single().loaded = false
        preview(card).performClick()
        assertTrue(views(card).filterIsInstance<TextView>().any { it.text == "声音正在准备，请稍后再试" })
        hardware.engines.single().loaded = true
        assertTrue(hardware.plays.isEmpty())
        hardware.engines.single().acceptsPlay = false
        preview(card).performClick()
        assertTrue(views(card).filterIsInstance<TextView>().any { it.text == "暂时无法播放，请稍后再试" })
        card.setBusy(true)
        assertFalse("a new settings write must clear obsolete sound feedback",
            views(card).filterIsInstance<TextView>().any { it.text == "暂时无法播放，请稍后再试" })
        card.setBusy(false)
        card.pause(); preview(card).performClick()
        assertTrue(views(card).filterIsInstance<TextView>().any { it.text == "当前环境不适合播放，已保持安静" })
    }

    @Test fun soundCardWrapsAt320And640DpWithLargeFontAndKeepsNativeTouchTargets() {
        val app = RuntimeEnvironment.getApplication()
        for (widthDp in listOf(320, 640)) {
            val config = Configuration(app.resources.configuration).apply { fontScale = 1.8f; screenWidthDp = widthDp }
            val context = ContextThemeWrapper(app.createConfigurationContext(config), android.R.style.Theme_Material_Light)
            val hardware = SoundTestHardware(app)
            val card = PetSoundSettingsCard(context, PetSoundSettings(), hardware.session, SettingsMutationGate())
            val density = context.resources.displayMetrics.density
            val width = ((widthDp - 36) * density).toInt()
            card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            card.layout(0, 0, card.measuredWidth, card.measuredHeight)
            val buttons = views(card).filterIsInstance<Button>().filter { it.text.startsWith("试听") }
            assertEquals(3, buttons.size)
            buttons.forEach {
                assertTrue(it.height >= (48 * density).toInt())
                assertTrue(it.right <= card.width - card.paddingRight)
                assertEquals(it.text.length, it.layout.getLineEnd(it.layout.lineCount - 1))
                assertEquals(0, it.layout.getEllipsisCount(it.layout.lineCount - 1))
                assertTrue(it.background.isStateful)
            }
            buttons.zipWithNext().forEach { (a, b) -> assertTrue(b.top - a.bottom >= (8 * density).toInt()) }
            println("SOUND_LAYOUT widthDp=$widthDp fontScale=${context.resources.configuration.fontScale} card=${card.width}x${card.height} buttons=${buttons.map { "${it.width}x${it.height}" }}")
        }
    }
}

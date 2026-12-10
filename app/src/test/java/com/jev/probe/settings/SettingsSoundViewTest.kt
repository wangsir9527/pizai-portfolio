package com.jev.probe.settings

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.Switch
import android.widget.SeekBar
import android.widget.TextView
import com.jev.probe.SettingsActivity
import com.jev.probe.pet.sound.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.junit.After
import org.junit.Before

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsSoundViewTest {
    @Before fun main() { Dispatchers.setMain(StandardTestDispatcher()) }
    @After fun reset() { Dispatchers.resetMain() }
    private fun views(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { views(view.getChildAt(it)) } else emptyList()
    private fun button(activity: SettingsActivity, text: String): Button {
        val match = views(activity.window.decorView).filterIsInstance<Button>().find { it.text.toString() == text }
        assertNotNull("Sound card must expose native button: $text", match)
        return requireNotNull(match)
    }
    private fun build(settings: AppSettings): SettingsActivity {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).create().start().resume().get()
        SettingsActivity::class.java.getDeclaredField("appSettings").apply { isAccessible = true }.set(activity, settings)
        SettingsActivity::class.java.getDeclaredMethod("buildSettings", SettingsDraft::class.java,
            AppSettingsDraft::class.java, Boolean::class.javaPrimitiveType, String::class.java).apply { isAccessible = true }
            .invoke(activity, SettingsLocalDataPresentation.blankModelDraft(), settings.currentDraft(), false, null)
        // Startup IO remains queued on the test dispatcher; the view consumes synthetic drafts.
        return activity
    }
    @Test fun realCardMapsThreePreviewsUsesUnsavedVolumeAndMuteDoesNotSaveModelDrafts() {
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences(AppSettings.PREFS_NAME, 0)
        val settings = AppSettings(context)
        val audio = SoundTestHardware(context)
        val activity = build(settings)
        val all = views(activity.window.decorView)
        val switches = all.filterIsInstance<Switch>()
        assertEquals(3, switches.size)
        assertFalse(switches.first { it.text == "互动猫叫" }.isChecked)
        assertFalse(switches.first { it.text == "偶尔主动叫" }.isChecked)
        val volume = all.filterIsInstance<SeekBar>().first { it.max == 100 }
        volume.progress = 0
        button(activity, "试听轻招呼").performClick()
        assertTrue(audio.plays.isEmpty())
        volume.progress = 73
        listOf("试听轻招呼", "试听亲昵", "试听轻抗议").forEach { label ->
            button(activity, label).performClick()
            shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        }
        assertEquals(listOf(PetSoundId.GREETING, PetSoundId.AFFECTION, PetSoundId.PROTEST), audio.plays.map { it.first })
        assertTrue(audio.plays.all { it.second == 0.73f })
        all.filterIsInstance<android.widget.EditText>().first().setText("https://unsaved.invalid")
        val before = prefs.all
        switches.first { it.text == "一键静音（立即生效）" }.performClick()
        assertFalse(audio.audible)
        assertEquals(before + ("pet_sound_muted" to true), prefs.all)
        assertEquals(20, settings.petSound.volumePercent)
        button(activity, "试听亲昵").performClick()
        assertEquals(3, audio.plays.size)
        android.app.Activity::class.java.getDeclaredMethod("onPause").apply { isAccessible = true }.invoke(activity)
    }
}

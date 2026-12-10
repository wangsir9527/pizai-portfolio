package com.jev.probe.pet.voice

import com.jev.probe.capture.installCaptureOverlayMenu
import com.jev.probe.pet.overlay.*
import org.junit.Assert.*
import org.junit.Test

class VoiceMenuEntryTest {
    @Test fun `voice action closes analysis panel before opening separate conversation`() {
        val surface = FakeContentWindowSurface()
        val panel = ReplyPanelController(surface, FakeBubbleScheduler())
        var press: (() -> Unit)? = null
        var action: ((PetMenuAction) -> Unit)? = null
        var voice = 0; var analyses = 0
        installCaptureOverlayMenu(panel, { press = it }, { action = it },
            { analyses++ }, {}, {}, {}, {}, openVoiceChat = { assertFalse(surface.isAttached); voice++ })
        press!!.invoke()
        assertTrue((panel.currentModel as ContentWindowModel.Menu).actions.contains(PetMenuAction.VOICE_CHAT))
        action!!.invoke(PetMenuAction.VOICE_CHAT)
        assertEquals(1, voice); assertEquals(0, analyses)
        press!!.invoke(); action!!.invoke(PetMenuAction.ANALYZE)
        assertEquals(1, analyses); assertEquals(1, voice)
    }
}

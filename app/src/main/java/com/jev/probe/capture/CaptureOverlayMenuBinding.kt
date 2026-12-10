package com.jev.probe.capture

import com.jev.probe.pet.overlay.PetMenuAction
import com.jev.probe.pet.overlay.ReplyPanelController

/** The sole production installer for the pet long-press and content-window menu callbacks. */
internal fun installCaptureOverlayMenu(
    panel: ReplyPanelController,
    installLongPress: (handler: () -> Unit) -> Unit,
    installMenuAction: (handler: (PetMenuAction) -> Unit) -> Unit,
    manualAnalyze: () -> Unit,
    manualOcr: () -> Unit,
    saveContact: () -> Unit,
    openSettings: () -> Unit,
    hideOnce: () -> Unit,
    openVoiceChat: () -> Unit
) {
    installLongPress(panel::showMenu)
    installMenuAction { action ->
        when (action) {
            PetMenuAction.ANALYZE -> { panel.close(); manualAnalyze() }
            PetMenuAction.VOICE_CHAT -> { panel.close(); openVoiceChat() }
            PetMenuAction.OCR_ONCE -> { panel.close(); manualOcr() }
            PetMenuAction.SAVE_CONTACT -> { panel.close(); saveContact() }
            PetMenuAction.SETTINGS -> { panel.close(); openSettings() }
            PetMenuAction.HIDE_ONCE -> hideOnce()
            PetMenuAction.CANCEL -> panel.dismissMenu()
        }
    }
}

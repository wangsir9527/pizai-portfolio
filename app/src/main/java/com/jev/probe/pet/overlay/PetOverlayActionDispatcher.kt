package com.jev.probe.pet.overlay

import android.util.Log
import com.jev.probe.pet.core.ActionRequestId
import com.jev.probe.pet.core.PetAction
import com.jev.probe.pet.runtime.ApprovedDispatch
import com.jev.probe.pet.runtime.ExecutionReceipt
import com.jev.probe.pet.runtime.PetActionDispatcher
import com.jev.probe.pet.runtime.ReceiptFailureReason
import com.jev.probe.pet.runtime.ReceiptSurface
import com.jev.probe.pet.skills.PetSkillRegistry
import com.jev.probe.pet.skills.builtin.ConversationCandidatePresenter
import com.jev.probe.pet.skills.builtin.ConversationSkill
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only runtime-sealed approvals may reach a WindowManager side effect. */
class PetOverlayActionDispatcher(private val host: PetOverlayHost,
    private val panel: ReplyPanelController,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val logFailure: (String, String) -> Unit = { stage, reason ->
        Log.w("PET_OVERLAY", "stage=$stage result=failed reason=$reason")
    },
    private val skills: PetSkillRegistry = PetSkillRegistry(ConversationSkill(
        ConversationCandidatePresenter(panel::showCandidates)))
) : PetActionDispatcher {
    private data class Recorded(val fingerprint: String, val receipt: ExecutionReceipt)
    private val recent = object : LinkedHashMap<ActionRequestId, Recorded>(256, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ActionRequestId, Recorded>?) = size > 256
    }

    override suspend fun dispatch(approved: ApprovedDispatch): ExecutionReceipt = withContext(mainDispatcher) {
        val request = approved.request
        val fingerprint = fingerprint(request.action)
        recent[request.id]?.let { previous ->
            return@withContext if (previous.fingerprint == fingerprint) previous.receipt
            else ExecutionReceipt.Failed(request.id, request.action.type, ReceiptFailureReason.DUPLICATE)
        }
        val receipt = try {
            val presents = request.action != PetAction.HidePetBubble &&
                (request.action !is PetAction.SetOverlayPresence || request.action.visible)
            if (!approved.isStillCurrent() || (presents && !host.canPresent)) {
                ExecutionReceipt.Failed(request.id, request.action.type, ReceiptFailureReason.STALE_CONTEXT)
            } else if (request.action is PetAction.ShowReplyCandidates) {
                // Capture feedback can arrive while this approved action waits for the UI thread.
                if (!panel.canShowCandidates)
                    ExecutionReceipt.Failed(request.id, request.action.type, ReceiptFailureReason.STALE_CONTEXT)
                else skills.executeConversation(approved)
            } else {
                val surface = when (val action = request.action) {
                    is PetAction.PlayAnimation -> {
                        check(host.isAttached) { "Pet window unavailable" }
                        host.play(action.animation)
                        ReceiptSurface.PET
                    }
                    is PetAction.ShowPetBubble -> {
                        panel.showPetBubble(action.text, action.style)
                        ReceiptSurface.BUBBLE
                    }
                    PetAction.HidePetBubble -> {
                        panel.hidePetBubble()
                        ReceiptSurface.BUBBLE
                    }
                    is PetAction.SetOverlayPresence -> {
                        host.setPresence(action.visible, action.expanded)
                        ReceiptSurface.OVERLAY
                    }
                    PetAction.OpenReplyPanel -> {
                        panel.openRetainedCandidates()
                        ReceiptSurface.REPLY_PANEL
                    }
                    is PetAction.ShowReplyCandidates -> error("Conversation skill branch already handled")
                    is PetAction.RequestConfirmation -> {
                        panel.showConfirmation(request.id, action.description)
                        ReceiptSurface.CONFIRMATION
                    }
                }
                ExecutionReceipt.Succeeded(request.id, request.action.type, surface = surface, count = 1)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            logFailure("dispatch", error.javaClass.simpleName)
            ExecutionReceipt.Failed(request.id, request.action.type, ReceiptFailureReason.DISPATCH_ERROR)
        }
        recent[request.id] = Recorded(fingerprint, receipt)
        receipt
    }

    private fun fingerprint(action: PetAction): String = MessageDigest.getInstance("SHA-256")
        .digest((action.javaClass.name + ':' + action.toString()).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

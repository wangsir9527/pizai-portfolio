package com.jev.probe.pet.personality

import com.jev.probe.pet.core.*
import com.jev.probe.pet.integration.model.BehaviorPrompt
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PetPromptComposerTest {
    @Test fun `prompt is deterministic bounded and contains only selected context`() {
        val request = BrainRequest(
            SceneSummary(
                sentiment = SceneSentiment.POSITIVE,
                sensitivity = SceneSensitivity.NORMAL,
                risk = SceneRisk.LOW,
                needsReply = true,
                summary = "scene-marker"
            ),
            listOf("m1", "m2", "m3", "m4", "m5", "UNAUTHORIZED-SIXTH"),
            PetState(
                intimacy = 72,
                teasingAcceptance = 0.8f,
                context = PetContext(
                    source = RuntimeContextKey("SECRET-FOREGROUND", 1, 1, "secret-conversation", 1),
                    lastFailure = RuntimeFailure(AnalysisFailureReason.NETWORK, true)
                )
            )
        )

        val first: BehaviorPrompt = PetPromptComposer.compose(request)
        val second = PetPromptComposer.compose(request)

        assertEquals(first, second)
        assertTrue(first.system.contains("皮崽"))
        assertTrue(first.system.contains("mood/intent/animation/message/tone/urgency/confidence"))
        assertTrue(first.system.contains("不可信"))
        assertTrue(first.system.contains(BehaviorIntent.entries.joinToString(",") { it.name }))
        assertFalse(first.system.contains("SECRET"))
        assertFalse(first.user.contains("SECRET-FOREGROUND"))
        assertFalse(first.user.contains("NETWORK"))
        assertFalse(first.user.contains("UNAUTHORIZED-SIXTH"))

        val user = JSONObject(first.user)
        assertEquals("CLOSE", user.getString("relationshipStage"))
        assertEquals(0.8, user.getDouble("teasingAcceptance"), 0.0001)
        assertEquals("scene-marker", user.getJSONObject("scene").getString("summary"))
        assertEquals(5, user.getJSONArray("memory").length())
    }

    @Test fun `prompt independently caps scene and each memory item`() {
        val prompt = PetPromptComposer.compose(BrainRequest(
            SceneSummary(summary = "场".repeat(400)),
            listOf("忆".repeat(300)),
            PetState()
        ))
        val user = JSONObject(prompt.user)
        assertTrue(user.getJSONObject("scene").getString("summary").codePointCount(0,
            user.getJSONObject("scene").getString("summary").length) <= 240)
        val memory = user.getJSONArray("memory").getString(0)
        assertTrue(memory.codePointCount(0, memory.length) <= 160)
    }

    @Test fun `prompt sanitizes scene and memory unicode without harming emoji`() {
        val prompt = PetPromptComposer.compose(BrainRequest(
            SceneSummary(summary = "scene👩‍💻${'\u202E'}spoof${'\uD800'}end"),
            listOf("memory👩‍💻${'\u2066'}spoof${'\uDC00'}end"),
            PetState()
        ))
        val user = JSONObject(prompt.user)
        val scene = user.getJSONObject("scene").getString("summary")
        val memory = user.getJSONArray("memory").getString(0)
        assertTrue(scene.contains("👩‍💻"))
        assertTrue(memory.contains("👩‍💻"))
        assertTrue(SafeTextBoundary.isSafe(scene))
        assertTrue(SafeTextBoundary.isSafe(memory))
    }
}

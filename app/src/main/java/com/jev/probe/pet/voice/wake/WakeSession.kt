package com.jev.probe.pet.voice.wake

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

enum class WakePhase { OFF, ARMED, PREPARING, LISTENING, READY, ERROR }
data class WakeState(val phase: WakePhase = WakePhase.OFF, val owner: String? = null,
    val message: String = "待命已关闭")

/** Memory-only consent and acknowledgements. A stopped generation can never change a newer one. */
class WakeSession(private val clock: () -> Long = { android.os.SystemClock.elapsedRealtime() }) {
    private val mutable = MutableStateFlow(WakeState())
    val state: StateFlow<WakeState> = mutable.asStateFlow()
    private var deadline = 0L
    private var ticket: String? = null

    @Synchronized fun issueStart(): String? {
        if (state.value.phase !in setOf(WakePhase.OFF, WakePhase.ERROR)) return null
        val owner = UUID.randomUUID().toString()
        ticket = null
        deadline = clock() + 30_000
        mutable.value = WakeState(WakePhase.ARMED, owner, "正在开启亮屏待命")
        return owner
    }

    @Synchronized fun claimStart(owner: String): Boolean {
        expire(owner)
        if (!matches(owner, WakePhase.ARMED)) return false
        mutable.value = WakeState(WakePhase.PREPARING, owner, "正在准备呼叫")
        return true
    }

    @Synchronized fun listening(owner: String): Boolean {
        if (!matches(owner, WakePhase.PREPARING)) return false
        mutable.value = WakeState(WakePhase.LISTENING, owner, "耳朵竖好了，喊声“皮崽”试试")
        return true
    }

    @Synchronized fun hit(owner: String): String? {
        if (!matches(owner, WakePhase.LISTENING)) return null
        ticket = UUID.randomUUID().toString()
        deadline = clock() + 60_000
        mutable.value = WakeState(WakePhase.READY, owner, "听见啦，正在转入聊天；未打开时请点通知")
        return ticket
    }

    @Synchronized fun consumeWake(value: String): Boolean {
        state.value.owner?.let(::expire)
        if (state.value.phase != WakePhase.READY || ticket == null || ticket != value) return false
        ticket = null
        mutable.value = state.value.copy(phase = WakePhase.OFF, message = "已转入聊天，待命已结束")
        return true
    }

    @Synchronized fun discardWake(value: String): Boolean {
        if (state.value.phase != WakePhase.READY || ticket != value) return false
        return end(requireNotNull(state.value.owner), "呼叫已取消，重新开启后再试")
    }

    @Synchronized fun end(owner: String, message: String = "待命已关闭"): Boolean {
        if (state.value.owner != owner || state.value.phase in setOf(WakePhase.OFF, WakePhase.ERROR)) return false
        ticket = null
        mutable.value = WakeState(WakePhase.OFF, owner, message)
        return true
    }

    @Synchronized fun fail(owner: String, message: String): Boolean {
        if (state.value.owner != owner || state.value.phase in setOf(WakePhase.OFF, WakePhase.ERROR)) return false
        ticket = null
        mutable.value = WakeState(WakePhase.ERROR, owner, message)
        return true
    }

    @Synchronized fun expire(owner: String): Boolean {
        if (state.value.owner != owner || state.value.phase !in setOf(WakePhase.ARMED, WakePhase.READY) || clock() < deadline) return false
        return end(owner, "等待已结束，重新开启后再呼叫")
    }

    @Synchronized fun stop() {
        ticket = null
        mutable.value = WakeState()
    }

    private fun matches(owner: String, phase: WakePhase) = state.value.owner == owner && state.value.phase == phase
}

object WakeRuntime { val session = WakeSession() }

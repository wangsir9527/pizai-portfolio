package com.jev.probe.capture

import com.jev.probe.pet.memory.CaptureRecovery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal sealed interface CaptureRegistration

private class CaptureRegistrationTicket(
    private val identity: Any,
    private val version: Long
) : CaptureRegistration {
    fun matches(currentIdentity: Any?, currentVersion: Long): Boolean =
        identity === currentIdentity && version == currentVersion
}

/** The single process-wide gate that owns capture startup and writer shutdown. */
internal class CaptureRuntimeFence<S : Any>(
    private val stopAndJoin: suspend (S) -> Unit,
    private val processScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
) {
    private val state = Any()
    private val startSerial = Mutex()
    private var serviceIdentity: Any? = null
    private var serviceVersion = 0L
    private var freshFactory: (suspend () -> S)? = null
    private var afterInstalled: ((S) -> Unit)? = null
    private var enabled: (() -> Boolean)? = null
    private var startupReady = false
    private var startInProgress = false
    private var blockedReason: BlockedReason? = null
    private var resumeRegistration: CaptureRegistrationTicket? = null
    private var resumeWasRunning = false
    private var userStopPending: S? = null
    private val trackedStops = linkedSetOf<Deferred<Unit>>()

    @Volatile
    var current: S? = null
        private set

    suspend fun registerService(
        identity: Any,
        enabled: () -> Boolean,
        afterInstalled: (S) -> Unit = {},
        startFresh: suspend () -> S
    ): CaptureRegistration {
        val registration = synchronized(state) {
            serviceVersion++
            serviceIdentity = identity
            this.enabled = enabled
            this.afterInstalled = afterInstalled
            freshFactory = startFresh
            startupReady = false
            CaptureRegistrationTicket(identity, serviceVersion)
        }
        drainCurrentForReconnect()
        return registration
    }

    fun unregisterService(identity: Any) {
        val completion = synchronized(state) {
            if (serviceIdentity !== identity) return
            serviceVersion++
            serviceIdentity = null
            freshFactory = null
            afterInstalled = null
            enabled = null
            startupReady = false
            current.also { current = null }?.let(::createTrackedStopLocked)
        }
        completion?.start()
    }

    internal fun currentRegistration(): CaptureRegistration? = synchronized(state) {
        currentRegistrationLocked()
    }

    /** Marks the registered service's prerequisite sequence complete, then starts if enabled. */
    suspend fun completeStartupAndStart(registration: CaptureRegistration): S? {
        currentCoroutineContext().ensureActive()
        val ticket = registration as? CaptureRegistrationTicket ?: return null
        val mayStart = synchronized(state) {
            if (!ticket.matches(serviceIdentity, serviceVersion)) return@synchronized false
            if (blockedReason == BlockedReason.CLEARED) return@synchronized false
            startupReady = true
            if (blockedReason == BlockedReason.WIPE) {
                if (enabled?.invoke() == true) {
                    resumeRegistration = ticket
                    resumeWasRunning = true
                }
                return@synchronized false
            }
            blockedReason == null
        }
        if (!mayStart) return null
        return startIfAllowed(ticket)
    }

    /** User enable may start only after the registered service completed every startup gate. */
    suspend fun startEnabledIfReady(): S? {
        val registration = synchronized(state) {
            if (!startupReady) return@synchronized null
            val currentRegistration = currentRegistrationLocked() ?: return@synchronized null
            if (blockedReason == BlockedReason.WIPE) {
                if (enabled?.invoke() == true) {
                    resumeRegistration = currentRegistration
                    resumeWasRunning = true
                }
                return@synchronized null
            }
            currentRegistration.takeIf { blockedReason == null }
        }
        return startIfAllowed(registration ?: return null)
    }

    suspend fun stopForUserDisable() {
        try {
            drainForUserDisable()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { drainForUserDisable() }
            throw cancelled
        }
    }

    private suspend fun startIfAllowed(expectedRegistration: CaptureRegistrationTicket): S? {
        synchronized(state) {
            if (blockedReason != null) return null
            if (!startupReady) return null
            if (!expectedRegistration.matches(serviceIdentity, serviceVersion)) return null
            current?.let { return it }
        }
        return startSerial.withLock {
            stopPendingUserSession()
            awaitTrackedStops()
            val plan = synchronized(state) {
                if (blockedReason != null) return@withLock null
                if (!startupReady) return@withLock null
                if (!expectedRegistration.matches(serviceIdentity, serviceVersion)) {
                    return@withLock null
                }
                current?.let { return@withLock it }
                val identity = serviceIdentity ?: return@withLock null
                val factory = freshFactory ?: return@withLock null
                if (enabled?.invoke() != true) return@withLock null
                startInProgress = true
                StartPlan(identity, serviceVersion, factory, checkNotNull(afterInstalled))
            }
            val created = try {
                plan.factory()
            } finally {
                synchronized(state) { startInProgress = false }
            }
            try {
                currentCoroutineContext().ensureActive()
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) { awaitStop(created) }
                throw cancelled
            }
            val installed = synchronized(state) {
                if (serviceIdentity === plan.identity && serviceVersion == plan.version &&
                    blockedReason == null && enabled?.invoke() == true && current == null) {
                    current = created
                    true
                } else {
                    false
                }
            }
            if (!installed) {
                val rejectedByUserDisable = synchronized(state) {
                    val userDisabledThisStart =
                        serviceIdentity === plan.identity && serviceVersion == plan.version &&
                            blockedReason == null && enabled?.invoke() != true && current == null
                    if (userDisabledThisStart) {
                        check(userStopPending == null)
                        userStopPending = created
                    }
                    userDisabledThisStart
                }
                if (rejectedByUserDisable) stopPendingUserSession() else awaitStop(created)
                return@withLock null
            }
            val stillCurrent = synchronized(state) {
                serviceIdentity === plan.identity && serviceVersion == plan.version &&
                    blockedReason == null && current === created
            }
            if (!stillCurrent) return@withLock null
            try {
                plan.afterInstalled(created)
                created
            } catch (failure: Exception) {
                synchronized(state) { if (current === created) current = null }
                awaitStop(created)
                throw failure
            }
        }
    }

    suspend fun stopForWipe(): Boolean {
        val wasRunning = synchronized(state) {
            if (blockedReason == null) {
                blockedReason = BlockedReason.WIPE
                resumeRegistration = currentRegistrationLocked()
                resumeWasRunning = current != null || startInProgress
            }
            resumeWasRunning
        }
        try {
            drainForWipe()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { drainForWipe() }
            throw cancelled
        }
        return wasRunning
    }

    suspend fun abortBeforePending(): CaptureRecovery = resumeAfterKnowledge()

    suspend fun completeKnowledgeWipe(): CaptureRecovery = resumeAfterKnowledge()

    fun keepBlocked(
        modelCleared: Boolean = false,
        preserveKnowledgeRecovery: Boolean = false
    ) {
        synchronized(state) {
            blockedReason = if (modelCleared) BlockedReason.CLEARED else BlockedReason.WIPE
            if (modelCleared || !preserveKnowledgeRecovery) clearRecoveryProof()
        }
    }

    suspend fun onModelConfigured(): CaptureRecovery {
        val registration = synchronized(state) {
            if (blockedReason != BlockedReason.CLEARED) return CaptureRecovery.LEFT_STOPPED
            blockedReason = null
            startupReady = true
            currentRegistrationLocked().takeIf { enabled?.invoke() == true }
        }
        return restartFresh(registration ?: return CaptureRecovery.NOT_RUNNING)
    }

    private suspend fun drainCurrentForReconnect() {
        try {
            startSerial.withLock {
                stopPendingUserSession()
                val session = synchronized(state) { current.also { current = null } }
                if (session != null) awaitStop(session)
                awaitTrackedStops()
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                startSerial.withLock {
                    stopPendingUserSession()
                    val session = synchronized(state) { current.also { current = null } }
                    if (session != null) awaitStop(session)
                    awaitTrackedStops()
                }
            }
            throw cancelled
        } catch (failure: Exception) {
            synchronized(state) { blockedReason = BlockedReason.WIPE }
            throw failure
        }
    }

    private suspend fun drainForWipe() = startSerial.withLock {
        stopPendingUserSession()
        val session = synchronized(state) { current.also { current = null } }
        if (session != null) awaitStop(session)
        awaitTrackedStops()
    }

    private suspend fun drainForUserDisable() = startSerial.withLock {
        synchronized(state) {
            if (userStopPending == null) {
                userStopPending = current.also { current = null }
            }
        }
        stopPendingUserSession()
        awaitTrackedStops()
    }

    private suspend fun stopPendingUserSession() {
        val session = synchronized(state) { userStopPending } ?: return
        stopAndJoin(session)
        synchronized(state) {
            if (userStopPending === session) userStopPending = null
        }
    }

    private suspend fun resumeAfterKnowledge(): CaptureRecovery {
        val restartRegistration = synchronized(state) {
            if (blockedReason == BlockedReason.CLEARED) {
                clearRecoveryProof()
                return CaptureRecovery.LEFT_STOPPED
            }
            val sameService = resumeRegistration?.matches(serviceIdentity, serviceVersion) == true
            val restart = resumeWasRunning && sameService && enabled?.invoke() == true
            blockedReason = null
            if (restart) {
                resumeRegistration
            } else {
                clearRecoveryProof()
                null
            }
        }
        restartRegistration ?: return CaptureRecovery.NOT_RUNNING
        val recovery = restartFresh(restartRegistration)
        synchronized(state) {
            if (resumeRegistration === restartRegistration) clearRecoveryProof()
        }
        return recovery
    }

    private suspend fun restartFresh(registration: CaptureRegistrationTicket): CaptureRecovery = try {
        if (startIfAllowed(registration) == null) CaptureRecovery.NOT_RUNNING
        else CaptureRecovery.RESTARTED
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        CaptureRecovery.RESTART_FAILED
    }

    private fun trackStop(session: S): Deferred<Unit> {
        val completion = synchronized(state) { createTrackedStopLocked(session) }
        completion.start()
        return completion
    }

    private fun createTrackedStopLocked(session: S): Deferred<Unit> {
        val completion = processScope.async(start = CoroutineStart.LAZY) {
            stopAndJoin(session)
        }
        trackedStops += completion
        completion.invokeOnCompletion { failure ->
            if (failure == null) synchronized(state) { trackedStops -= completion }
        }
        return completion
    }

    private suspend fun awaitTrackedStops() {
        while (true) {
            val pending = synchronized(state) { trackedStops.toList() }
            if (pending.isEmpty()) return
            pending.forEach { awaitCompletion(it) }
        }
    }

    private suspend fun awaitStop(session: S) {
        try {
            awaitCompletion(trackStop(session))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            synchronized(state) { blockedReason = BlockedReason.WIPE }
            throw failure
        }
    }

    private fun clearRecoveryProof() {
        resumeRegistration = null
        resumeWasRunning = false
    }

    private fun currentRegistrationLocked(): CaptureRegistrationTicket? =
        serviceIdentity?.let { CaptureRegistrationTicket(it, serviceVersion) }

    private suspend fun awaitCompletion(completion: Deferred<Unit>) {
        try {
            completion.await()
        } catch (cancelled: CancellationException) {
            if (currentCoroutineContext().isActive) {
                throw StopProofFailure(cancelled)
            }
            try {
                withContext(NonCancellable) { completion.await() }
            } catch (stopCancelled: CancellationException) {
                throw StopProofFailure(stopCancelled)
            }
            throw cancelled
        }
    }

    private data class StartPlan<S>(
        val identity: Any,
        val version: Long,
        val factory: suspend () -> S,
        val afterInstalled: (S) -> Unit
    )

    private class StopProofFailure(cause: CancellationException) :
        IllegalStateException("Capture runtime stop did not complete", cause)

    private enum class BlockedReason { WIPE, CLEARED }
}

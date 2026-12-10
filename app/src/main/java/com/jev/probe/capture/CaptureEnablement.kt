package com.jev.probe.capture

import com.jev.probe.settings.CaptureEnabledWriteResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The only user command boundary that changes the persisted switch and capture lifetime. */
internal class CaptureEnablement<S : Any>(
    private val persistEnabled: (Boolean) -> CaptureEnabledWriteResult,
    private val captureFence: CaptureRuntimeFence<S>,
    private val stopKeepAlive: () -> Unit,
    private val ioDispatcher: CoroutineDispatcher
) {
    private val commands = Mutex()

    suspend fun setEnabled(enabled: Boolean): CaptureEnablementResult =
        withContext(NonCancellable) {
            commands.withLock {
                val write = try {
                    withContext(ioDispatcher) { persistEnabled(enabled) }
                } catch (_: Exception) {
                    return@withLock CaptureEnablementResult.SaveFailed
                }
                when (write) {
                    CaptureEnabledWriteResult.Blocked -> return@withLock CaptureEnablementResult.Blocked
                    CaptureEnabledWriteResult.Failed -> return@withLock CaptureEnablementResult.SaveFailed
                    CaptureEnabledWriteResult.Saved -> Unit
                }
                if (enabled) {
                    val runtime = runCatching { captureFence.startEnabledIfReady() }
                    if (runtime.isSuccess) {
                        CaptureEnablementResult.Applied(true, runtime.getOrNull() != null)
                    } else {
                        CaptureEnablementResult.RuntimeFailed(true)
                    }
                } else {
                    val stopped = runCatching { captureFence.stopForUserDisable() }
                    val keepAliveStopped = runCatching(stopKeepAlive)
                    if (stopped.isSuccess && keepAliveStopped.isSuccess) {
                        CaptureEnablementResult.Applied(false, false)
                    } else {
                        CaptureEnablementResult.RuntimeFailed(false)
                    }
                }
            }
        }
}

internal sealed interface CaptureEnablementResult {
    data class Applied(val enabled: Boolean, val runtimeActive: Boolean) : CaptureEnablementResult
    data class RuntimeFailed(val enabled: Boolean) : CaptureEnablementResult
    data object Blocked : CaptureEnablementResult
    data object SaveFailed : CaptureEnablementResult
}

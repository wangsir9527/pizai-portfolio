package com.jev.probe.capture

import android.content.Context

/** Independent idempotent stop boundary for a durable full-wipe intent. */
internal class KeepAliveControl(context: Context) {
    private val appContext = context.applicationContext

    fun stop() = KeepAliveService.stop(appContext)
}

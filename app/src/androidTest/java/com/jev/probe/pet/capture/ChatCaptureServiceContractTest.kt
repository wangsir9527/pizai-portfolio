package com.jev.probe.pet.capture

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.jev.probe.capture.ChatCaptureService
import com.jev.probe.capture.KeepAliveService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith

/** Device-only shell contract; runtime ownership is covered by the JVM fence tests. */
@RunWith(AndroidJUnit4::class)
class ChatCaptureServiceContractTest {
    @Suppress("DEPRECATION")
    @Test fun accessibility_shell_and_keepalive_registration_remain_unchanged() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val shell = Class.forName("com.google.android.accessibility.selecttospeak.SelectToSpeakService")
        assertEquals(ChatCaptureService::class.java, shell.superclass)
        val pm = context.packageManager
        val accessibility = pm.getServiceInfo(ComponentName(context, shell), PackageManager.GET_META_DATA)
        assertEquals(Manifest.permission.BIND_ACCESSIBILITY_SERVICE, accessibility.permission)
        assertFalse(pm.getServiceInfo(ComponentName(context, KeepAliveService::class.java), 0).exported)
    }
}

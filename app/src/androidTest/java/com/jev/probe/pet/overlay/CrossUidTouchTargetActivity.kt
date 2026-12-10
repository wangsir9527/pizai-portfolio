package com.jev.probe.pet.overlay

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.Bundle
import android.os.Process
import android.view.ViewGroup
import android.widget.Button
import androidx.core.content.ContextCompat

/** Test APK's separate-UID foreground button beneath the target app's real overlay. */
class CrossUidTouchTargetActivity : Activity() {
    private val nonce by lazy { intent.getStringExtra("nonce").orEmpty() }
    private val targetPackage by lazy { intent.getStringExtra("target").orEmpty() }
    private val closeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getStringExtra("nonce") == nonce) finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        require(nonce.isNotBlank() && targetPackage.isNotBlank())
        val button = Button(this).apply {
            text = "cross UID underlying button"
            setOnClickListener { sendEvent("click") }
        }
        setContentView(button, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT))
        val filter = IntentFilter(CLOSE_ACTION)
        ContextCompat.registerReceiver(this, closeReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        button.post {
            val bounds = Rect()
            if (button.getGlobalVisibleRect(bounds)) sendEvent("ready", bounds)
        }
    }

    override fun onDestroy() {
        unregisterReceiver(closeReceiver)
        super.onDestroy()
    }

    private fun sendEvent(kind: String, bounds: Rect? = null) {
        sendBroadcast(Intent(EVENT_ACTION).setPackage(targetPackage)
            .putExtra("nonce", nonce).putExtra("kind", kind).putExtra("uid", Process.myUid())
            .putExtra("left", bounds?.left ?: 0).putExtra("top", bounds?.top ?: 0)
            .putExtra("right", bounds?.right ?: 0).putExtra("bottom", bounds?.bottom ?: 0))
    }

    companion object {
        const val EVENT_ACTION = "com.jev.probe.test.CROSS_UID_TOUCH_EVENT"
        const val CLOSE_ACTION = "com.jev.probe.test.CLOSE_CROSS_UID_TOUCH_TARGET"
    }
}

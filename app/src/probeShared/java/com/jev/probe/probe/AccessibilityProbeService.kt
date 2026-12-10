package com.jev.probe.probe

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import java.lang.ref.WeakReference
import com.jev.probe.R

open class AccessibilityProbeService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private var runner: ProbeCaptureRunner? = null
    private var controller: ProbeManualCaptureController? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        runner?.cancel()
        controller?.cancel()
        runner = ProbeCaptureRunner(this, ProbeReportWriter(filesDir))
        controller = ProbeManualCaptureController(
            schedule = { delay, task -> main.postDelayed(task, delay) },
            capture = { target, done -> runner!!.capture(target, done) }
        )
        active = WeakReference(this)
    }

    /** Called only by the in-process probe UI after a human taps a capture button. */
    fun requestFromUi(target: TargetKind): CaptureStart {
        val currentController = controller ?: return CaptureStart.NOT_CONNECTED
        return try {
            if (currentController.request(target)) CaptureStart.STARTED else CaptureStart.BUSY
        } catch (e: Exception) {
            Log.e("JEVPROBE", "capture_start_failed type=${e.javaClass.simpleName}")
            CaptureStart.FAILED
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null && getString(R.string.probe_group) != "D")
            Log.i("JEVPROBE", "event=${event.eventType} package=${event.packageName}")
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (active?.get() === this) active = null
        main.removeCallbacksAndMessages(null)
        controller?.cancel()
        controller = null
        runner?.cancel()
        runner = null
        super.onDestroy()
    }

    enum class CaptureStart { STARTED, NOT_CONNECTED, BUSY, FAILED }

    companion object {
        private var active: WeakReference<AccessibilityProbeService>? = null
        fun activeService(): AccessibilityProbeService? = active?.get()
    }
}

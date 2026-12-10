package com.jev.probe.probe

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.jev.probe.R

class ProbeActivity : Activity() {
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        layout.addView(TextView(this).apply { text = "Probe ${getString(R.string.probe_group)}" })
        status = TextView(this)
        layout.addView(status)
        layout.addView(Button(this).apply {
            text = "打开无障碍设置"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        })
        // D is the current nodes-only experiment; A/B/C retain historical controls.
        val targets = if (getString(R.string.probe_group) == "D") listOf(TargetKind.WECHAT_WINDOWS)
            else listOf(TargetKind.WECHAT_CHAT, TargetKind.SYSTEM_SETTINGS)
        targets.forEach { target ->
            layout.addView(Button(this).apply {
                text = if (target == TargetKind.WECHAT_WINDOWS) "多窗口检测（不截图）"
                    else "采集 ${target.name} 统计"
                setOnClickListener {
                    status.text = when (AccessibilityProbeService.activeService()?.requestFromUi(target)
                        ?: AccessibilityProbeService.CaptureStart.NOT_CONNECTED) {
                        AccessibilityProbeService.CaptureStart.STARTED -> "8 秒后采集，请立即切换回目标页面；完成结果请查看 JEVPROBE 日志"
                        AccessibilityProbeService.CaptureStart.NOT_CONNECTED -> "服务未连接，请先在无障碍设置中启用当前 probe 服务"
                        AccessibilityProbeService.CaptureStart.BUSY -> "正在采集，请等待当前报告完成"
                        AccessibilityProbeService.CaptureStart.FAILED -> "采集未启动，请查看 JEVPROBE 日志"
                    }
                }
            })
        }
        setContentView(layout)
    }

    override fun onResume() {
        super.onResume()
        status.text = if (AccessibilityProbeService.activeService() == null)
            "服务未连接，请先在无障碍设置中启用当前 probe 服务"
        else "服务已连接。选择目标后，请在 8 秒内切回对应页面"
    }
}

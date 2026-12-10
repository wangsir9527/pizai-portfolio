package com.jev.probe.capture.input

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.MainThread
import com.jev.probe.capture.pipeline.WindowIdentity

class AccessibilityChatInputPort(
    private val service: AccessibilityService,
    private val clipboard: ClipboardManager,
    private val allowedWindow: () -> WindowIdentity?
) : ChatInputPort {
    private val search = EditableNodeSearch<AccessibilityNodeInfo>(
        childCount = { it.childCount },
        child = { node, index -> node.getChild(index) },
        isEditable = { it.isEditable },
        release = ::release
    )

    @MainThread override fun currentWindow(): WindowIdentity? {
        val root = service.rootInActiveWindow ?: return null
        return try { root.identity() } finally { release(root) }
    }

    @MainThread override fun setText(text: String): Boolean = withEditable { edit ->
        edit.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) })
    } ?: false

    @MainThread override fun focusInput(): Boolean =
        withEditable { it.performAction(AccessibilityNodeInfo.ACTION_CLICK) } ?: false

    @MainThread override fun clearInput(): Boolean = setText("")

    @MainThread override fun paste(): Boolean =
        withEditable { it.performAction(AccessibilityNodeInfo.ACTION_PASTE) } ?: false

    @MainThread override fun readText(): String? = withEditable { edit ->
        runCatching { edit.refresh() }
        edit.text?.toString()
    }

    @MainThread override fun copyToClipboard(text: String) {
        val expected = allowedWindow() ?: return
        if (currentWindow() == expected && allowedWindow() == expected) {
            clipboard.setPrimaryClip(ClipData.newPlainText("", text))
        }
    }

    private fun <R> withEditable(action: (AccessibilityNodeInfo) -> R): R? {
        val expected = allowedWindow() ?: return null
        val root = service.rootInActiveWindow ?: return null
        val matches = try { root.identity() == expected } catch (error: Throwable) {
            release(root)
            throw error
        }
        if (!matches) {
            release(root)
            return null
        }
        return search.withEditable(root) { edit ->
            if (currentWindow() != expected || allowedWindow() != expected) null else action(edit)
        }
    }

    private fun AccessibilityNodeInfo.identity(): WindowIdentity? =
        packageName?.toString()?.let { WindowIdentity(it, windowId) }

    @Suppress("DEPRECATION")
    private fun release(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < 33) node.recycle()
    }
}

package com.google.android.accessibility.selecttospeak

import com.jev.probe.capture.ChatCaptureService

/**
 * Historical upstream compatibility name; this is our service, not a Google service.
 * Upstream reported readable WeChat 8.0.78 nodes, but the October 2026 four-group
 * comparison on OnePlus Android 16 / WeChat 8.0.74 found no benefit from this name.
 * All logic lives in [ChatCaptureService]; only the registered class name differs.
 *
 * Retained pending an explicit configuration decision: renaming the component
 * changes the user's enabled accessibility-service identity and needs re-enabling.
 */
class SelectToSpeakService : ChatCaptureService()

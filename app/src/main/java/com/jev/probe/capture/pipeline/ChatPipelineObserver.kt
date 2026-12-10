package com.jev.probe.capture.pipeline

interface ChatPipelineObserver {
    fun onSnapshot(envelope: ChatSnapshotEnvelope) = Unit
    fun onAnalysis(update: AnalysisUpdate) = Unit
    fun onNavigationInvalidated(windowEpoch: Long) = Unit

    data object None : ChatPipelineObserver
}

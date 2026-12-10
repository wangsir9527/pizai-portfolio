package com.jev.probe.capture

import android.accessibilityservice.AccessibilityService
import android.content.ClipboardManager
import android.content.Context
import android.content.ClipData
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.jev.probe.capture.adapter.*
import com.jev.probe.capture.input.*
import com.jev.probe.capture.ocr.*
import com.jev.probe.capture.pipeline.*
import com.jev.probe.capture.source.*
import com.jev.probe.core.kb.ContextBuilder
import com.jev.probe.jev.JudgeClient
import com.jev.probe.jev.ReplyClient
import com.jev.probe.pet.core.*
import com.jev.probe.pet.integration.chat.*
import com.jev.probe.pet.integration.model.*
import com.jev.probe.pet.memory.ContextHistorySettings
import com.jev.probe.pet.memory.KnowledgeRepository
import com.jev.probe.pet.memory.PetMemoryRepository
import com.jev.probe.pet.overlay.*
import com.jev.probe.pet.sound.PetSoundCoordinator
import com.jev.probe.pet.sound.PetSoundSession
import com.jev.probe.pet.sound.PetSoundId
import com.jev.probe.pet.personality.PersonalityPolicy
import com.jev.probe.pet.runtime.*
import com.jev.probe.settings.AppSettings
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

/** The only Android composition root for the capture pipeline. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatCaptureComposition(
    private val service: AccessibilityService,
    private val appSettings: AppSettings,
    private val modelEndpoints: ModelEndpointProvider,
    private val knowledge: KnowledgeRepository,
    petMemory: PetMemoryRepository,
    memorySummaryLoader: MemorySummaryLoader,
    observer: ChatPipelineObserver = ChatPipelineObserver.None
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val captureDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val httpDispatcher = Dispatchers.IO.limitedParallelism(4)
    private val ioDispatcher = Dispatchers.IO
    private val petEventDispatcher = Dispatchers.Default.limitedParallelism(1)
    private val shutdownScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val startLock = Mutex()
    private val petIds = PetIdGenerator { UUID.randomUUID().toString() }
    private val petClock = PetClock { Instant.now() }
    private lateinit var scanLoop: CaptureScanLoop<AccessibilityNodeInfo>
    private val adapters = ChatAdapterRegistry(listOf(WeChatAdapter(), QQAdapter(), XAdapter(), FeishuAdapter()))
    private val policy: AccessibilityEventPolicy
    private fun canAttachOverlay() = Settings.canDrawOverlays(service)
    private val settings = object : ChatCaptureSettings {
        override val enabled get() = appSettings.enabled
        override val canPresentResults get() = canAttachOverlay()
        override val autoAnalyze get() = appSettings.autoAnalyze
        override val ocrFallback get() = appSettings.ocrFallback
        override val ocrAutoAnalyze get() = appSettings.ocrAutoAnalyze
        override val relationship get() = appSettings.relationship
        override fun hasKey() = modelEndpoints.endpoint(ModelRoute.JUDGE).key.isNotBlank()
        override fun isAllowed(title: String?) = appSettings.isAllowed(title)
    }
    private val judgeClient = JudgeClient(modelEndpoints)
    private val replyClient = ReplyClient(
        modelEndpoints,
        contextHistoryCount = { appSettings.contextHistoryCount }
    )
    private val contextBuilder = ContextBuilder(knowledge)
    private val ocrEngine = MlKitOcr()
    private lateinit var flow: ChatCaptureFlow
    private lateinit var analysis: ConversationAnalysisCoordinator
    private val ocr: OcrCaptureCoordinator
    private val fill: InputFillExecutor
    private val accessibilitySource: AccessibilityEventSource
    private val petGate: ActiveConversationGate
    private val petRuntime: PetRuntime
    private val petBrain: ChatBrainCoordinator
    private val petEvents: ChatEventSource
    private val presenceModes: PresenceModeSynchronizer
    private lateinit var petOverlayHost: PetOverlayHost
    private val panel: ReplyPanelController
    private val petSurface: AndroidPetWindowSurface
    private val contentSurface: AndroidContentWindowSurface
    private val captureUi: PetCaptureUiAdapter
    private val boundsWatcher: OverlayBoundsWatcher
    private val sceneObserver: AndroidPetSceneObserver
    private val petActivity: PetActivityCoordinator
    private val petSound: PetSoundCoordinator
    private var foregroundPackage: String? = null
    private val shutdownGuard = Any()
    private var shutdownCompletion: Deferred<Unit>? = null
    val petDispatcher: PetOverlayActionDispatcher
    var onSaveContact: (() -> Unit)? = null
    @Volatile private var started = false
    @Volatile private var closed = false

    init {
        val density = service.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt().coerceAtLeast(1)
        val spriteSize = dp(64)
        val handler = Handler(Looper.getMainLooper())
        val frameScheduler = FrameScheduler { delay, block ->
            val runnable = Runnable(block)
            handler.postDelayed(runnable, delay)
            ScheduledFrame { handler.removeCallbacks(runnable) }
        }
        petSurface = AndroidPetWindowSurface(service, spriteSize, dp(6))
        val bounds = AndroidAvailableBoundsProvider(service, petSurface::visibleFrameBottomPx)
        val resolver = OverlayBoundsResolver(dp(8), dp(40), SpriteEnvelope.footYRatio, dp(48))
        contentSurface = AndroidContentWindowSurface(service, bounds, resolver,
            { petOverlayHost.currentPlacement }, { appSettings.overlayOpacity / 100f })
        panel = ReplyPanelController(
            contentSurface,
            frameScheduler,
            eventId = { EventId(petIds.next()) },
            now = petClock::now,
            onBubbleDismissed = ::submitPetEvent
        )
        petOverlayHost = PetOverlayHost(petSurface, panel, resolver, bounds,
            AppSettingsPetPositionStore(appSettings, spriteSize), spriteSize,
            frameScheduler, SystemClock::uptimeMillis,
            { reason -> Log.w("PET_OVERLAY", "stage=motion result=failed reason=$reason") },
            ambientMarginPx = dp(8), ambientEdgeTravelPx = dp(32), ambientInputReservePx = dp(112))
        petActivity = PetActivityCoordinator(petOverlayHost, frameScheduler,
            SystemClock::uptimeMillis, Random::nextFloat)
        petSound = PetSoundCoordinator(petOverlayHost, PetSoundSession.get(service), appSettings, frameScheduler)
        sceneObserver = AndroidPetSceneObserver(service, adapters.packages(),
            { appSettings.petPresenceMode }, { appSettings.petFixedPosition },
            { appSettings.enabled }, ::canAttachOverlay, ::recheckCurrent)
        policy = AccessibilityEventPolicy(adapters.packages(), service.packageName,
            sceneObserver.homePackages)
        boundsWatcher = OverlayBoundsWatcher(bounds) {
            if (!closed) runCatching {
                petOverlayHost.onBoundsChanged()
                observePetScene(foregroundPackage)
            }
                .onFailure { Log.w("PET_OVERLAY", "stage=bounds result=failed reason=${it.javaClass.simpleName}") }
        }
        boundsWatcher.prime()
        petSurface.onAvailableBoundsChanged = boundsWatcher::signal
        petDispatcher = PetOverlayActionDispatcher(petOverlayHost, panel)
        petGate = MonotonicConversationGate()
        petRuntime = PetRuntime(
            scope,
            petGate,
            petMemory,
            petDispatcher,
            LocalPetActionPlanner(),
            PetActionPolicy(ZoneId.of("Asia/Shanghai")),
            petClock,
            petIds,
            PetRandom { Random.nextFloat() }
        )
        val privacy = object : BehaviorPrivacyAuthorization {
            override fun mayUseCurrentScene() = appSettings.enabled && canAttachOverlay() &&
                modelEndpoints.endpoint(ModelRoute.JUDGE).key.isNotBlank()
            override fun mayUseMemory() = false
        }
        val memory = AuthorizedMemoryContextProvider(privacy, memorySummaryLoader)
        val brain = PetBrainClient(OpenAiBehaviorModelGateway(
            modelEndpoints, ioDispatcher = httpDispatcher))
        petBrain = ChatBrainCoordinator(
            scope,
            httpDispatcher,
            petGate,
            petRuntime.state,
            petRuntime.health,
            brain,
            memory,
            privacy,
            BrainInvocationPolicy(),
            PersonalityPolicy(),
            petIds,
            petClock::now,
            PetProposalSink(petRuntime::submit)
        )
        petEvents = ChatEventSource(
            scope,
            petEventDispatcher,
            petGate,
            PetEventSink(petRuntime::submit),
            AnalysisCompletionSink(petBrain::onAnalysisCompleted),
            privacy,
            ChatAnalysisPetMapper(),
            petClock::now,
            petIds,
            onOverflow = { admitted ->
                petBrain.onIntegrationOverflow(admitted)
                Log.w("PET_RUNTIME", "stage=event_queue result=overflow")
            },
            onContextChanged = petBrain::onContextChanged
        )
        presenceModes = PresenceModeSynchronizer(
            { appSettings.petPresenceMode },
            ::submitPresenceMode,
            { mode ->
                petOverlayHost.setMode(mode)
                if (!closed) observePetScene(foregroundPackage)
            },
            { reason -> Log.w("PET_OVERLAY", "stage=mode-sync result=failed reason=$reason") }
        )
        captureUi = PetCaptureUiAdapter(petOverlayHost, panel, presenceModes::sync,
            ::fillReply, ::canAttachOverlay,
            { reason -> Log.w("PET_OVERLAY", "stage=capture-ui result=failed reason=$reason") },
            runtimeCandidatesAvailable = { started && petRuntime.health.value == RuntimeHealth.READY })
        petSurface.onTap = {
            submitPetEvent(PetEvent.PetTapped(EventId(petIds.next()), petClock.now()))
            if (!closed && started) petSound.interact(PetSoundId.GREETING)
        }
        installCaptureOverlayMenu(
            panel,
            installLongPress = { petSurface.onLongPress = it },
            installMenuAction = { contentSurface.onMenuAction = it },
            manualAnalyze = ::manualAnalyze,
            manualOcr = ::manualOcr,
            saveContact = { onSaveContact?.invoke() },
            openSettings = {
                service.startActivity(Intent(service, com.jev.probe.SettingsActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            },
            hideOnce = petOverlayHost::detach,
            openVoiceChat = {
                service.startActivity(Intent(service, com.jev.probe.VoiceChatActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        )
        petSurface.onDrag = petOverlayHost::onDrag
        petSurface.onDragEnd = { x, y ->
            petOverlayHost.onDragEnd(x, y)
            if (!closed && started) petSound.interact(PetSoundId.PROTEST)
        }
        petSurface.onInteractionStart = petOverlayHost::onInteractionStart
        petSurface.onInteractionEnd = petOverlayHost::onInteractionEnd
        petSurface.onDragCancel = petOverlayHost::onDragCancel
        petSurface.onTouchFailure = petOverlayHost::onTouchFailure
        panel.onInteractionChanged = petOverlayHost::onPanelInteractionChanged
        contentSurface.onClose = panel::close
        contentSurface.onReanalyze = ::manualAnalyze
        contentSurface.onFillCandidate = captureUi::onFillCandidate
        contentSurface.onCopyCandidate = { text ->
            val clipboard = service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("jev_reply", text))
            toast("已复制")
        }
        val shot = ScreenCapture(AccessibilityScreenshotDriver(service), petOverlayHost,
            MonotonicClock { SystemClock.elapsedRealtime() })
        val worker = AndroidOcrCaptureWorker(
            captureShot = { shot.capture() },
            engine = ocrEngine,
            bubbleRects = BubbleRectProvider { expected ->
                val root = withContext(Dispatchers.Main.immediate) {
                    val candidate = service.rootInActiveWindow
                    if (candidate == null) null else {
                        val actual = WindowIdentity(candidate.packageName?.toString() ?: "", candidate.windowId)
                        if (actual == expected) candidate else { recycle(candidate); null }
                    }
                }
                if (root == null) null else withContext(captureDispatcher) {
                    try { BubbleRectRead(expected, collectFeishuBubbleRects(root, service.resources)) }
                    finally { recycle(root) }
                }
            },
            isCurrentWindow = { window, epoch -> flow.isCurrentWindow(window, epoch) }
        )
        ocr = OcrCaptureCoordinator(scope, Dispatchers.Main.immediate, worker,
            OcrRequestIdSource { UUID.randomUUID().toString() },
            { window, epoch -> flow.isCurrentWindow(window, epoch) },
            { result -> flow.onOcr(result) })
        analysis = ConversationAnalysisCoordinator(scope, Dispatchers.Main.immediate,
            ConversationModelGateway(httpDispatcher,
                judgeClient,
                replyClient,
                Dispatchers.Main.immediate,
                { token -> analysis.isCurrent(token) }),
            KbAnalysisContextProvider(ioDispatcher) { envelope ->
                contextBuilder.build(
                    envelope.snapshot,
                    envelope.packageName,
                    ContextHistorySettings(appSettings.contextEnabled, appSettings.contextHistoryCount)
                )
            },
            RequestIdSource { UUID.randomUUID().toString() },
            object : ChatPipelineObserver {
                override fun onAnalysis(update: AnalysisUpdate) { flow.onAnalysis(update) }
            })
        val actions = object : ChatCaptureActions {
            override fun advanceTo(envelope: ChatSnapshotEnvelope) = analysis.advanceTo(envelope)
            override fun invalidateAnalysis() = analysis.invalidate()
            override fun analyze(envelope: ChatSnapshotEnvelope, relationship: String) = analysis.analyze(envelope, relationship)
            override fun isCurrentToken(token: AnalysisToken) = analysis.isCurrent(token)
            override fun submitOcr(intent: OcrCaptureIntent) = ocr.submit(intent)
            override fun cancelOcr() = ocr.cancel()
        }
        val input = AccessibilityChatInputPort(service,
            service.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager,
            { flow.currentWindowIdentity() })
        fill = InputFillExecutor(input, { request -> flow.isCurrentFill(request) })
        val pipelineObserver = object : ChatPipelineObserver {
            override fun onSnapshot(envelope: ChatSnapshotEnvelope) {
                petEvents.onSnapshot(envelope)
                observer.onSnapshot(envelope)
            }
            override fun onAnalysis(update: AnalysisUpdate) {
                petEvents.onAnalysis(update)
                observer.onAnalysis(update)
            }
            override fun onNavigationInvalidated(windowEpoch: Long) {
                petEvents.onNavigationInvalidated(windowEpoch)
                observer.onNavigationInvalidated(windowEpoch)
            }
        }
        flow = ChatCaptureFlow(scope, ChatSnapshotPipeline(ConversationIdSource { UUID.randomUUID().toString() }),
            settings, actions, captureUi, pipelineObserver, ::currentWindow)
        accessibilitySource = AccessibilityEventSource(service, policy) { window, decision ->
            if (closed) return@AccessibilityEventSource
            observePetScene(window?.packageName)
            flow.onWindow(window, decision)?.let { scanLoop.offer(it) }
        }
        scanLoop = CaptureScanLoop(scope, captureDispatcher, Dispatchers.Main.immediate,
            acquire = { signal ->
                if (flow.isCurrentWindow(signal.window, signal.windowEpoch)) service.rootInActiveWindow else null
            }, extract = { root, signal ->
                    if (WindowIdentity(root.packageName?.toString() ?: "", root.windowId) != signal.window) null
                    else adapters.forPackage(signal.window.packageName)?.extract(root, service.resources)
            }, release = ::recycle, deliver = flow::onExtracted)
        scope.launch(ioDispatcher) { MlKitOcr.warmUp() }
    }

    val currentSnapshot get() = flow.currentEnvelope()?.snapshot
    val currentPackage get() = flow.currentEnvelope()?.packageName

    /** Starts the runtime before any capture callback is admitted. */
    suspend fun start() = startLock.withLock {
        if (closed || started) return@withLock
        petRuntime.start()
        if (closed) return@withLock
        started = true
        val mode = appSettings.petPresenceMode
        if (petRuntime.submit(PetEvent.ModeChanged(
                EventId(petIds.next()), petClock.now(), mode)) == SubmitResult.Accepted)
            presenceModes.acknowledge(mode)
    }

    fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (closed || !started) return
        presenceModes.sync()
        val context = observePetScene(runCatching { currentWindow()?.packageName }.getOrNull())
        if (!context.permitted || !context.unlocked) {
            flow.onWindow(null, AccessibilityEventDecision.HIDE_OVERLAY); return
        }
        accessibilitySource.onAccessibilityEvent(event)
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) onBoundsChanged()
    }

    fun onBoundsChanged() {
        if (!closed && started) {
            presenceModes.sync()
            boundsWatcher.signal()
            observePetScene(runCatching { currentWindow()?.packageName }.getOrNull())
        }
    }

    fun onDisabled() {
        if (!closed && started) {
            observePetScene(foregroundPackage)
            flow.onWindow(null, AccessibilityEventDecision.HIDE_OVERLAY)
        }
    }

    fun recheckCurrent() {
        if (closed || !started) return
        presenceModes.sync()
        val window = runCatching { currentWindow() }.getOrNull()
        val context = observePetScene(window?.packageName)
        if (!context.permitted || !context.unlocked) {
            flow.onWindow(null, AccessibilityEventDecision.HIDE_OVERLAY); return
        }
        val decision = policy.decide(AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, window?.packageName, window?.packageName)
        flow.onWindow(window, decision)?.let { scanLoop.offer(it) }
    }

    fun manualAnalyze() {
        if (!closed && started) {
            presenceModes.sync()
            flow.manualAnalyze()
        }
    }

    fun manualOcr() {
        if (closed || !started) return
        presenceModes.sync()
        scope.launch(Dispatchers.Main.immediate) {
            val root = service.rootInActiveWindow ?: return@launch
            try {
                val pkg = root.packageName?.toString()
                if (pkg.isNullOrBlank()) return@launch
                val window = WindowIdentity(pkg, root.windowId)
                val epoch = flow.currentEpoch()
                val title = withContext(captureDispatcher) {
                    findTitleInActionBar(root, Int.MAX_VALUE,
                        service.resources.displayMetrics.widthPixels, service.resources, 0.15, 0.85)
                }
                if (flow.isCurrentWindow(window, epoch)) flow.manualOcr(window, title)
            } finally { recycle(root) }
        }
    }

    private fun fillReply(request: AnalysisRequest, text: String) {
        if (closed || !started) return
        val envelope = request.envelope
        scope.launch {
            when (fill.fill(FillRequest(request.token, envelope.windowIdentity, envelope.windowEpoch, text))) {
                is FillOutcome.Filled -> toast("已填入，确认后自己发送")
                FillOutcome.CopiedForManualPaste -> toast("已复制，长按输入框粘贴")
                FillOutcome.SkippedStale -> Unit
            }
        }
    }

    fun toast(message: String) { Toast.makeText(service, message, Toast.LENGTH_SHORT).show() }

    private fun submitPetEvent(event: PetEvent) {
        if (closed || !started) return
        scope.launch(petEventDispatcher) { petRuntime.submit(event) }
    }

    private fun submitPresenceMode(mode: PresenceMode) {
        if (closed || !started) {
            presenceModes.complete(mode, accepted = false)
            return
        }
        scope.launch(petEventDispatcher) {
            val accepted = petRuntime.submit(PetEvent.ModeChanged(
                EventId(petIds.next()), petClock.now(), mode)) == SubmitResult.Accepted
            presenceModes.complete(mode, accepted)
        }
    }

    private fun currentWindow(): WindowIdentity? = withRoot { root ->
        root.packageName?.toString()?.let { WindowIdentity(it, root.windowId) }
    }

    private fun observePetScene(packageName: String?): PetActivityContext {
        foregroundPackage = packageName
        return sceneObserver.current(packageName).also {
            petActivity.update(it)
            petSound.update(it)
        }
    }

    private inline fun <T> withRoot(block: (AccessibilityNodeInfo) -> T): T? {
        val root = service.rootInActiveWindow ?: return null
        return try { block(root) } finally { recycle(root) }
    }

    @Suppress("DEPRECATION")
    private fun recycle(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < 33) node.recycle()
    }

    override fun close() {
        beginShutdown()
    }

    suspend fun stopAndJoin() {
        val completion = beginShutdown()
        try {
            completion.await()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { completion.await() }
            throw cancelled
        }
    }

    private fun beginShutdown(): Deferred<Unit> = synchronized(shutdownGuard) {
        shutdownCompletion?.let { return@synchronized it }
        closed = true
        started = false
        petBrain.close()
        petEvents.close(flow.currentEpoch())
        flow.close()
        shutdownScope.async {
            try {
                withContext(Dispatchers.Main.immediate) {
                    // Both owners share the root terminal fence; revoke before runtime shutdown awaits IO.
                    petActivity.close()
                    petSound.close()
                    sceneObserver.close()
                    petOverlayHost.prepareShutdown()
                    petSurface.onAvailableBoundsChanged = null
                    onSaveContact = null
                    petSurface.onTap = null
                    petSurface.onLongPress = null
                    petSurface.onDrag = null
                    petSurface.onDragEnd = null
                    petSurface.onInteractionStart = null
                    petSurface.onInteractionEnd = null
                    petSurface.onDragCancel = null
                    petSurface.onTouchFailure = null
                    panel.onInteractionChanged = null
                    contentSurface.onClose = null
                    contentSurface.onReanalyze = null
                    contentSurface.onFillCandidate = null
                    contentSurface.onCopyCandidate = null
                    contentSurface.onMenuAction = null
                }
                petRuntime.stop()
            } finally {
                withContext(Dispatchers.Main.immediate) {
                    scanLoop.close()
                    boundsWatcher.close()
                    scope.cancel()
                    // A failed detach is a failed shutdown; the fence must not start a replacement.
                    petOverlayHost.detach()
                }
            }
        }.also { completion ->
            shutdownCompletion = completion
            completion.invokeOnCompletion { shutdownScope.cancel() }
        }
    }
}

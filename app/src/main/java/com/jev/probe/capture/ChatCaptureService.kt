package com.jev.probe.capture

import android.accessibilityservice.AccessibilityService
import android.content.res.Configuration
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import com.jev.probe.settings.AppSettings
import com.jev.probe.pet.memory.KnowledgeAccessException
import com.jev.probe.pet.memory.KnowledgeServices
import com.jev.probe.pet.memory.MigrationResult
import com.jev.probe.pet.memory.WipeResult
import com.jev.probe.security.SecretMigrationResult
import com.jev.probe.settings.ModelSettingsRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.NonCancellable

/** The accessibility entry point. All capture state lives in [ChatCaptureComposition]. */
open class ChatCaptureService : AccessibilityService() {
    private lateinit var appSettings: AppSettings
    private var knowledgeServices: KnowledgeServices? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var start: Job? = null
    private var reconnect: Job? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        start?.cancel()
        reconnect?.cancel()
        appSettings = AppSettings(this)
        val knowledge = KnowledgeServices.get(applicationContext)
        knowledgeServices = knowledge
        val modelSettings by lazy(LazyThreadSafetyMode.NONE) {
            ModelSettingsRuntime.get(this@ChatCaptureService)
        }
        start = scope.launch {
            try {
                runCaptureStartup(
                    register = {
                        knowledge.captureFence.registerService(
                            identity = this@ChatCaptureService,
                            enabled = { appSettings.enabled },
                            afterInstalled = installed@ { pipeline ->
                                if (knowledge.captureFence.current !== pipeline ||
                                    !appSettings.enabled) return@installed
                                runCatching { pipeline.recheckCurrent() }
                                if (knowledge.captureFence.current !== pipeline ||
                                    !appSettings.enabled) return@installed
                                runCatching { KeepAliveService.start(this@ChatCaptureService) }
                                reconnect?.cancel()
                                reconnect = scope.launch {
                                    delay(900)
                                    if (appSettings.enabled &&
                                        knowledge.captureFence.current === pipeline) {
                                        pipeline.recheckCurrent()
                                    }
                                }
                            },
                            startFresh = {
                                createAndStartComposition(knowledge, modelSettings)
                            }
                        )
                    },
                    resumePending = knowledge.wipeCoordinator::resumePending,
                    prepareModel = { modelSettings.prepare() },
                    onModelCleared = {
                        knowledge.captureFence.keepBlocked(modelCleared = true)
                    },
                    migrate = { knowledge.router.migrateIfNeeded() },
                    observeMigration = { result ->
                        Log.i(TAG, "stage=knowledge_migration result=${result.logName()}")
                    },
                    start = { registration ->
                        knowledge.captureFence.completeStartupAndStart(registration)
                    }
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "pet runtime start failed: ${error.javaClass.simpleName}")
            }
        }
        Log.i(TAG, "capture service connected")
    }

    private suspend fun createAndStartComposition(
        knowledge: KnowledgeServices,
        modelSettings: ModelSettingsRuntime
    ): ChatCaptureComposition {
        val pipeline = ChatCaptureComposition(
            this,
            appSettings,
            modelSettings.provider,
            knowledge.router,
            knowledge.petMemory,
            knowledge.memorySummaries
        )
        return try {
            attachSaveContact(pipeline, knowledge)
            pipeline.start()
            pipeline
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { pipeline.stopAndJoin() }
            throw cancelled
        } catch (failure: Exception) {
            withContext(NonCancellable) { pipeline.stopAndJoin() }
            throw failure
        }
    }

    private fun attachSaveContact(pipeline: ChatCaptureComposition, knowledge: KnowledgeServices) {
        pipeline.onSaveContact = {
            val snapshot = pipeline.currentSnapshot
            val title = snapshot?.title
            if (title.isNullOrBlank()) {
                pipeline.toast("当前会话没有标题，存不了")
            } else {
                val pkg = pipeline.currentPackage.orEmpty()
                scope.launch {
                    val message = withContext(Dispatchers.IO) {
                        try {
                            knowledge.router.saveOrMergeContact(title, pkg)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: KnowledgeAccessException) {
                            "本地知识库暂时不可写，原数据保持不变"
                        } catch (_: Exception) {
                            "保存失败，请稍后重试"
                        }
                    }
                    if (knowledge.captureFence.current === pipeline) pipeline.toast(message)
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (!::appSettings.isInitialized) return
        knowledgeServices?.captureFence?.current?.let {
            if (appSettings.enabled) it.onAccessibilityEvent(event) else it.onDisabled()
        }
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        knowledgeServices?.captureFence?.current?.onBoundsChanged()
    }

    override fun onDestroy() {
        knowledgeServices?.captureFence?.unregisterService(this)
        start?.cancel()
        reconnect?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    companion object { private const val TAG = "JEVASSIST" }
}

internal suspend fun <R> runCaptureStartup(
    register: suspend () -> R,
    resumePending: suspend () -> WipeResult,
    prepareModel: suspend () -> SecretMigrationResult,
    onModelCleared: () -> Unit,
    migrate: suspend () -> MigrationResult,
    observeMigration: (MigrationResult) -> Unit,
    start: suspend (R) -> Unit
) {
    val registration = register()
    if (!prepareCapturePrerequisites(
            resumePending = resumePending,
            prepareModel = prepareModel,
            onModelCleared = onModelCleared,
            migrate = migrate,
            observeMigration = observeMigration
        )) return
    start(registration)
}

internal suspend fun prepareCapturePrerequisites(
    resumePending: suspend () -> WipeResult,
    prepareModel: suspend () -> SecretMigrationResult,
    onModelCleared: () -> Unit,
    migrate: suspend () -> MigrationResult,
    observeMigration: (MigrationResult) -> Unit
): Boolean {
    val wipe = resumePending()
    currentCoroutineContext().ensureActive()
    if (wipe is WipeResult.Incomplete) return false
    val model = prepareModel()
    currentCoroutineContext().ensureActive()
    when (model) {
        is SecretMigrationResult.Ready -> Unit
        SecretMigrationResult.Cleared -> {
            onModelCleared()
            return false
        }
        SecretMigrationResult.WipeInProgress -> return false
        is SecretMigrationResult.Failed -> return false
    }
    val result = migrate()
    currentCoroutineContext().ensureActive()
    observeMigration(result)
    return result !is MigrationResult.Failed
}

internal data class CaptureStartupRetryResult(
    val migration: MigrationResult,
    val runtimeStartFailed: Boolean
)

internal suspend fun <S : Any> retryCaptureStartup(
    captureFence: CaptureRuntimeFence<S>,
    resumePending: suspend () -> WipeResult,
    prepareModel: suspend () -> SecretMigrationResult,
    onModelCleared: () -> Unit,
    migrate: suspend () -> MigrationResult,
    observeMigration: (MigrationResult) -> Unit,
    mayCompleteStartup: () -> Boolean = { true }
): CaptureStartupRetryResult {
    val registration = captureFence.currentRegistration()
    var migrationResult: MigrationResult? = null
    val ready = prepareCapturePrerequisites(
        resumePending = resumePending,
        prepareModel = prepareModel,
        onModelCleared = onModelCleared,
        migrate = migrate,
        observeMigration = { result ->
            migrationResult = result
            observeMigration(result)
        }
    )
    var runtimeStartFailed = false
    if (ready && registration != null && mayCompleteStartup()) {
        try {
            captureFence.completeStartupAndStart(registration)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            runtimeStartFailed = true
        }
    }
    return CaptureStartupRetryResult(
        migration = migrationResult ?: MigrationResult.Failed(
            com.jev.probe.pet.memory.KnowledgeFailure.MigrationNotReady
        ),
        runtimeStartFailed = runtimeStartFailed
    )
}

private fun MigrationResult.logName(): String = when (this) {
    MigrationResult.AlreadyRoom -> "already_room"
    is MigrationResult.Migrated -> "migrated"
    is MigrationResult.Failed -> "failed_${reason.logName()}"
}

private fun com.jev.probe.pet.memory.KnowledgeFailure.logName(): String = when (this) {
    is com.jev.probe.pet.memory.KnowledgeFailure.Legacy -> "legacy"
    com.jev.probe.pet.memory.KnowledgeFailure.MigrationNotReady -> "migration_not_ready"
    com.jev.probe.pet.memory.KnowledgeFailure.ImportFailed -> "import_failed"
    com.jev.probe.pet.memory.KnowledgeFailure.RoomOpenFailed -> "room_open_failed"
    com.jev.probe.pet.memory.KnowledgeFailure.RoomMarkerInvalid -> "room_marker_invalid"
    com.jev.probe.pet.memory.KnowledgeFailure.RoomIntegrityFailed -> "room_integrity_failed"
    com.jev.probe.pet.memory.KnowledgeFailure.WipePending -> "wipe_pending"
}

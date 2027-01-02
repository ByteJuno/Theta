package io.github.bytejuno.thetacore

import io.github.bytejuno.thetacore.memory.scheduleBriefings

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import io.github.bytejuno.thetacore.plugin.FilePluginRecoveryStorage
import io.github.bytejuno.thetacore.plugin.PLUGIN_STABLE_WINDOW_MS
import io.github.bytejuno.thetacore.plugin.PluginCrashRecovery
import io.github.bytejuno.thetacore.plugin.PluginExitHistory
import io.github.bytejuno.thetacore.plugin.PluginExitReason
import io.github.bytejuno.thetacore.plugin.PluginKeepAliveRegistry
import io.github.bytejuno.thetacore.plugin.PluginManager
import io.github.bytejuno.thetacore.plugin.PluginProcessExit
import io.github.bytejuno.thetacore.plugin.PluginRecoveryClock
import io.github.bytejuno.thetacore.plugin.PluginRecoveryUncaughtHandler
import java.io.File
import android.util.Log
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

class ThetaApplication : Application(), androidx.work.Configuration.Provider {
    override val workManagerConfiguration get() = androidx.work.Configuration.Builder().build()
    internal val automation by lazy { io.github.bytejuno.thetacore.automation.AutomationRuntime(this) }
    internal val pluginKeepAlive by lazy { PluginKeepAliveRegistry(this) }
    internal val plugins by lazy { PluginManager(this) }
    internal val approvalSettings by lazy { io.github.bytejuno.thetacore.chat.ChatApprovalSettingsStore.android(this) }
    internal val sessionChatModels by lazy { io.github.bytejuno.thetacore.provider.SessionChatModels(this) }
    internal val screenChatModels by lazy { io.github.bytejuno.thetacore.provider.QuickChatModels(this, "screen_task_model") }
    internal val quickChatModels by lazy { io.github.bytejuno.thetacore.provider.QuickChatModels(this) }
    internal val builtinSubagents: io.github.bytejuno.thetacore.subagent.BuiltinSubagents by lazy {
        io.github.bytejuno.thetacore.subagent.createSubagents(this).also {
            it.background = io.github.bytejuno.thetacore.subagent.DelegationBackground(hostToolsOwner) { sessionWakeups }
        }
    }
    internal val chatTitles by lazy { io.github.bytejuno.thetacore.chat.createChatTitles(this) }
    internal val inputPredictions by lazy { io.github.bytejuno.thetacore.chat.createInputPredictions(this) }
    internal val chatGpt by lazy {
        io.github.bytejuno.thetacore.provider.ChatGptSessions(
            io.github.bytejuno.thetacore.provider.PlanStore(java.io.File(noBackupFilesDir, "plan-accounts.enc"),
                io.github.bytejuno.thetacore.storage.androidSecretCipher("theta.plan.v1", "theta-plan-accounts-v1")),
            io.github.bytejuno.thetacore.provider.PlanNetwork(), plugins.modelProviders::setPlans,
        )
    }
    internal val providerSettings by lazy { io.github.bytejuno.thetacore.provider.OpenAiSettingsStore.android(this) }
    internal val imageSettings by lazy { io.github.bytejuno.thetacore.provider.OpenAiSettingsStore.images(this) }
    internal val mcp by lazy {
        io.github.bytejuno.thetacore.mcp.McpManager(io.github.bytejuno.thetacore.mcp.McpConnectionStore(
            noBackupFilesDir, io.github.bytejuno.thetacore.storage.androidSecretCipher(
                "theta.mcp.credentials.v1", "theta-mcp-credentials-v1", allowKeyRecovery = true)), hostToolsOwner) { crashRecovery.dataAdmissionAllowed }
    }
    internal val personaSettings by lazy { io.github.bytejuno.thetacore.chat.PersonaSettings(noBackupFilesDir) }
    internal val assistantSettings by lazy { io.github.bytejuno.thetacore.chat.AssistantPromptSettings(noBackupFilesDir) }
    /** Process-wide shared HTTP transport so chat runs reuse one OkHttp connection pool. */
    internal val modelTransport by lazy {
        io.github.bytejuno.thetacore.agent.transport.OkHttpModelTransport()
    }
    internal val floatingProgress by lazy { io.github.bytejuno.thetacore.overlay.FloatingProgressRuntime(this) }
    internal val quickFloatingBall by lazy { io.github.bytejuno.thetacore.overlay.QuickFloatingBall(this, { crashRecovery.policy.skipCode || crashRecovery.policy.skipData }, { floatingProgress.isFloatingWindowOwned }) }
    internal val chatTaskPresence by lazy { io.github.bytejuno.thetacore.overlay.floatingTaskPresence(this) }
    internal val usagePricing by lazy { io.github.bytejuno.thetacore.usage.UsagePricingCatalog(noBackupFilesDir) }
    internal val usageLedger by lazy { io.github.bytejuno.thetacore.usage.UsageLedger(noBackupFilesDir) }
    private val watchWebHttp by lazy { io.github.bytejuno.thetacore.web.WebHttp() }
    internal val sessionWakeups: io.github.bytejuno.thetacore.chat.SessionWakeupCoordinator by lazy {
        val terminal = io.github.bytejuno.thetacore.terminal.TerminalRuntime.get(this).executor
        io.github.bytejuno.thetacore.chat.SessionWakeupCoordinator(
            store = io.github.bytejuno.thetacore.chat.SessionWakeupStore(noBackupFilesDir),
            scheduler = io.github.bytejuno.thetacore.chat.WorkSessionWakeupScheduler(this),
            scope = hostToolsOwner,
            observeProcessExit = { tid, listener -> terminal.observeSessionExit(tid, listener) },
            unobserveProcessExit = { tid -> terminal.unobserveSessionExit(tid) },
            isProcessRunning = { tid -> terminal.isSessionRunning(tid) },
            readProcessTail = { tid -> terminal.readSessionTail(tid) },
            runToolProbe = io.github.bytejuno.thetacore.chat.catalogToolWatchProbe(::hostTools),
            runHttpProbe = io.github.bytejuno.thetacore.chat.httpWatchProbe(watchWebHttp),
            presence = chatTaskPresence,
            stopDelegation = { builtinSubagents.background?.stopSession(it) },
            wakeBlockReason = { sessionId -> chat.lastWakeBlockReason(sessionId) },
            wakeSession = { sessionId, event -> chat.wakeFromEvent(sessionId, event) },
        )
    }
    internal val sessionBridge by lazy { io.github.bytejuno.thetacore.plugin.createSdkSessionBridge(this) }
    internal val capabilityBridges by lazy { io.github.bytejuno.thetacore.plugin.HostCapabilityBridges.create(this) }

    internal val focusReviews = io.github.bytejuno.thetacore.memory.FocusReviews()
    internal val forgetReviews = io.github.bytejuno.thetacore.memory.ForgetReviews()
    internal val memoryNotices = io.github.bytejuno.thetacore.memory.MemoryNotices()
    internal val briefings by lazy { io.github.bytejuno.thetacore.memory.BriefStore(noBackupFilesDir) }
    internal val learningProposalStore by lazy {
        io.github.bytejuno.thetacore.memory.LearningProposalStore(noBackupFilesDir)
    }
    internal val learningProposals by lazy {
        io.github.bytejuno.thetacore.memory.LearningProposalCoordinator(
            store = learningProposalStore,
            memoryStore = { requireNotNull(hostTools().sessionStore).memories },
            cacheDir = cacheDir,
            existingSkillVersion = { id -> plugins.dataInventory.firstOrNull { it.id == id }?.state?.version },
            installSkillZip = { file -> plugins.installDataDirect(file) },
            notices = memoryNotices,
        )
    }
    private val memoryExtractor: Deferred<io.github.bytejuno.thetacore.memory.MemoryExtractor> by lazy { hostToolsOwner.async {
        val store = requireNotNull(hostTools().sessionStore)
        io.github.bytejuno.thetacore.memory.MemoryExtractor(store.memories,
            complete = { input -> io.github.bytejuno.thetacore.memory.completeMemory(this@ThetaApplication, input) },
            recentSessions = { limit ->
                store.recentSessionPreviews(limit).mapNotNull { preview ->
                    try { chat.memoryConversation(preview.sessionId) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                }
            }, notices = memoryNotices, proposals = learningProposalStore)
    } }
    internal suspend fun memoriesExtractor(): io.github.bytejuno.thetacore.memory.MemoryExtractor = memoryExtractor.await()
    internal fun recordMemoryAccess(store: io.github.bytejuno.thetacore.agent.memory.MemoryStore, ids: List<String>) {
        hostToolsOwner.launch {
            try { store.recordAccess(ids) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Telemetry must not delay or fail send. */ }
        }
    }

    internal val chat: io.github.bytejuno.thetacore.chat.ChatSessionOwner by lazy {
        io.github.bytejuno.thetacore.chat.ChatSessionOwner(hostToolsOwner, ::hostTools,
            { io.github.bytejuno.thetacore.plugin.resolveModelSnapshot(null, null, plugins.modelProviders, providerSettings) },
            sessionConfiguration = { id ->
                val ref = sessionChatModels.get(id)
                io.github.bytejuno.thetacore.plugin.resolveModelSnapshot(ref?.providerId, ref?.modelId, plugins.modelProviders, providerSettings)
            },
            routedConfiguration = { route ->
                plugins.modelProviders.snapshotForQuickRun(route)?.withImageSnapshot(providerSettings.optionalImageSnapshot())
                    ?: providerSettings.snapshotForQuickRun(route)
            },
            onSessionDeleted = { builtinSubagents.forget(it); sessionChatModels.set(it, null) },
            subagentsEnabled = { builtinSubagents.preferences.value.enabled },
            chatTitles = chatTitles,
            projectDirectories = io.github.bytejuno.thetacore.workspace.WorkspaceManager.get(this).projects,
            diagnostic = { error ->
            Log.e("ThetaChat", "Chat operation failed: ${error.javaClass.simpleName}")
        }, targetForRun = io.github.bytejuno.thetacore.chat.sharedTargetFactory(modelTransport),
            presence = chatTaskPresence,
            promptSnapshot = { io.github.bytejuno.thetacore.memory.memoryPromptSnapshot(this) },
            queryPromptSnapshot = { query -> io.github.bytejuno.thetacore.memory.memoryPromptSnapshot(this, query) },
            onAssistantTurnCompleted = { session, messages -> memoriesExtractor().afterAssistantTurn(session, messages); Unit },
            targetWithMediaForRun = io.github.bytejuno.thetacore.chat.sharedTargetWithMediaFactory(modelTransport),
            userImageValidator = { bytes ->
                io.github.bytejuno.thetacore.chat.validateAndDecodeAndroidUserImage(bytes)
            },
            autoCompactByDefault = true,
            hooks = plugins.agentHooks,
            onBeforeStepToolsRefresh = {
                io.github.bytejuno.thetacore.plugin.script.ScriptRuntime.get(this).manager.refreshIfChanged()
            },
            sessionWakeups = sessionWakeups,
            usageLedger = usageLedger,
            ownerDisplayNamesProvider = {
                buildMap {
                    mcp.connections.value.forEach { put("mcp/${it.id}", it.name) }
                    plugins.plugins.forEach { put(it.manifest.id, it.manifest.name) }
                    io.github.bytejuno.thetacore.plugin.script.ScriptRuntime.get(this@ThetaApplication)
                        .manager.entries.value.forEach { entry ->
                            if (entry.isZipPackage) put("script/${entry.namespace}", entry.name)
                        }
                }
            },
            onGroupDeleted = { gid -> automation.tasks.clearGroupReferences(gid) },
            assistantGuidanceEnabled = true,
            assistantSettingsProvider = { assistantSettings.current() },
        )
    }
    private val hostToolsOwner = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var hostToolsStartup: Deferred<HostToolExecutionService>

    /** Consumers share startup and its failure; never substitute an in-memory ledger. */
    internal suspend fun hostTools(): HostToolExecutionService = hostToolsStartup.await()

    private val hostToolBoundary = io.github.bytejuno.thetacore.plugin.HostToolRequestBoundary { request ->
        io.github.bytejuno.thetacore.plugin.HostToolRuntimeApi(hostTools()).request(request)
    }

    /** Suspending, trusted in-process contract, not IPC. Chat and instrumentation share the same durable owner. */
    suspend fun hostToolRequest(request: String): String = hostToolBoundary.request(request)

    /** Only Android's dedicated Instrumentation.onStart thread may block. Never coroutine pools. */
    fun hostToolRequestForInstrumentation(request: String): String =
        hostToolBoundary.requestForInstrumentation(request)
    internal lateinit var crashRecovery: PluginCrashRecovery
        private set

    override fun onCreate() {
        super.onCreate()
        if (io.github.bytejuno.thetacore.chat.isDocumentParserProcess()) return
        if (io.github.bytejuno.thetacore.backup.BackupRestart.isRestoreProcess()) return
        io.github.bytejuno.thetacore.backup.BackupRestart.beforeHostStart(this)
        io.github.bytejuno.thetacore.screen.AccessibilityEnhancerRuntime.get(this).install()
        floatingProgress.install()
        crashRecovery = PluginCrashRecovery(
            FilePluginRecoveryStorage(File(noBackupFilesDir, "plugin-crash-recovery")),
            object : PluginRecoveryClock {
                override fun wallMillis() = System.currentTimeMillis()
                override fun elapsedMillis() = SystemClock.elapsedRealtime()
            },
            PluginExitHistory {
                if (Build.VERSION.SDK_INT >= 30) {
                    getSystemService(ActivityManager::class.java)
                        ?.getHistoricalProcessExitReasons(packageName, 0, 32).orEmpty()
                        .filter { it.processName == Application.getProcessName() }
                        .map {
                            PluginProcessExit(it.pid, it.timestamp, when (it.reason) {
                                ApplicationExitInfo.REASON_CRASH -> PluginExitReason.CRASH
                                ApplicationExitInfo.REASON_CRASH_NATIVE -> PluginExitReason.NATIVE_CRASH
                                else -> PluginExitReason.OTHER
                            })
                        }
                } else emptyList()
            },
            Process.myPid(),
            onRecoveryRequired = { pluginKeepAlive.suspendForCrashRecovery() },
        )
        Thread.setDefaultUncaughtExceptionHandler(PluginRecoveryUncaughtHandler(
            crashRecovery, Thread.getDefaultUncaughtExceptionHandler(),
        ) {
            Process.killProcess(Process.myPid())
            kotlin.system.exitProcess(10)
        })
        // One process-wide timer, not an Activity timer. Stable does not leave safe mode.
        Handler(Looper.getMainLooper()).postDelayed({ crashRecovery.markStableIfDue() }, PLUGIN_STABLE_WINDOW_MS)
        plugins.sessionBridgeProvider = { sessionBridge }
        if (java.io.File(noBackupFilesDir, "plan-accounts.enc").exists()) {
            hostToolsOwner.launch {
                try { chatGpt.load() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { /* Account settings reports load errors on retry. */ }
            }
        }
        plugins.capabilityBridgesProvider = { capabilityBridges }
        // Process-owned and eager, but never perform ledger IO/schema initialization on Main.
        // A failed Deferred stays failed for this process; there is no in-memory fallback.
        hostToolsStartup = hostToolsOwner.async {
            try {
                approvalSettings.ensureLoaded()
                plugins.initializeHostTools(approvalSettings.policy()).also {
                    it.catalog.registerHost(io.github.bytejuno.thetacore.automation.TASK_PROGRESS_KEY, "1",
                        io.github.bytejuno.thetacore.automation.TaskProgressTool())
                    it.catalog.registerHost(io.github.bytejuno.thetacore.automation.TASK_REPORT_KEY, "1",
                        io.github.bytejuno.thetacore.automation.TaskReportTool())
                    it.catalog.registerHost(io.github.bytejuno.thetacore.automation.SCHEDULED_TASKS_KEY, "1",
                        io.github.bytejuno.thetacore.automation.ScheduledTaskManageTool(
                            tasks = automation.tasks,
                            defaultModel = {
                                val catalog = providerSettings.readProviderCatalog()
                                catalog.bindings.activeChatModelRef ?: catalog.providers.asSequence()
                                    .filter { p -> p.connection.enabled }
                                    .flatMap { p ->
                                        p.models.asSequence()
                                            .filter { m -> m.chat }
                                            .map { m -> io.github.bytejuno.thetacore.provider.ModelRef(p.connection.providerId, m.modelId) }
                                    }
                                    .firstOrNull()
                            },
                            validateGroup = { gid ->
                                it.sessionStore?.sessionMetadata?.listGroups()?.any { g -> g.id == gid } == true
                            },
                            onTaskSaved = { saved ->
                                chat.syncTaskArchiveMetadata(saved.id, saved.name, saved.channel, saved.groupId)
                            },
                        ))
                    it.catalog.registerHost(io.github.bytejuno.thetacore.hook.HOOK_STATUS_TOOL_KEY, "1",
                        io.github.bytejuno.thetacore.hook.HookStatusTool(this@ThetaApplication))
                    it.catalog.registerHost(io.github.bytejuno.thetacore.chat.SESSION_WAKEUP_TOOL_KEY, "1",
                        io.github.bytejuno.thetacore.chat.SessionScheduleTool(sessionWakeups))
                    it.catalog.registerHost(io.github.bytejuno.thetacore.chat.SESSION_WATCH_TOOL_KEY, "1",
                        io.github.bytejuno.thetacore.chat.SessionWatchTool(sessionWakeups, ::hostTools, watchWebHttp))
                    mcp.attach(it.catalog)
                    Log.i("ThetaHostTools", "Host tools initialized")
                }
            }
            catch (error: Exception) {
                Log.e("ThetaHostTools", "Host tools unavailable; restart required", error)
                throw error
            }
        }
        automation.install()
        hostToolsOwner.launch {
            try { if (briefings.read().policy.enabled) scheduleBriefings() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { Log.e("ThetaBriefings", error.javaClass.simpleName) }
        }
        hostToolsOwner.launch {
            try { io.github.bytejuno.thetacore.backup.AutoBackupScheduler.syncFromStore(this@ThetaApplication) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { Log.e("ThetaAutoBackup", "Failed to sync auto backup schedule: ${error.javaClass.simpleName}") }
        }
        hostToolsOwner.launch {
            try { sessionWakeups.initialize() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { Log.e("ThetaWakeup", "Failed to initialize session wakeups: ${error.javaClass.simpleName}") }
        }
        quickFloatingBall.install()
    }
}

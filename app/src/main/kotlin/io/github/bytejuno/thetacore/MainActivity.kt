package io.github.bytejuno.thetacore

import io.github.bytejuno.thetacore.plugin.market.MarketStage
import io.github.bytejuno.thetacore.plugin.market.StagedHookPlugin
import io.github.bytejuno.thetacore.ui.plugins.MarketAuthorityNotice
import io.github.bytejuno.thetacore.ui.plugins.MarketHookInstallDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.bytejuno.thetacore.entry.PendingWakeup
import io.github.bytejuno.thetacore.entry.QuickEntryContract
import io.github.bytejuno.thetacore.entry.WakeupRequest
import io.github.bytejuno.thetacore.hook.HookHost
import io.github.bytejuno.thetacore.plugin.AndroidHostEnvironmentDetector
import io.github.bytejuno.thetacore.plugin.HostEnvironmentStatus
import io.github.bytejuno.thetacore.plugin.ManagedPluginData
import io.github.bytejuno.thetacore.plugin.PluginDataPage
import io.github.bytejuno.thetacore.plugin.PluginImportRequests
import io.github.bytejuno.thetacore.plugin.StagedPluginData
import io.github.bytejuno.thetacore.plugin.ManagedPlugin
import io.github.bytejuno.thetacore.plugin.PluginManager
import io.github.bytejuno.thetacore.plugin.PluginCrashRecovery
import io.github.bytejuno.thetacore.plugin.PluginPackageException
import io.github.bytejuno.thetacore.plugin.StagedPlugin
import io.github.bytejuno.thetacore.plugin.detectHostEnvironmentSafely
import io.github.bytejuno.thetacore.plugin.openAccessibilitySettings
import io.github.bytejuno.thetacore.sdk.ExternalSessionGroup
import io.github.bytejuno.thetacore.sdk.SettingsPage
import io.github.bytejuno.thetacore.ui.theme.ThetaTextButton
import io.github.bytejuno.thetacore.ui.theme.withToggleFeedback
import java.io.IOException
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CancellationException
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role

class MainActivity : ComponentActivity() {
    private var incoming by mutableStateOf<Uri?>(null)
    private var resumed by mutableStateOf(false)
    private var fullChatRequest by mutableIntStateOf(0)
    private val wakeup by viewModels<PendingWakeup>()
    private var pendingShare by mutableStateOf(false)
    private lateinit var pageLease: HostPageLease

    private companion object {
        val pageAttribution = HostPageAttribution()
    }

    override fun onResume() {
        pageLease.resume()
        resumed = true
        super.onResume()
    }

    override fun onPause() {
        resumed = false
        pageLease.pause()
        super.onPause()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        (application as? ThetaApplication)?.floatingProgress?.onUserLeavingForeground(this)
    }

    override fun onDestroy() {
        pageLease.pause() // Idempotent, and cannot clear another Activity's attribution.
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) installStartupHop()
        enableEdgeToEdge()
        fullChatRequest = savedInstanceState?.getInt(QuickEntryContract.SAVED_FULL_CHAT_REQUEST) ?: 0
        if (savedInstanceState == null) receive(intent)
        else {
            pendingShare = savedInstanceState.getBoolean(QuickEntryContract.PENDING_SHARE)
            wakeup.restore(savedInstanceState, intent.takeIf { it.action == QuickEntryContract.ACTION_FULL_CHAT })
        }
        val host = application as ThetaApplication
        io.github.bytejuno.thetacore.backup.BackupRestart.consumeResult(this)?.let {
            android.widget.Toast.makeText(this, it, android.widget.Toast.LENGTH_LONG).show()
        }
        val manager = host.plugins
        val recovery = intent.getBooleanExtra("skip_plugins", false)
        pageLease = HostPageLease(pageAttribution, host.crashRecovery::enterPluginPage, host.crashRecovery::leavePluginPage)
        setContent {
            ProvideLocalePacks(manager) {
                val pending = wakeup.request
                ThetaCoreApp(
                    manager = manager,
                    incoming = incoming,
                    recovery = recovery,
                    crashRecovery = host.crashRecovery,
                    pageLease = pageLease,
                    resumed = resumed,
                    fullChatRequest = fullChatRequest,
                    pendingShare = pendingShare,
                    wakeupRequest = pending,
                    onWakeupConsumed = { wakeup.consume(pending) },
                    onIncomingTaken = { incoming = null },
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        // This is also ChatRoute's saveable-state identity, including pending picker results.
        outState.putInt(QuickEntryContract.SAVED_FULL_CHAT_REQUEST, fullChatRequest)
        outState.putBoolean(QuickEntryContract.PENDING_SHARE, pendingShare)
        wakeup.save(outState)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receive(intent)
    }

    private fun receive(intent: Intent) {
        pendingShare = intent.action == QuickEntryContract.ACTION_FULL_CHAT &&
            intent.getBooleanExtra(QuickEntryContract.PENDING_SHARE, false)
        if (intent.action == Intent.ACTION_VIEW) incoming = intent.data
        if (intent.action == QuickEntryContract.ACTION_FULL_CHAT) {
            fullChatRequest++
            val request = QuickEntryContract.extractWakeupRequest(intent, fullChatRequest)
                ?: if (intent.getBooleanExtra(QuickEntryContract.START_NEW, false)) WakeupRequest(fullChatRequest) else null
            wakeup.replace(request)
        }
    }
}

@Composable
private fun ThetaCoreApp(
    manager: PluginManager,
    incoming: Uri?,
    recovery: Boolean,
    crashRecovery: PluginCrashRecovery,
    pageLease: HostPageLease,
    resumed: Boolean,
    fullChatRequest: Int,
    pendingShare: Boolean,
    wakeupRequest: WakeupRequest?,
    onWakeupConsumed: () -> Unit,
    onIncomingTaken: () -> Unit,
) {
    var showPlugins by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(recovery || incoming != null) }
    var pluginsInitialFilter by androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(io.github.bytejuno.thetacore.ui.plugins.PluginFilter.ALL)
    }
    // Each explicit discovery visit starts with a fresh filter, even after a saved plugin detail page.
    var magpieVisit by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(incoming) {
        if (incoming != null) {
            magpieVisit = null
            showPlugins = true
        }
    }
    val strings = uiStrings()
    val context = LocalContext.current
    val application = context.applicationContext as ThetaApplication
    // The plugin route replaces ChatScreen within this same Activity.
    val drafts = io.github.bytejuno.thetacore.chat.rememberChatComposerDrafts(application.chat)
    val scope = rememberCoroutineScope()
    var openPage by remember { mutableStateOf<SettingsPage?>(null) }
    var openExternalSession by remember { mutableStateOf<Pair<ExternalSessionGroup, String>?>(null, androidx.compose.runtime.referentialEqualityPolicy()) }
    val requests = remember(manager) { PluginImportRequests(manager::closeImport) }
    DisposableEffect(requests) { onDispose { requests.cancel() } }
    var dataPage by remember { mutableStateOf<ManagedPluginData?>(null) }
    var stagedData by remember { mutableStateOf<StagedPluginData?>(null) }
    var stagedHook by remember { mutableStateOf<StagedHookPlugin?>(null) }
    var stagedScript by remember { mutableStateOf<io.github.bytejuno.thetacore.plugin.market.StagedScriptPlugin?>(null) }
    var stagedLocalHook by remember { mutableStateOf<io.github.bytejuno.thetacore.plugin.StagedLocalHook?>(null) }
    var stagedLocalScriptZip by remember { mutableStateOf<io.github.bytejuno.thetacore.plugin.StagedLocalScriptZip?>(null) }
    var stagedLocalScriptFile by remember { mutableStateOf<io.github.bytejuno.thetacore.plugin.StagedLocalScriptFile?>(null) }
    var pendingScriptId by androidx.compose.runtime.saveable.rememberSaveable(fullChatRequest) { mutableIntStateOf(0) }
    var scriptPromptSeq by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(10_000) }
    val scriptId = pendingScriptId
    val pendingScriptPrompt = if (scriptId == 0) null else WakeupRequest(scriptId, strings.get(R.string.script_ai_create_prompt))
    var importKindUri by remember { mutableStateOf<Uri?>(null) }
    var dataUninstall by remember { mutableStateOf<String?>(null) }
    var staged by remember { mutableStateOf<StagedPlugin?>(null) }
    var uninstalling by remember { mutableStateOf<ManagedPlugin?>(null) }
    var rollingBack by remember { mutableStateOf<ManagedPlugin?>(null) }
    var toolSelection by remember { mutableStateOf<HostToolSelection?>(null) }
    var removingRejected by remember { mutableStateOf<String?>(null) }
    var clearData by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<UiText?>(null) }
    var staging by remember { mutableStateOf(false) }
    var restorePolicy by remember { mutableStateOf(crashRecovery.policy) }
    var resumeRequested by remember { mutableStateOf(crashRecovery.resumeRequested) }
    val environmentDetector = remember(context) { AndroidHostEnvironmentDetector(context) }
    var hostEnvironment by remember { mutableStateOf(HostEnvironmentStatus()) }
    var environmentRefreshSeq by remember { mutableIntStateOf(0) }
    val hookStatus by HookHost.status.collectAsState()
    LaunchedEffect(showPlugins, staged != null, resumed, hookStatus, environmentRefreshSeq) {
        if (showPlugins || staged != null) {
            hostEnvironment = detectHostEnvironmentSafely(environmentDetector)
        }
    }
    val launchAccessibilitySettings: () -> Unit = {
        if (!openAccessibilitySettings(context)) {
            error = uiText(R.string.plugin_env_settings_unavailable)
        }
    }

    fun leavePage() {
        pageLease.beforeRender(null)
        openPage = null
        openExternalSession = null
        dataPage = null
    }

    var handledFullChatRequest by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(fullChatRequest) {
        if (fullChatRequest > handledFullChatRequest) {
            leavePage()
            showPlugins = false
            handledFullChatRequest = fullChatRequest
        }
    }

    fun operate(action: suspend () -> Unit) {
        scope.launch {
            try {
                error = null
                action()
                restorePolicy = crashRecovery.policy
            } catch (e: PluginPackageException) {
                error = uiFailure(e)
            } catch (e: IOException) {
                error = uiFailure(e)
            } catch (e: SecurityException) {
                error = uiFailure(e)
            }
        }
    }

    fun cancelReading() {
        requests.cancel() // retire UI identity before cancelling old Job/source
        staging = false
        staged = null
        stagedData = null
        stagedHook = null
        stagedScript = null
        stagedLocalHook?.file?.delete(); stagedLocalHook = null
        stagedLocalScriptZip?.file?.delete(); stagedLocalScriptZip = null
        stagedLocalScriptFile = null
    }

    fun stage(data: Boolean = false, read: suspend (io.github.bytejuno.thetacore.plugin.PluginImportSession) -> MarketStage?) {
        if (staging) return
        if (data && (manager.dataRecoveryBlocked || restorePolicy.skipData)) {
            error = uiText(R.string.data_import_recovery_blocked)
            return
        }
        val request = requests.begin()
        staging = true
        staged = null
        stagedData = null
        stagedHook = null
        stagedScript = null
        error = null
        request.job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val value = read(request.session)
                if (requests.owns(request)) when (value) {
                    is MarketStage.Code -> staged = value.staged
                    is MarketStage.Data -> stagedData = value.staged
                    is MarketStage.Hook -> stagedHook = value.staged
                    is MarketStage.Script -> stagedScript = value.staged
                    null -> Unit
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (requests.owns(request)) error = uiFailure(e)
            } finally {
                if (requests.finishReading(request)) staging = false
            }
        }
        request.job?.start()
    }

    fun stageUri(uri: Uri, data: Boolean = false) = stage(data) { session ->
        if (data) manager.stageData(uri, session)?.let(MarketStage::Data)
        else manager.stage(uri, session)?.let(MarketStage::Code)
    }

    fun resolveDisplayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment
    }.getOrNull()

    fun stageSmartUri(uri: Uri) {
        if (staging) return
        val request = requests.begin()
        staging = true
        staged = null
        stagedData = null
        stagedHook = null
        stagedScript = null
        stagedLocalHook?.file?.delete(); stagedLocalHook = null
        stagedLocalScriptZip?.file?.delete(); stagedLocalScriptZip = null
        stagedLocalScriptFile = null
        error = null
        val displayName = resolveDisplayName(uri)
        request.job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = manager.stageSmart(uri, request.session, displayName)
                if (requests.owns(request)) when (result) {
                    is io.github.bytejuno.thetacore.plugin.SmartStage.Code -> staged = result.staged
                    is io.github.bytejuno.thetacore.plugin.SmartStage.Data -> stagedData = result.staged
                    is io.github.bytejuno.thetacore.plugin.SmartStage.Hook -> stagedLocalHook = result.staged
                    is io.github.bytejuno.thetacore.plugin.SmartStage.ScriptZip -> stagedLocalScriptZip = result.staged
                    is io.github.bytejuno.thetacore.plugin.SmartStage.ScriptFile -> stagedLocalScriptFile = result.staged
                    null -> Unit
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (requests.owns(request)) error = uiFailure(e)
            } finally {
                if (requests.finishReading(request)) staging = false
            }
        }
        request.job?.start()
    }

    val smartPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(::stageSmartUri)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { stageUri(it) }
    }
    val dataPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { stageUri(it, data = true) }
    }
    LaunchedEffect(Unit) {
        try {
            manager.restore(skipPlugins = recovery)
            restorePolicy = crashRecovery.policy
        } catch (e: IOException) {
            error = uiFailure(e)
        } catch (e: PluginPackageException) {
            error = uiFailure(e)
        }
    }
    LaunchedEffect(incoming) {
        incoming?.let {
            onIncomingTaken()
            stageSmartUri(it)
        }
    }

    // A revoked extension must never keep rendering merely because the UI retained its object.
    val activePage = openPage?.takeIf { page -> manager.plugins.any { it.pages.any { p -> p === page } } }
    LaunchedEffect(activePage) { if (activePage == null) openPage = null }

    val activeExternalSession = openExternalSession?.takeIf { (group, _) ->
        manager.plugins.any { it.externalSessionGroups.any { g -> g === group } }
    }
    LaunchedEffect(activeExternalSession) { if (activeExternalSession == null) openExternalSession = null }

    val activeDataPage = dataPage?.takeIf { manager.isDataPageActive(it) }
    LaunchedEffect(activeDataPage) { if (activeDataPage == null) dataPage = null }
    val selectedOwner = activeDataPage?.selection?.manifest?.id
        ?: activePage?.let { page -> manager.plugins.firstOrNull { it.pages.any { candidate -> candidate === page } }?.manifest?.id }
        ?: activeExternalSession?.let { (group, _) ->
            manager.plugins.firstOrNull { it.externalSessionGroups.any { candidate -> candidate === group } }?.manifest?.id
        }
    // Journal BEFORE plugin Content, including a retained Activity returning from another
    // Activity. A stopped/non-owner host list must never clear the foreground journal.
    val pageAdmitted = resumed && pageLease.beforeRender(selectedOwner)

    val hostStateHolder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()

    io.github.bytejuno.thetacore.ui.theme.ThetaTheme(manager = manager) {
        Surface(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (pendingShare) Box(Modifier.statusBarsPadding()) {
                    io.github.bytejuno.thetacore.entry.PendingQuickShareNotice()
                }
                if ((activeDataPage != null || activePage != null || activeExternalSession != null) && !pageAdmitted) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        Text(if (!resumed || !pageLease.ownsPage) strings.get(R.string.plugin_page_paused)
                            else strings.get(R.string.plugin_page_journal_blocked))
                        ThetaTextButton(onClick = { leavePage() }) { Text(strings.get(R.string.back_to_plugins)) }
                    }
                } else if (activeDataPage != null) {
                    PluginDataPage(manager, activeDataPage) { leavePage() }
                } else if (activePage != null) {
                    HostPluginPageContainer(onBack = { leavePage() }) {
                        activePage.Content()
                    }
                } else if (activeExternalSession != null && activeExternalSession.first !is io.github.bytejuno.thetacore.sdk.RemoteSessionProvider) {
                    HostPluginPageContainer(onBack = { leavePage() }) {
                        activeExternalSession.first.SessionDetail(activeExternalSession.second) { leavePage() }
                    }
                } else {
                    BackHandler(enabled = showPlugins && activePage == null && activeDataPage == null && activeExternalSession == null) { showPlugins = false }
                    io.github.bytejuno.thetacore.ui.theme.ThetaHostRoutes(showPlugins, hostStateHolder) { plugins ->
                        if (!plugins) {
                            androidx.compose.runtime.key(fullChatRequest) {
                                val remote = activeExternalSession?.let { selection ->
                                    val provider = selection.first as? io.github.bytejuno.thetacore.sdk.RemoteSessionProvider
                                        ?: return@let null
                                    io.github.bytejuno.thetacore.chat.RemoteRoute(
                                        provider, selection.second, close = { leavePage() },
                                        current = {
                                            pageLease.ownsPage && openExternalSession === selection &&
                                                manager.plugins.any { plugin -> plugin.externalSessionGroups.any { it === provider } }
                                        },
                                    )
                                }
                                io.github.bytejuno.thetacore.chat.ChatScreen(
                                    host = application,
                                    remote = remote,
                                    drafts = drafts,
                                    resumed = resumed && !showPlugins,
                                    wakeupRequest = pendingScriptPrompt ?: wakeupRequest,
                                    onWakeupConsumed = {
                                        if (scriptId == 0) onWakeupConsumed()
                                        else if (pendingScriptId == scriptId) pendingScriptId = 0
                                    },
                                    onPlugins = {
                                        magpieVisit = null
                                        pluginsInitialFilter = io.github.bytejuno.thetacore.ui.plugins.PluginFilter.ALL
                                        showPlugins = true
                                    },
                                    onPluginsData = {
                                        magpieVisit = null
                                        pluginsInitialFilter = io.github.bytejuno.thetacore.ui.plugins.PluginFilter.DATA
                                        showPlugins = true
                                    },
                                    onDiscoverMagpie = {
                                        pluginsInitialFilter = io.github.bytejuno.thetacore.ui.plugins.PluginFilter.ALL
                                        magpieVisit = java.util.UUID.randomUUID().toString()
                                        showPlugins = true
                                    },
                                    onOpenExternalSession = { group, sessionId ->
                                        val owner = manager.plugins.firstOrNull { it.externalSessionGroups.any { candidate -> candidate === group } }
                                        if (owner != null && pageLease.beforeRender(owner.manifest.id)) {
                                            openExternalSession = group to sessionId
                                        } else {
                                            error = uiText(R.string.page_journal_failed)
                                        }
                                    },
                                    onOpenPluginPage = { page ->
                                        val owner = manager.plugins.firstOrNull { it.pages.any { candidate -> candidate === page } }
                                        if (owner != null && pageLease.beforeRender(owner.manifest.id)) openPage = page
                                        else error = uiText(R.string.page_journal_failed)
                                    },
                                )
                            }
                        } else androidx.compose.runtime.key(magpieVisit) {
                            io.github.bytejuno.thetacore.ui.plugins.PluginsScreen(
                                manager = manager, onMarketStage = { id, version -> stage { manager.market.stage(id, version, it) } },
                                plugins = manager.plugins,
                                dataInventory = manager.dataInventory,
                                failures = manager.failures,
                                rejectedIds = manager.rejectedIds,
                                restorePolicy = restorePolicy,
                                resumeRequested = resumeRequested,
                                onBack = { showPlugins = false },
                                initialFilter = pluginsInitialFilter,
                                initialFocus = if (magpieVisit != null && !recovery && incoming == null)
                                    io.github.bytejuno.thetacore.ui.plugins.MarketFocus.MAGPIE else null,
                                onResume = {
                                    if (crashRecovery.requestResumeNextColdStart()) resumeRequested = true
                                    else error = uiText(R.string.recovery_save_failed)
                                },
                                error = error,
                                recovery = recovery,
                                staging = staging,
                                dataRecoveryBlocked = manager.dataRecoveryBlocked || restorePolicy.skipData,
                                hostEnvironment = hostEnvironment,
                                onRefreshEnvironment = { environmentRefreshSeq++ },
                                onOpenAccessibility = launchAccessibilitySettings,
                                onTool = { toolSelection = it },
                                onCancelReading = ::cancelReading,
                                onRetryCleanup = { operate { manager.retryImportCleanup() } },
                                onOpen = { page ->
                                    val owner = manager.plugins.firstOrNull { it.pages.any { candidate -> candidate === page } }
                                    if (owner != null && pageLease.beforeRender(owner.manifest.id)) openPage = page
                                    else error = uiText(R.string.page_journal_failed)
                                },
                                onPick = { picker.launch(arrayOf("*/*")) },
                                onPickData = { dataPicker.launch(arrayOf("*/*")) },
                                onPickSmart = { smartPicker.launch(arrayOf("*/*")) },
                                onRestartApp = { io.github.bytejuno.thetacore.plugin.restartThetaApp(application) },
                                onAskAiCreateScript = {
                                    pendingScriptId = ++scriptPromptSeq
                                    showPlugins = false
                                },
                                onOpenData = { page ->
                                    if (pageLease.beforeRender(page.selection.manifest.id)) dataPage = page
                                    else error = uiText(R.string.page_journal_failed)
                                },
                                onToggleData = { plugin -> operate { manager.setDataEnabled(plugin.id, !plugin.state.enabled) } },
                                onUninstallData = { dataUninstall = it.id },
                                onToggle = { plugin -> operate { manager.setEnabled(plugin.manifest.id, !plugin.enabled) } },
                                onUninstall = { plugin -> clearData = false; uninstalling = plugin },
                                onRollback = { rollingBack = it },
                                onRemoveRejected = { removingRejected = it },
                                onReenableHook = { id -> operate { manager.reenableMarketHook(id) } },
                                onReenableScript = { id -> operate { manager.reenableMarketScript(id) } },
                                onPublishEmbeddedHook = { plugin -> operate { manager.publishEmbeddedHookForPlugin(plugin.manifest.id) } },
                                onResetHookQuarantine = { target ->
                                    val action = io.github.bytejuno.thetacore.hook.HookHost.beginAction()
                                    scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                                        io.github.bytejuno.thetacore.hook.HookHost.runAction(action) {
                                            io.github.bytejuno.thetacore.hook.HookHost.resetQuarantine(application, target, action)
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
            toolSelection?.let { selection ->
                HostToolDialog(manager, selection, onClose = { toolSelection = null })
            }
            importKindUri?.let { uri ->
                io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog(
                    title = strings.get(R.string.import_kind_title),
                    message = strings.get(R.string.import_kind_notice),
                    confirmLabel = strings.get(R.string.data_zip),
                    dismissLabel = strings.get(R.string.code_apk),
                    confirmEnabled = !staging && !manager.dataRecoveryBlocked && !restorePolicy.skipData,
                    dismissEnabled = !staging,
                    onConfirm = { importKindUri = null; stageUri(uri, data = true) },
                    onDismiss = { importKindUri = null; stageUri(uri) },
                )
            }
            stagedLocalHook?.let { localHook ->
                val desc = localHook.hook.descriptor
                val signerLabel = localHook.hook.signers.ifBlank { strings.get(R.string.hook_signer_unsigned) }
                io.github.bytejuno.thetacore.ui.theme.ThetaDialog(
                    title = strings.get(R.string.import_smart_hook_title),
                    onDismissRequest = { localHook.file.delete(); stagedLocalHook = null },
                    confirmLabel = strings.get(R.string.import_smart_confirm_install),
                    onConfirm = {
                        stagedLocalHook = null
                        operate { manager.installLocalHook(localHook) }
                    },
                    dismissLabel = strings.get(R.string.cancel),
                    onDismiss = { localHook.file.delete(); stagedLocalHook = null },
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(
                            strings.get(
                                R.string.import_smart_hook_metadata,
                                desc.id,
                                desc.version,
                                desc.displayTargets,
                                desc.displayScopes,
                                signerLabel,
                            ),
                        )
                        if (!HookHost.isConnected) {
                            Text(strings.get(R.string.market_hook_framework_required), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
            stagedLocalScriptZip?.let { localScript ->
                val m = localScript.manifest
                io.github.bytejuno.thetacore.ui.theme.ThetaDialog(
                    title = strings.get(R.string.import_smart_script_zip_title),
                    onDismissRequest = { localScript.file.delete(); stagedLocalScriptZip = null },
                    confirmLabel = strings.get(R.string.import_smart_confirm_install),
                    onConfirm = {
                        stagedLocalScriptZip = null
                        operate { manager.installLocalScriptZip(localScript) }
                    },
                    dismissLabel = strings.get(R.string.cancel),
                    onDismiss = { localScript.file.delete(); stagedLocalScriptZip = null },
                ) {
                    Text(
                        strings.get(
                            R.string.import_smart_script_zip_metadata,
                            m.name,
                            m.id,
                            m.version,
                            m.versionCode,
                            m.tools.size,
                        ),
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                    )
                }
            }
            stagedLocalScriptFile?.let { localFile ->
                io.github.bytejuno.thetacore.ui.theme.ThetaDialog(
                    title = strings.get(R.string.import_smart_script_file_title),
                    onDismissRequest = { stagedLocalScriptFile = null },
                    confirmLabel = strings.get(R.string.import_smart_confirm_install),
                    onConfirm = {
                        stagedLocalScriptFile = null
                        operate { manager.installLocalScriptFile(localFile) }
                    },
                    dismissLabel = strings.get(R.string.cancel),
                    onDismiss = { stagedLocalScriptFile = null },
                ) {
                    Text(
                        strings.get(
                            R.string.import_smart_script_file_metadata,
                            localFile.toolName,
                            localFile.extension,
                            localFile.content.length,
                        ),
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                    )
                }
            }
            stagedScript?.let { scriptStage ->
                val importSession = checkNotNull(requests.current).session
                io.github.bytejuno.thetacore.ui.plugins.MarketScriptConfirmation(scriptStage, importSession,
                    dismiss = { stagedScript = null; operate { manager.discardImport(importSession) } },
                    install = { authority ->
                        stagedScript = null
                        operate { manager.installMarketScript(scriptStage, importSession, authority) }
                    })
            }
            stagedHook?.let { hookStage ->
                val importSession = checkNotNull(requests.current).session
                MarketHookInstallDialog(
                    hookStage = hookStage,
                    importSession = importSession,
                    onConfirm = { authority ->
                        stagedHook = null
                        operate { manager.installMarketHook(hookStage, importSession, marketAuthorityAcknowledged = authority) }
                    },
                    onDismiss = {
                        stagedHook = null
                        operate { manager.discardImport(importSession) }
                    },
                )
            }
            stagedData?.let { plugin ->
                val importSession = checkNotNull(requests.current).session
                io.github.bytejuno.thetacore.ui.theme.ThetaDialog(
                    title = strings.get(R.string.data_confirm_title),
                    onDismissRequest = { stagedData = null; operate { manager.discardImport(importSession) } },
                    confirmLabel = strings.get(R.string.confirm_zip),
                    onConfirm = {
                        stagedData = null
                        operate {
                            manager.installData(
                                importSession,
                                plugin,
                                plugin.sha256,
                                acknowledged = true,
                                marketAuthorityAcknowledged = importSession.marketConfirmation != null,
                            )
                        }
                    },
                    confirmEnabled = !manager.dataRecoveryBlocked && !restorePolicy.skipData,
                    dismissLabel = strings.get(R.string.cancel),
                    onDismiss = { stagedData = null; operate { manager.discardImport(importSession) } },
                ) {
                    DataInstallDetails(
                        plugin = plugin,
                        extraDetails = { MarketAuthorityNotice(importSession) },
                    )
                }
            }
            dataUninstall?.let { id ->
                io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog(
                    title = strings.get(R.string.uninstall_data_title, id),
                    message = strings.get(R.string.uninstall_data_notice),
                    confirmLabel = strings.get(R.string.uninstall_data),
                    dismissLabel = strings.get(R.string.cancel),
                    destructive = true,
                    onConfirm = { dataUninstall = null; operate { manager.uninstallData(id) } },
                    onDismiss = { dataUninstall = null },
                )
            }
            staged?.let { plugin ->
                val importSession = checkNotNull(requests.current).session
                val installed = manager.plugins.firstOrNull { it.manifest.id == plugin.manifest.id }
                val isUpdate = installed != null && plugin.manifest.versionCode > installed.manifest.versionCode
                val market = manager.peekMarket()
                io.github.bytejuno.thetacore.ui.plugins.CodePluginInstallDialog(
                    plugin = plugin,
                    importSession = importSession,
                    isUpdate = isUpdate,
                    hostEnvironment = hostEnvironment,
                    onOpenAccessibility = launchAccessibilitySettings,
                    onConfirm = { allowCodeOnlyRollback, authority, publishEmbeddedHook ->
                        staged = null
                        operate {
                            manager.install(
                                plugin,
                                importSession,
                                allowCodeOnlyRollback = allowCodeOnlyRollback,
                                marketAuthorityAcknowledged = authority,
                                publishEmbeddedHook = publishEmbeddedHook,
                            )
                        }
                    },
                    onDismiss = {
                        staged = null
                        operate { manager.discardImport(importSession) }
                    },
                    previousVersion = installed?.manifest?.version,
                    marketLocales = market?.stats?.get(plugin.manifest.id)?.locales,
                    isOfficialMarket = market?.isCustomSource == false,
                )
            }
            removingRejected?.let { id ->
                io.github.bytejuno.thetacore.ui.theme.ThetaConfirmDialog(
                    title = strings.get(R.string.rejected_uninstall_title, id),
                    message = strings.get(R.string.rejected_uninstall_notice),
                    confirmLabel = strings.get(R.string.delete_package_data),
                    dismissLabel = stringResource(R.string.cancel),
                    destructive = true,
                    onConfirm = {
                        removingRejected = null
                        operate { manager.uninstallRejected(id) }
                    },
                    onDismiss = { removingRejected = null },
                )
            }
            rollingBack?.let { plugin ->
                io.github.bytejuno.thetacore.ui.theme.ThetaDialog(
                    title = strings.get(R.string.rollback_title, plugin.manifest.name),
                    onDismissRequest = { rollingBack = null },
                    confirmLabel = strings.get(R.string.confirm_rollback),
                    onConfirm = {
                        rollingBack = null
                        operate { manager.rollback(plugin.manifest.id) }
                    },
                    confirmEnabled = plugin.canRollback && plugin.updateObservation != null && !plugin.busy && !plugin.pendingDelete,
                    dismissLabel = stringResource(R.string.cancel),
                    onDismiss = { rollingBack = null },
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val observation = plugin.updateObservation
                        Text(when (observation?.dataRestorable) {
                            false -> strings.get(R.string.rollback_code_only_detail)
                            true -> strings.get(R.string.rollback_normal_detail)
                            null -> strings.get(R.string.rollback_unavailable)
                        })
                        observation?.let { Text(strings.get(R.string.rollback_versions, it.to, it.from)) }
                    }
                }
            }
            uninstalling?.let { plugin ->
                io.github.bytejuno.thetacore.ui.theme.ThetaDialog(
                    title = strings.get(R.string.uninstall_title, plugin.manifest.name),
                    onDismissRequest = { uninstalling = null },
                    confirmLabel = strings.get(R.string.confirm_uninstall),
                    onConfirm = {
                        val deleteData = clearData
                        uninstalling = null
                        operate { manager.uninstall(plugin.manifest.id, deleteData) }
                    },
                    dismissLabel = stringResource(R.string.cancel),
                    onDismiss = { uninstalling = null },
                    destructive = true,
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(strings.get(R.string.uninstall_notice))
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(clearData, role = Role.Checkbox, onValueChange = withToggleFeedback { clearData = it }),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            io.github.bytejuno.thetacore.ui.theme.ThetaCheckbox(checked = clearData, onCheckedChange = null)
                            Text(strings.get(R.string.delete_plugin_data))
                        }
                    }
                }
            }
            io.github.bytejuno.thetacore.browser.BrowserTakeoverOverlay(
                io.github.bytejuno.thetacore.browser.BrowserRuntime.get(context).controller,
            )
            io.github.bytejuno.thetacore.overlay.BallShortcutPanel(application, resumed)
            io.github.bytejuno.thetacore.overlay.ForegroundControlHint(application.floatingProgress)
        }
    }
}

@Composable
internal fun HostPluginPageContainer(
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    val registry = remember { io.github.bytejuno.thetacore.settings.HostBackSurfaceRegistry() }
    val innerOwnsSurface = registry.activeSurfaces > 0
    io.github.bytejuno.thetacore.settings.SettingsBackSurface(
        onBack = onBack,
        canGoBack = !innerOwnsSurface,
        interceptBack = !innerOwnsSurface,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            io.github.bytejuno.thetacore.settings.LocalHostBackSurfaceRegistry provides registry,
            io.github.bytejuno.thetacore.sdk.ui.LocalThetaPageBack provides onBack,
            io.github.bytejuno.thetacore.ui.theme.LocalHostSystemBarsConsumed provides !innerOwnsSurface,
        ) {
            Box(
                if (innerOwnsSurface) Modifier.fillMaxSize()
                else Modifier.fillMaxSize().safeDrawingPadding(),
            ) {
                content()
            }
        }
    }
}

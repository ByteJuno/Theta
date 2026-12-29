package io.github.bytejuno.thetacore.screen

import android.content.Context
import android.view.WindowManager
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.root.*
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolRisk
import kotlinx.coroutines.*
import java.io.File

internal suspend fun ToolEnv.approveRootRecheck(summary: String) = requestApproval(summary, ToolRisk.ROOT)

internal object ScreenRuntime {
    @Volatile var captureVisibilityHook: ScreenCaptureVisibilityHook? = null
    @Volatile var mainScreenGuard: MainScreenControlGuard? = null
    @Volatile var disarmMainScreenRun: ((String?) -> Unit)? = null
    @Volatile var onGestureCancelledByUser: (() -> Unit)? = null
    private val mainRootInputScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var mainRootInputClient: RootMainScreenClient? = null

    private fun mainRootInput(app: Context): RootMainScreenClient =
        mainRootInputClient ?: synchronized(this) {
            mainRootInputClient ?: RootMainScreenClient(
                transport = io.github.bytejuno.thetacore.screen.virtualdisplay.RootVirtualDisplayTransport(app),
                resolveLaunchComponent = { pkg ->
                    app.packageManager.getLaunchIntentForPackage(pkg)?.component?.flattenToString()
                },
                actionSentText = { app.getString(R.string.screen_action_sent) },
                appMissingText = { app.getString(R.string.screen_app_missing) },
                actionUnknownText = { app.getString(R.string.screen_action_unknown) },
                scope = mainRootInputScope,
            ).also { mainRootInputClient = it }
        }

    fun tools(
        context: Context,
        supportsImages: (String) -> Boolean = { false },
        chatFeatures: Boolean = false,
    ): List<Tool> {
        val app = context.applicationContext
        val apps = ScreenApps(app)
        // Only the chat catalog has a session owner and the host's runtime approval hook.
        val features = if (chatFeatures) ScreenFeatures(app) else null
        val root = RootScreenBackend(
            context = app,
            bridge = RootBridge(SuRootBackend(File(app.noBackupFilesDir, "root-calls"))),
            persistentInput = mainRootInput(app),
        )
        val accessibility = object : ScreenControlBackend {
            override val ready get() = ThetaAccessibilityService.connected != null
            override suspend fun execute(action: ScreenAction): ScreenReply {
                val service = ThetaAccessibilityService.connected
                    ?: return unavailableScreenReply(app.getString(R.string.screen_permission_required))
                return if (action.name == "app_launch") ScreenReply(withContext(Dispatchers.Main.immediate) {
                    ScreenApps(service).launch(action.text("packageName"))
                }) else service.execute(action)
            }
        }
        // Pair before/after against the same hook even if the overlay is replaced during capture.
        val visibility = object : ScreenCaptureVisibilityHook {
            private var active: ScreenCaptureVisibilityHook? = null
            override suspend fun beforeCapture() { active = captureVisibilityHook; active?.beforeCapture() }
            override suspend fun afterCapture() { try { active?.afterCapture() } finally { active = null } }
        }
        val displaySize: () -> Pair<Int, Int> = {
            runCatching {
                val wm = app.getSystemService(WindowManager::class.java)
                val bounds = wm?.currentWindowMetrics?.bounds
                if (bounds != null && bounds.width() > 0 && bounds.height() > 0) {
                    bounds.width() to bounds.height()
                } else {
                    val dm = app.resources.displayMetrics
                    dm.widthPixels.coerceAtLeast(1) to dm.heightPixels.coerceAtLeast(1)
                }
            }.getOrDefault(1080 to 2400)
        }
        val confirmRoot: suspend (ToolEnv) -> Boolean = { env ->
            RootRuntime.confirmForScreen(app) {
                env.approveRootRecheck(app.getString(R.string.screen_root_recheck))
            }
        }
        val control = ScreenController(
            preferredRoute = io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayRuntime.get(app).route(confirmRoot),
            root = root,
            accessibility = accessibility,
            unavailableMessage = { app.getString(R.string.screen_permission_required) },
            visibility = visibility,
            ensureAccessibilityReady = { AccessibilityEnhancerRuntime.get(app).ensureAutomatically() },
            displaySizeProvider = displaySize,
            afterActionPolicy = DefaultScreenAfterActionPolicy,
            activityProvider = { ThetaAccessibilityService.connected?.activityFor(android.view.Display.DEFAULT_DISPLAY) },
            treeCollector = { maxNodes -> ThetaAccessibilityService.connected?.collectCompactTree(maxNodes) },
            confirmRoot = confirmRoot,
            mainScreenGuardProvider = { mainScreenGuard },
        )
        val appBackend = object : ScreenControlBackend {
            override val ready = true
            override suspend fun execute(action: ScreenAction) = ScreenReply(withContext(Dispatchers.IO) {
                when (action.name) {
                    "app_search" -> apps.search(
                        query = action.text("query"),
                        includeSystem = action.boolean("includeSystem", false),
                        limit = action.number("limit", 15),
                    )
                    else -> apps.list()
                }
            })
        }
        val appControl = ScreenController(appBackend, accessibility, { app.getString(R.string.screen_permission_required) })
        return ScreenTool.descriptions.keys.map {
            ScreenTool(it, if (it in setOf("app_list", "app_search")) appControl else control, features, supportsImages)
        } + io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayRuntime.get(app).presentToUserTool()
    }
}

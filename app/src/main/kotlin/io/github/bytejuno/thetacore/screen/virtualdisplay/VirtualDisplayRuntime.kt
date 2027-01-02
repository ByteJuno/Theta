package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.view.Display
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.screen.ThetaAccessibilityService
import io.github.bytejuno.thetacore.sdk.Tool
import io.github.bytejuno.thetacore.sdk.ToolRisk
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

internal class VirtualDisplayRuntime private constructor(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = VirtualDisplayPreferences(context.noBackupFilesDir.toPath())
    private val enabled = MutableStateFlow(store.read())
    val preference = enabled.asStateFlow()
    private val channelStore = context.getSharedPreferences("virtual_display_channel", Context.MODE_PRIVATE)
    private val selected = MutableStateFlow(runCatching {
        VirtualDisplayChannel.valueOf(channelStore.getString("channel", "AUTO")!!)
    }.getOrDefault(VirtualDisplayChannel.AUTO))
    val channel = selected.asStateFlow()
    val session = VirtualDisplaySession(SelectingVirtualDisplayTransport({ channel.value },
        RootVirtualDisplayTransport(context), ShizukuVirtualDisplayTransport(context)), scope = scope,
        executionId = controlRoutes::executionId)
    suspend fun setChannel(value: VirtualDisplayChannel) = withContext(Dispatchers.IO) {
        if (!channelStore.edit().putString("channel", value.name).commit()) throw java.io.IOException("Channel save failed")
        selected.value = value
        session.requestStop(); session.stop()
    }
    suspend fun setPreferred(value: Boolean) = withContext(Dispatchers.IO) {
        store.write(value)
        enabled.value = value
        if (!value) { session.requestStop(); session.stop() }
    }
    // Publish a successful handoff immediately, without granting consent for future actions.
    private fun markRunOnMain(runId: String) {
        runCanvasOverrides[runId] = RequestedDisplay.MAIN
        controlRoutes.routed(runId, RequestedDisplay.MAIN)
    }
    fun presentToUserTool(): Tool = PresentToUserTool(
        session = session,
        markRunOnMain = ::markRunOnMain,
        launchOnMain = { pkg ->
            runCatching {
                val intent = requireNotNull(context.packageManager.getLaunchIntentForPackage(pkg))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(
                    intent,
                    ActivityOptions.makeBasic().setLaunchDisplayId(Display.DEFAULT_DISPLAY).toBundle(),
                )
            }.isSuccess
        },
    )
    fun route(confirmRoot: suspend (io.github.bytejuno.thetacore.sdk.ToolEnv) -> Boolean = { false }) = VirtualDisplayRoute(
        { preference.value }, session,
        collect = { id, n -> ThetaAccessibilityService.connected?.collectCompactTree(n, displayId = id) },
        component = { context.packageManager.getLaunchIntentForPackage(it)?.component?.flattenToString() },
        confirmRoot = { env -> if (channel.value == VirtualDisplayChannel.SHIZUKU) false else confirmRoot(env) },
        mainForegroundPackage = { ThetaAccessibilityService.connected?.currentForegroundPackage() },
        ownPackage = context.packageName,
        confirmMainSwitch = { env -> env.requestApproval(context.getString(R.string.virtual_main_switch_approval), ToolRisk.DEVICE_CONTROL) },
        runCanvasOverrides = runCanvasOverrides,
        approvedMainRuns = approvedMainRuns,
        routed = controlRoutes::routed,
    )

    companion object {
        val controlRoutes = ScreenControlRoutes()
        private val runCanvasOverrides = ConcurrentHashMap<String, RequestedDisplay>()
        private val approvedMainRuns: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
        fun bindExecution(runId: String, executionId: String) = controlRoutes.bind(runId, executionId)
        @Volatile private var instance: VirtualDisplayRuntime? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: VirtualDisplayRuntime(context.applicationContext).also { instance = it }
        }
        fun finish(runId: String, executionId: String): Boolean {
            val released = controlRoutes.release(runId, executionId) ?: return false
            runCanvasOverrides.remove(runId)
            approvedMainRuns.remove(runId)
            instance?.session?.requestStop(runId)
            return released.returnToChat
        }
    }
}

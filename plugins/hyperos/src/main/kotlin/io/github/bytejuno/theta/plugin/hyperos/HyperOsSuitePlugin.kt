package io.github.bytejuno.theta.plugin.hyperos

import androidx.compose.runtime.*
import io.github.bytejuno.theta.plugin.hyperos.HyperOsHook.Feature
import io.github.bytejuno.thetacore.sdk.*
import io.github.bytejuno.thetacore.sdk.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HyperOsSuitePlugin : ThetaPlugin {
    override suspend fun onEnable(ctx: PluginContext) {
        ctx.register(HyperOsSettings(ctx))
    }
}

internal fun switchValue(raw: String): Boolean = when (raw.trim()) {
    "1" -> true
    "0", "null" -> false
    else -> error("Unexpected settings response")
}

private class HyperOsSettings(private val ctx: PluginContext) : SettingsPage {
    override val id = "hyperos_suite_settings"
    override val title = "HyperOS 深度集成套件"
    override val summary = "电源键唤醒 Theta、长按导航条使用 Google 一圈即搜"

    @Composable
    override fun Content() {
        var values by remember { mutableStateOf(emptyMap<Feature, Boolean>()) }
        var states by remember { mutableStateOf(emptyMap<String, HookRuntimeState>()) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()

        fun refresh(change: Feature? = null, enable: Boolean = false) {
            if (busy) return
            busy = true
            error = false
            scope.launch {
                try {
                    states = withContext(Dispatchers.IO) {
                        ctx.hooks.refresh().filter { it.id == ctx.pluginId }.associate { it.target to it.state }
                    }
                    values = withContext(Dispatchers.IO) {
                        Feature.values().associateWith { feature ->
                            val cmd = if (feature == change) feature.updateCommand(enable) else feature.readCommand()
                            val result = ctx.terminal.exec(cmd, mode = TerminalMode.ROOT, timeoutMs = 8_000L)
                            check(result.isSuccess)
                            val value = switchValue(result.stdout)
                            if (feature == change) check(value == enable && result.stdout.trim() != "null")
                            value
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    values = emptyMap()
                    error = true
                } finally {
                    busy = false
                }
            }
        }

        LaunchedEffect(ctx) { refresh() }
        ThetaSettingsPage(title = title) {
            if (busy) ThetaLinearProgress()
            ThetaSectionTitle("唤醒与识屏")
            ThetaCard {
                Feature.values().forEachIndexed { index, feature ->
                    if (index > 0) ThetaDivider()
                    val power = feature == Feature.POWER
                    ThetaSwitchRow(
                        title = if (power) "长按电源键唤醒 Theta" else "长按导航条使用 Google 一圈即搜",
                        subtitle = if (power) "请先在系统中将长按电源键设为唤醒语音助理。关机和 SOS 操作不受影响。"
                            else "支持小爱接收的导航条和 Home 长按识屏。系统可能将屏幕内容提供给 Google。",
                        checked = values[feature] == true,
                        enabled = !busy && feature in values,
                        onCheckedChange = { refresh(feature, it) },
                    )
                }
            }
            if (error) ThetaHintText("未能确认设置。请检查 Root 授权并刷新。")
            ThetaSectionTitle("作用域")
            ThetaCard {
                Feature.values().forEachIndexed { index, feature ->
                    if (index > 0) ThetaDivider()
                    val status = when (states[feature.target]) {
                        HookRuntimeState.ACTIVE -> "已加载"
                        HookRuntimeState.PENDING_RESTART -> "等待进程重新加载"
                        HookRuntimeState.SCOPE_MISSING -> "未授权作用域"
                        HookRuntimeState.DISABLED -> "已停用"
                        HookRuntimeState.QUARANTINED, HookRuntimeState.CIRCUIT_OPEN,
                        HookRuntimeState.ERROR -> "请查看宿主诊断"
                        else -> "尚未检测到"
                    }
                    val label = if (feature == Feature.POWER) "系统框架" else "小爱语音"
                    ThetaHintText("$label · $status")
                }
                ThetaDivider()
                ThetaLinkRow(title = "刷新配置和运行状态", onClick = { refresh() }, enabled = !busy)
            }
            ThetaHintText("请在 Theta 和 LSPosed 中启用需要的作用域。已加载仅代表插件进入目标进程，实际效果取决于系统版本和权限。")
        }
    }
}

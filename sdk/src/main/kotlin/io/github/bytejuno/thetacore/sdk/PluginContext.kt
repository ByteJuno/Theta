package io.github.bytejuno.thetacore.sdk

import android.content.Context
import io.github.bytejuno.thetacore.sdk.protocol.BlobStore
import io.github.bytejuno.thetacore.sdk.protocol.UnsupportedBlobStore
import java.io.File
import kotlinx.coroutines.CoroutineScope

/** 宿主交给插件的上下文。 */
interface PluginContext {
    val pluginId: String
    val hostApiLevel: Int
    val appContext: Context

    /** 停用时取消。 */
    val scope: CoroutineScope

    /** 插件私有目录。 */
    val dataDir: File

    /** 宿主管理的普通设置，与 dataDir 一同快照和回滚。 */
    val prefs: PluginPrefs

    /** 加密落盘的设置；完整信任同进程插件之间不构成保密边界。 */
    val secrets: PluginSecrets

    /** 宿主共享大对象存储（API 等级 2）。默认桩实现以保持 API 等级 1 二进制兼容。 */
    val blobs: BlobStore get() = UnsupportedBlobStore

    /** 模型推理直通桥（API 等级 2）。调用宿主当前或任意已配置模型进行流式/非流式推理。 */
    val models: ModelBridge get() = UnsupportedModelBridge

    /** 本地终端、Linux 环境、Root 与 Shizuku 执行桥（API 等级 2）。 */
    val terminal: TerminalBridge get() = UnsupportedTerminalBridge

    /** 共享工作区与任意设备文件直通访问桥（API 等级 2）。 */
    val workspace: WorkspaceBridge get() = UnsupportedWorkspaceBridge

    /** 屏幕观测、控屏操作与后台虚拟屏桥（API 等级 2）。 */
    val screen: ScreenBridge get() = UnsupportedScreenBridge

    /** 内置共享浏览器桥（API 等级 2），支持离屏加载、手动接管与主线程底层 WebView 直通访问。 */
    val browser: BrowserBridge get() = UnsupportedBrowserBridge

    /** 会话与多子 Agent 编排桥（API 等级 2）。默认桩实现以保持 API 等级 1 二进制兼容。 */
    val sessions: SessionBridge get() = UnsupportedSessionBridge

    /** Optional host-managed foreground execution for ongoing plugin work. */
    val keepAlive: KeepAliveBridge get() = UnsupportedKeepAliveBridge

    /** 只读 Hook 运行态与诊断信息桥（API 等级 2）。默认桩实现以保持 API 等级 1 二进制兼容。 */
    val hooks: HookStatusBridge get() = UnsupportedHookStatusBridge

    fun register(extension: Extension): Registration

    /** 登记自己开的线程、广播接收器等。 */
    fun onCleanup(action: () -> Unit): Registration
}

/** 同一插件内 `id` 不能重复。 */
interface Extension {
    val id: String
}

/** 撤销宿主注册。不代表插件的代码已经停止。 */
fun interface Registration {
    fun revoke()
}

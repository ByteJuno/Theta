package io.github.bytejuno.thetacore.sdk

import kotlinx.serialization.json.JsonObject

/** Snapshot of host screen control & background virtual display readiness (API Level 2). */
interface ScreenCapabilityStatus {
    val rootReady: Boolean
    val accessibilityReady: Boolean
    val shizukuReady: Boolean
    val virtualDisplayPreferred: Boolean
    val virtualDisplayActive: Boolean
    val virtualDisplayId: Int?
}

fun screenCapabilityStatus(
    rootReady: Boolean = false,
    accessibilityReady: Boolean = false,
    shizukuReady: Boolean = false,
    virtualDisplayPreferred: Boolean = false,
    virtualDisplayActive: Boolean = false,
    virtualDisplayId: Int? = null,
): ScreenCapabilityStatus = ScreenCapabilityStatusImpl(
    rootReady = rootReady,
    accessibilityReady = accessibilityReady,
    shizukuReady = shizukuReady,
    virtualDisplayPreferred = virtualDisplayPreferred,
    virtualDisplayActive = virtualDisplayActive,
    virtualDisplayId = virtualDisplayId,
)

/** Snapshot of the host's background virtual display session. */
interface ScreenVirtualDisplayInfo {
    val active: Boolean
    val displayId: Int?
    val activePackageName: String?
    val closing: Boolean
}

fun screenVirtualDisplayInfo(
    active: Boolean = false,
    displayId: Int? = null,
    activePackageName: String? = null,
    closing: Boolean = false,
): ScreenVirtualDisplayInfo = ScreenVirtualDisplayInfoImpl(
    active = active,
    displayId = displayId,
    activePackageName = activePackageName,
    closing = closing,
)

/**
 * Host direct bridge on [PluginContext] for screen observation, capture,
 * accessibility UI tree inspection, touch/text actions, and background virtual display control (API Level 2).
 */
interface ScreenBridge {
    suspend fun status(): ScreenCapabilityStatus

    suspend fun observe(
        includeTree: Boolean = true,
        includeScreenshot: Boolean = false,
        annotate: Boolean = false,
        maxNodes: Int = 80,
    ): ToolResult

    suspend fun capture(): ToolResult

    suspend fun uiTree(maxNodes: Int = 80): ToolResult

    /**
     * Executes any host screen action directly (e.g. `screen_tap`, `screen_tap_element`,
     * `screen_long_press`, `screen_swipe`, `screen_scroll`, `screen_input_text`, `screen_key`,
     * `screen_wait`, `screen_zoom`, `app_launch`, `app_list`, `app_search`).
     */
    suspend fun executeAction(
        actionName: String,
        args: JsonObject = JsonObject(emptyMap()),
    ): ToolResult

    suspend fun virtualDisplayStatus(): ScreenVirtualDisplayInfo
    suspend fun setVirtualDisplayPreferred(enabled: Boolean)
    suspend fun stopVirtualDisplay()
}

internal object UnsupportedScreenBridge : ScreenBridge {
    private fun unsupported(): Nothing =
        throw UnsupportedOperationException("ScreenBridge is not available in this PluginContext")

    override suspend fun status(): ScreenCapabilityStatus = unsupported()
    override suspend fun observe(includeTree: Boolean, includeScreenshot: Boolean, annotate: Boolean, maxNodes: Int): ToolResult = unsupported()
    override suspend fun capture(): ToolResult = unsupported()
    override suspend fun uiTree(maxNodes: Int): ToolResult = unsupported()
    override suspend fun executeAction(actionName: String, args: JsonObject): ToolResult = unsupported()
    override suspend fun virtualDisplayStatus(): ScreenVirtualDisplayInfo = unsupported()
    override suspend fun setVirtualDisplayPreferred(enabled: Boolean) = unsupported()
    override suspend fun stopVirtualDisplay() = unsupported()
}

private class ScreenCapabilityStatusImpl(
    override val rootReady: Boolean,
    override val accessibilityReady: Boolean,
    override val shizukuReady: Boolean,
    override val virtualDisplayPreferred: Boolean,
    override val virtualDisplayActive: Boolean,
    override val virtualDisplayId: Int?,
) : ScreenCapabilityStatus

private class ScreenVirtualDisplayInfoImpl(
    override val active: Boolean,
    override val displayId: Int?,
    override val activePackageName: String?,
    override val closing: Boolean,
) : ScreenVirtualDisplayInfo

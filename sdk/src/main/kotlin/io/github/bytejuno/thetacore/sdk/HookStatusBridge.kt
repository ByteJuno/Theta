package io.github.bytejuno.thetacore.sdk

/** Live runtime state reported for a published Hook slot (API level 2). */
enum class HookRuntimeState {
    UNKNOWN,
    NOT_PUBLISHED,
    DISABLED,
    ACTIVE,
    PENDING_RESTART,
    SCOPE_MISSING,
    CIRCUIT_OPEN,
    QUARANTINED,
    ERROR,
}

/**
 * Snapshot of a Hook slot's published and observed target-process state (API level 2).
 * Uses a regular class (not a Kotlin data class) to keep binary compatibility across SDK updates.
 */
class HookSlotStatus(
    val id: String,
    val target: String,
    val enabled: Boolean,
    val publishedVersionCode: Long,
    val loadedVersionCode: Long? = null,
    val state: HookRuntimeState = HookRuntimeState.UNKNOWN,
    val scopeGranted: Boolean? = null,
    val requiresReboot: Boolean = false,
    val keepRunningOnUpdate: Boolean = false,
    val lastError: String? = null,
    val diagnosticLogs: List<String> = emptyList(),
    val updatedAtMillis: Long = 0L,
    val processName: String? = null,
    val pid: Int = 0,
    val bootCount: Long = -1L,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HookSlotStatus) return false
        return id == other.id &&
            target == other.target &&
            enabled == other.enabled &&
            publishedVersionCode == other.publishedVersionCode &&
            loadedVersionCode == other.loadedVersionCode &&
            state == other.state &&
            scopeGranted == other.scopeGranted &&
            requiresReboot == other.requiresReboot &&
            keepRunningOnUpdate == other.keepRunningOnUpdate &&
            lastError == other.lastError &&
            diagnosticLogs == other.diagnosticLogs &&
            updatedAtMillis == other.updatedAtMillis &&
            processName == other.processName &&
            pid == other.pid &&
            bootCount == other.bootCount
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + target.hashCode()
        result = 31 * result + enabled.hashCode()
        result = 31 * result + publishedVersionCode.hashCode()
        result = 31 * result + (loadedVersionCode?.hashCode() ?: 0)
        result = 31 * result + state.hashCode()
        result = 31 * result + (scopeGranted?.hashCode() ?: 0)
        result = 31 * result + requiresReboot.hashCode()
        result = 31 * result + keepRunningOnUpdate.hashCode()
        result = 31 * result + (lastError?.hashCode() ?: 0)
        result = 31 * result + diagnosticLogs.hashCode()
        result = 31 * result + updatedAtMillis.hashCode()
        result = 31 * result + (processName?.hashCode() ?: 0)
        result = 31 * result + pid
        result = 31 * result + bootCount.hashCode()
        return result
    }

    override fun toString(): String =
        "HookSlotStatus(id=$id, target=$target, enabled=$enabled, " +
            "publishedVersionCode=$publishedVersionCode, loadedVersionCode=$loadedVersionCode, " +
            "state=$state, scopeGranted=$scopeGranted, requiresReboot=$requiresReboot, " +
            "keepRunningOnUpdate=$keepRunningOnUpdate, lastError=$lastError, " +
            "processName=$processName, pid=$pid, bootCount=$bootCount)"
}

/** Read-only bridge exposing live Hook runtime status to plugin settings and tools (API level 2). */
interface HookStatusBridge {
    fun statusForPlugin(hookId: String): HookSlotStatus? = null
    fun statusForTarget(target: String): HookSlotStatus? = null
    fun listStatuses(): List<HookSlotStatus> = emptyList()
    fun refresh(): List<HookSlotStatus> = listStatuses()
}

/** Default no-op [HookStatusBridge] used for API level 1/2 compatibility when unavailable. */
object UnsupportedHookStatusBridge : HookStatusBridge

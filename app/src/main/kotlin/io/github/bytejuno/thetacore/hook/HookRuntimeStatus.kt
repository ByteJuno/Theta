package io.github.bytejuno.thetacore.hook

import io.github.bytejuno.thetacore.sdk.HookRuntimeState
import io.github.bytejuno.thetacore.sdk.HookSlotStatus
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

internal const val HOOK_RUNTIME_AUTHORITY = "io.github.bytejuno.thetacore.hookruntime"
internal const val HOOK_RUNTIME_METHOD_REPORT = "report"
internal const val HOOK_RUNTIME_TOKEN_KEY = "runtime.report.token"
internal const val HOOK_RUNTIME_TOKEN_PREF = "theta-hook-runtime-token"
internal const val HOOK_RUNTIME_TOKEN_VALUE_KEY = "token"
internal const val HOOK_RUNTIME_DIR_SYSTEM = "/data/system/theta-hook-s1"
internal const val HOOK_RUNTIME_MAX_LOGS = 24
internal const val HOOK_RUNTIME_MAX_ERROR_CHARS = 512
internal const val HOOK_RUNTIME_MAX_JSON_BYTES = 16 * 1024

/**
 * Allows an already-loaded system-framework Hook to stay active across a same-ID update until
 * reboot, avoiding a silent dead window. Never applies to `HOOK_TARGET`, ordinary apps, explicit
 * disables, or different plugin IDs.
 */
internal fun shouldKeepRunningOnUpdate(
    target: String,
    activeId: String,
    currentSelectionRaw: String?,
    currentEnabled: Boolean,
): Boolean {
    if (!HookTargetPolicy.isSystemTarget(target)) return false
    if (!currentEnabled || currentSelectionRaw.isNullOrBlank()) return false
    if (currentSelectionRaw.length > 16_384) return false
    return runCatching {
        val json = JSONObject(currentSelectionRaw)
        json.optString("id") == activeId && json.optBoolean("keepRunningOnUpdate", false)
    }.getOrDefault(false)
}

internal fun systemTargetPriority(target: String): Int = when (target) {
    "system" -> 3
    "system_server" -> 2
    "android" -> 1
    else -> 0
}

/**
 * Deduplicates enabled system-framework slots by [PublishedHook.id] so migrating a Hook from legacy
 * `"android"` to canonical `"system"` never double-loads the same plugin ID inside `system_server`.
 */
internal fun selectSystemSlotsToLoad(
    enabledSlots: List<Pair<String, PublishedHook>>,
): List<Pair<String, PublishedHook>> {
    val bestById = linkedMapOf<String, Pair<String, PublishedHook>>()
    val comparator = compareBy<Pair<String, PublishedHook>>(
        { it.second.version },
        { it.second.publishedAtMillis },
        { systemTargetPriority(it.first) },
    )
    for (candidate in enabledSlots) {
        val current = bestById[candidate.second.id]
        if (current == null || comparator.compare(candidate, current) > 0) {
            bestById[candidate.second.id] = candidate
        }
    }
    return bestById.values.toList()
}

internal data class HookRuntimeReport(
    val id: String,
    val target: String,
    val loadedVersion: Long,
    val state: HookRuntimeState,
    val processName: String = "",
    val pid: Int = 0,
    val bootCount: Long = -1L,
    val updatedAtMillis: Long = 0L,
    val lastError: String? = null,
    val diagnosticLogs: List<String> = emptyList(),
) {
    fun toJson(): JSONObject {
        val logs = JSONArray()
        diagnosticLogs.takeLast(HOOK_RUNTIME_MAX_LOGS).forEach { logs.put(it.take(240)) }
        return JSONObject()
            .put("id", id)
            .put("target", target)
            .put("loadedVersion", loadedVersion)
            .put("state", state.name)
            .put("processName", processName.take(200))
            .put("pid", pid)
            .put("bootCount", bootCount)
            .put("updatedAtMillis", updatedAtMillis)
            .put("lastError", lastError?.take(HOOK_RUNTIME_MAX_ERROR_CHARS) ?: "")
            .put("logs", logs)
    }

    companion object {
        fun fromJson(raw: String): HookRuntimeReport? {
            if (raw.isBlank() || raw.length > HOOK_RUNTIME_MAX_JSON_BYTES) return null
            return runCatching {
                val json = JSONObject(raw)
                val id = json.getString("id")
                val target = json.getString("target")
                require(validHookId(id))
                HookTargetPolicy.checkTarget(target)
                val loadedVersion = json.optLong("loadedVersion", 0L).coerceAtLeast(0L)
                val stateName = json.optString("state", HookRuntimeState.UNKNOWN.name)
                val state = HookRuntimeState.entries.firstOrNull { it.name == stateName } ?: HookRuntimeState.UNKNOWN
                val processName = json.optString("processName", "").take(200)
                val pid = json.optInt("pid", 0)
                val bootCount = json.optLong("bootCount", -1L)
                val updatedAtMillis = json.optLong("updatedAtMillis", 0L)
                val errorText = json.optString("lastError", "").take(HOOK_RUNTIME_MAX_ERROR_CHARS).ifBlank { null }
                val logsArray = json.optJSONArray("logs")
                val logs = buildList {
                    if (logsArray != null) {
                        val start = (logsArray.length() - HOOK_RUNTIME_MAX_LOGS).coerceAtLeast(0)
                        for (i in start until logsArray.length()) {
                            val line = logsArray.optString(i, "").take(240)
                            if (line.isNotBlank()) add(line)
                        }
                    }
                }
                HookRuntimeReport(
                    id = id,
                    target = target,
                    loadedVersion = loadedVersion,
                    state = state,
                    processName = processName,
                    pid = pid,
                    bootCount = bootCount,
                    updatedAtMillis = updatedAtMillis,
                    lastError = errorText,
                    diagnosticLogs = logs,
                )
            }.getOrNull()
        }
    }
}

internal object HookRuntimeResolver {
    fun resolve(
        published: PublishedHook?,
        report: HookRuntimeReport?,
        grantedScopes: Set<String>?,
        currentBootCount: Long,
    ): HookSlotStatus {
        if (published == null) {
            return HookSlotStatus(
                id = report?.id.orEmpty(),
                target = report?.target.orEmpty(),
                enabled = false,
                publishedVersionCode = 0L,
                loadedVersionCode = report?.loadedVersion?.takeIf { it > 0L },
                state = HookRuntimeState.NOT_PUBLISHED,
                scopeGranted = null,
                requiresReboot = report?.target?.let { HookTargetPolicy.isSystemTarget(it) } ?: false,
                keepRunningOnUpdate = false,
                lastError = report?.lastError,
                diagnosticLogs = report?.diagnosticLogs.orEmpty(),
                updatedAtMillis = report?.updatedAtMillis ?: 0L,
                processName = report?.processName?.ifBlank { null },
                pid = report?.pid ?: 0,
                bootCount = report?.bootCount ?: -1L,
            )
        }
        val requiresReboot = HookTargetPolicy.isSystemTarget(published.target)
        val scopeGranted = grantedScopes?.let { HookTargetPolicy.isScopeGranted(published.target, it) }
        val sameIdReport = report?.takeIf { it.id == published.id }
        val sameBoot = sameIdReport != null && (
            sameIdReport.bootCount < 0L || currentBootCount < 0L || sameIdReport.bootCount == currentBootCount
        )
        val activeReport = sameIdReport?.takeIf { sameBoot }
        val state = when {
            !published.enabled -> HookRuntimeState.DISABLED
            scopeGranted == false -> HookRuntimeState.SCOPE_MISSING
            activeReport != null -> when {
                activeReport.loadedVersion == published.version && activeReport.state == HookRuntimeState.QUARANTINED ->
                    HookRuntimeState.QUARANTINED
                activeReport.loadedVersion == published.version && activeReport.state == HookRuntimeState.CIRCUIT_OPEN ->
                    HookRuntimeState.CIRCUIT_OPEN
                activeReport.loadedVersion == published.version && activeReport.state == HookRuntimeState.ERROR ->
                    HookRuntimeState.ERROR
                activeReport.loadedVersion == published.version && activeReport.state == HookRuntimeState.ACTIVE ->
                    HookRuntimeState.ACTIVE
                activeReport.loadedVersion > 0L && activeReport.loadedVersion != published.version ->
                    HookRuntimeState.PENDING_RESTART
                else -> activeReport.state
            }
            requiresReboot && published.publishedBootCount >= 0L && currentBootCount >= 0L &&
                published.publishedBootCount == currentBootCount -> HookRuntimeState.PENDING_RESTART
            else -> HookRuntimeState.UNKNOWN
        }
        return HookSlotStatus(
            id = published.id,
            target = published.target,
            enabled = published.enabled,
            publishedVersionCode = published.version,
            loadedVersionCode = activeReport?.loadedVersion?.takeIf { it > 0L },
            state = state,
            scopeGranted = scopeGranted,
            requiresReboot = requiresReboot,
            keepRunningOnUpdate = published.keepRunningOnUpdate,
            lastError = activeReport?.lastError ?: sameIdReport?.lastError,
            diagnosticLogs = activeReport?.diagnosticLogs ?: sameIdReport?.diagnosticLogs.orEmpty(),
            updatedAtMillis = activeReport?.updatedAtMillis ?: sameIdReport?.updatedAtMillis ?: 0L,
            processName = (activeReport ?: sameIdReport)?.processName?.ifBlank { null },
            pid = (activeReport ?: sameIdReport)?.pid ?: 0,
            bootCount = (activeReport ?: sameIdReport)?.bootCount ?: -1L,
        )
    }
}

internal class HookRuntimeStore {
    private val reports = ConcurrentHashMap<String, HookRuntimeReport>()

    fun record(report: HookRuntimeReport) {
        reports.compute(report.target) { _, existing ->
            if (existing == null) {
                report
            } else if (existing.bootCount > report.bootCount && report.bootCount >= 0L) {
                existing
            } else if (existing.bootCount == report.bootCount && report.updatedAtMillis < existing.updatedAtMillis) {
                existing
            } else {
                report
            }
        }
    }

    fun get(target: String): HookRuntimeReport? = reports[target]

    fun all(): Map<String, HookRuntimeReport> = reports.toMap()

    fun clearTarget(target: String) {
        reports.remove(target)
    }

    fun clearAll() {
        reports.clear()
    }
}

package io.github.bytejuno.thetacore.hook

import android.content.SharedPreferences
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
internal const val HOOK_RUNTIME_CACHE_PREFS = "theta-hook-runtime-reports"
internal const val HOOK_RUNTIME_REPORT_KEY_PREFIX = "report."
internal const val HOOK_RUNTIME_DIR_SYSTEM = "/data/system/theta-hook-s1"
internal const val HOOK_RUNTIME_DIR_APP_USER_DE_PREFIX = "/data/user_de"
internal const val HOOK_RUNTIME_MAX_LOGS = 24
internal const val HOOK_RUNTIME_MAX_ERROR_CHARS = 512
internal const val HOOK_RUNTIME_MAX_JSON_BYTES = 16 * 1024
internal const val HOOK_RUNTIME_BATCH_BEGIN_PREFIX = "<<<THETA_HOOK_REPORT:"
internal const val HOOK_RUNTIME_BATCH_END_PREFIX = "<<<END_THETA_HOOK_REPORT:"
internal const val HOOK_RUNTIME_BATCH_MARKER_SUFFIX = ">>>"

internal fun hookRuntimeReportPrefKey(target: String): String = "$HOOK_RUNTIME_REPORT_KEY_PREFIX$target"

/**
 * Resolves the on-disk runtime status JSON file path written by [ThetaHookModule] for [target].
 * System framework targets write under `/data/system/theta-hook-s1`; app/SystemUI targets write
 * under their device-protected storage `/data/user_de/<userId>/<package>/files/theta-hook-s1`.
 */
internal fun hookRuntimeFilePath(target: String, userId: Int = 0): String? {
    if (userId < 0) return null
    if (runCatching { HookTargetPolicy.checkTarget(target) }.isFailure) return null
    val fileName = safeHookRuntimeFileName(target)
    if (HookTargetPolicy.isSystemTarget(target)) {
        return "$HOOK_RUNTIME_DIR_SYSTEM/$fileName"
    }
    val packageName = target.substringBefore(':')
    if (packageName.isBlank() || ':' in packageName) return null
    if (runCatching { HookTargetPolicy.checkTarget(packageName) }.isFailure) return null
    return "$HOOK_RUNTIME_DIR_APP_USER_DE_PREFIX/$userId/$packageName/files/$HOOK_GROUP/$fileName"
}

/** Builds a POSIX/mksh-safe stdin script that reads all candidate runtime report files in one shot. */
internal fun buildRootRuntimeReportBatchScript(indexedPaths: List<Pair<Int, String>>): String {
    val sb = StringBuilder()
    sb.append(
        """
        read_one() {
          if [ -f "${'$'}2" ]; then
            printf '${HOOK_RUNTIME_BATCH_BEGIN_PREFIX}%s${HOOK_RUNTIME_BATCH_MARKER_SUFFIX}\n' "${'$'}1"
            cat "${'$'}2" 2>/dev/null
            printf '\n${HOOK_RUNTIME_BATCH_END_PREFIX}%s${HOOK_RUNTIME_BATCH_MARKER_SUFFIX}\n' "${'$'}1"
          fi
        }
        """.trimIndent(),
    )
    sb.append('\n')
    for ((index, path) in indexedPaths) {
        require(index >= 0) { "Negative batch index" }
        require('\'' !in path && '\n' !in path && '\r' !in path && '\u0000' !in path) {
            "Unsafe runtime report path"
        }
        sb.append("read_one ").append(index).append(" '").append(path).append("'\n")
    }
    return sb.toString()
}

internal fun parseRootRuntimeReportBatch(
    output: String,
    indexToTarget: Map<Int, String>,
): Map<String, String> {
    if (output.isBlank() || indexToTarget.isEmpty()) return emptyMap()
    val result = linkedMapOf<String, String>()
    var cursor = 0
    while (cursor < output.length) {
        val beginIdx = output.indexOf(HOOK_RUNTIME_BATCH_BEGIN_PREFIX, cursor)
        if (beginIdx < 0) break
        val beginEnd = output.indexOf(HOOK_RUNTIME_BATCH_MARKER_SUFFIX, beginIdx + HOOK_RUNTIME_BATCH_BEGIN_PREFIX.length)
        if (beginEnd < 0) break
        val indexText = output.substring(beginIdx + HOOK_RUNTIME_BATCH_BEGIN_PREFIX.length, beginEnd).trim()
        val index = indexText.toIntOrNull()
        val bodyStart = beginEnd + HOOK_RUNTIME_BATCH_MARKER_SUFFIX.length
        if (index == null) {
            cursor = bodyStart
            continue
        }
        val endMarker = "$HOOK_RUNTIME_BATCH_END_PREFIX$index$HOOK_RUNTIME_BATCH_MARKER_SUFFIX"
        val endIdx = output.indexOf(endMarker, bodyStart)
        if (endIdx < 0) break
        val target = indexToTarget[index]
        if (target != null) {
            val payload = output.substring(bodyStart, endIdx).trim()
            if (payload.isNotEmpty() && payload.length <= HOOK_RUNTIME_MAX_JSON_BYTES) {
                result[target] = payload
            }
        }
        cursor = endIdx + endMarker.length
    }
    return result
}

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

    fun record(report: HookRuntimeReport, prefs: SharedPreferences? = null) {
        val stored = reports.compute(report.target) { _, existing ->
            when {
                existing == null -> report
                existing.bootCount > report.bootCount && report.bootCount >= 0L -> existing
                existing.bootCount == report.bootCount && report.updatedAtMillis < existing.updatedAtMillis -> existing
                else -> report
            }
        }
        if (prefs != null && stored != null) {
            runCatching {
                prefs.edit()
                    .putString(hookRuntimeReportPrefKey(stored.target), stored.toJson().toString())
                    .apply()
            }
        }
    }

    fun hydrateFrom(prefs: SharedPreferences) {
        runCatching {
            val all = prefs.all
            for ((key, value) in all) {
                if (!key.startsWith(HOOK_RUNTIME_REPORT_KEY_PREFIX)) continue
                val raw = value as? String ?: continue
                val report = HookRuntimeReport.fromJson(raw) ?: continue
                val expectedTarget = key.removePrefix(HOOK_RUNTIME_REPORT_KEY_PREFIX)
                if (report.target != expectedTarget) continue
                record(report)
            }
        }
    }

    fun get(target: String): HookRuntimeReport? = reports[target]

    fun all(): Map<String, HookRuntimeReport> = reports.toMap()

    fun clearTarget(target: String, prefs: SharedPreferences? = null) {
        reports.remove(target)
        if (prefs != null) {
            runCatching {
                prefs.edit().remove(hookRuntimeReportPrefKey(target)).apply()
            }
        }
    }

    fun clearAll(prefs: SharedPreferences? = null) {
        reports.clear()
        if (prefs != null) {
            runCatching {
                prefs.edit().clear().apply()
            }
        }
    }
}

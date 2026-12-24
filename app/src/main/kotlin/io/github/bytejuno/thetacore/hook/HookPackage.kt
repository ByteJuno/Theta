package io.github.bytejuno.thetacore.hook

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal const val HOOK_TARGET = "io.github.bytejuno.thetacore.sample.hooktarget"
internal const val HOOK_GROUP = "theta-hook-s1"
internal const val HOOK_LIMIT = 8 * 1024 * 1024
internal const val HOOK_TARGET_MAX_LENGTH = 200
internal const val HOOK_SLOTS_KEY = "slot.targets"

internal fun hookSlotSelectionKey(target: String): String = "slot.selection.$target"
internal fun hookSlotEnabledKey(target: String): String = "slot.enabled.$target"
internal fun hookSlotResetKey(target: String): String = "slot.reset.$target"

/**
 * Open Hook target policy (docs/DESIGN.md §9): no hardcoded package blacklists and no FLAG_SYSTEM
 * rejection. Scope control belongs strictly to the user in LSPosed Manager. Only basic syntactic
 * and bounds validation is applied to prevent malformed keys or path traversal.
 */
internal object HookTargetPolicy {
    const val CANONICAL_SYSTEM_SCOPE = "system"
    val SYSTEM_FRAMEWORK_TARGETS: Set<String> = setOf("system", "system_server", "android")
    val LEGACY_SYSTEM_SCOPES: Set<String> = setOf("android", "system_server")
    private val SAFE_TARGET_PATTERN = Regex("[A-Za-z][A-Za-z0-9_.:-]{0,199}")

    fun isSystemTarget(target: String): Boolean = target in SYSTEM_FRAMEWORK_TARGETS

    fun canonicalScopeFor(target: String): String =
        if (isSystemTarget(target)) CANONICAL_SYSTEM_SCOPE else target

    fun matchingScopesFor(target: String): Set<String> =
        if (isSystemTarget(target)) SYSTEM_FRAMEWORK_TARGETS else setOf(target)

    fun isScopeGranted(target: String, grantedScopes: Collection<String>): Boolean {
        val candidates = matchingScopesFor(target)
        return grantedScopes.any { it in candidates }
    }

    fun check(context: Context, target: String) {
        // Context retained for call-site compatibility; no PackageManager or FLAG_SYSTEM filtering.
        checkTarget(target)
    }

    fun checkTarget(target: String) {
        require(target.isNotEmpty() && target.isNotBlank()) { "Hook target must not be blank" }
        require(target.length <= HOOK_TARGET_MAX_LENGTH) { "Hook target exceeds maximum length" }
        require(target.none { it.code < 0x20 || it.code == 0x7F }) { "Hook target contains control characters" }
        require('/' !in target && '\\' !in target && !target.contains("..")) {
            "Hook target contains path separators or traversal"
        }
        require(!target.endsWith('.') && !target.endsWith(':') && !target.contains("::")) {
            "Hook target has invalid punctuation"
        }
        require(SAFE_TARGET_PATTERN.matches(target)) { "Hook target syntax is invalid" }
    }
}

internal fun readCurrentBootCount(context: Context?): Long {
    if (context == null) return -1L
    return runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1).toLong()
    }.getOrDefault(-1L)
}

internal fun safeHookRuntimeFileName(target: String): String =
    "runtime-${digest(target.toByteArray())}.json"

internal data class PublishedHook(
    val id: String,
    val version: Long,
    val target: String,
    val file: String,
    val sha256: String,
    val signers: String,
    val enabled: Boolean,
    val publishedBootCount: Long = -1L,
    val publishedAtMillis: Long = 0L,
    val keepRunningOnUpdate: Boolean = false,
)

internal fun readHookTargets(prefs: SharedPreferences): Set<String> {
    val result = linkedSetOf<String>()
    val rawList = prefs.getString(HOOK_SLOTS_KEY, null)
    if (!rawList.isNullOrBlank() && rawList.length <= 65_536) {
        runCatching {
            val array = JSONArray(rawList)
            for (i in 0 until array.length()) {
                val item = array.optString(i, "")
                if (runCatching { HookTargetPolicy.checkTarget(item) }.isSuccess) result += item
            }
        }
    }
    val legacy = prefs.getString("selection", null)
    if (!legacy.isNullOrBlank() && legacy.length <= 16_384) {
        runCatching {
            val target = JSONObject(legacy).optString("target", "")
            if (runCatching { HookTargetPolicy.checkTarget(target) }.isSuccess) result += target
        }
    }
    return result
}

internal fun encodeHookTargets(targets: Collection<String>): String {
    val array = JSONArray()
    targets.distinct().sorted().forEach { array.put(it) }
    return array.toString()
}

internal fun parsePublishedHook(raw: String, enabled: Boolean): PublishedHook? = runCatching {
    require(raw.length <= 16_384)
    val json = JSONObject(raw)
    val id = json.getString("id")
    val version = json.getLong("version")
    val target = json.getString("target")
    val file = json.getString("file")
    val sha256 = json.getString("sha256")
    val signers = json.optString("signers", "")
    val publishedBootCount = json.optLong("publishedBootCount", -1L)
    val publishedAtMillis = json.optLong("publishedAtMillis", 0L)
    val keepRunningOnUpdate = json.optBoolean("keepRunningOnUpdate", false)
    require(validHookId(id) && version > 0 && validHookRemoteName(file))
    HookTargetPolicy.checkTarget(target)
    PublishedHook(
        id = id,
        version = version,
        target = target,
        file = file,
        sha256 = sha256,
        signers = signers,
        enabled = enabled,
        publishedBootCount = publishedBootCount,
        publishedAtMillis = publishedAtMillis,
        keepRunningOnUpdate = keepRunningOnUpdate,
    )
}.getOrNull()

internal fun readHookSlotRaw(prefs: SharedPreferences, target: String): Pair<String, Boolean>? {
    val slotRaw = prefs.getString(hookSlotSelectionKey(target), null)
    if (slotRaw != null) {
        return slotRaw to prefs.getBoolean(hookSlotEnabledKey(target), false)
    }
    if (target == HOOK_TARGET) {
        val legacyRaw = prefs.getString("selection", null) ?: return null
        return legacyRaw to prefs.getBoolean("enabled", false)
    }
    return null
}

internal fun readPublishedHooksFromPrefs(prefs: SharedPreferences): List<PublishedHook> {
    return readHookTargets(prefs).sorted().mapNotNull { target ->
        val (raw, enabled) = readHookSlotRaw(prefs, target) ?: return@mapNotNull null
        parsePublishedHook(raw, enabled)
    }
}

internal fun readSelectedRemoteFiles(prefs: SharedPreferences): Set<String> {
    val files = linkedSetOf<String>()
    val legacy = prefs.getString("selection", null)
    if (legacy != null) {
        require(legacy.length <= 16_384) { "Existing selection too large" }
        files += JSONObject(legacy).getString("file")
    }
    val rawList = prefs.getString(HOOK_SLOTS_KEY, null)
    if (rawList != null) {
        require(rawList.length <= 65_536) { "Existing slot targets too large" }
        val array = JSONArray(rawList)
        for (i in 0 until array.length()) {
            val target = array.getString(i)
            HookTargetPolicy.checkTarget(target)
            val slot = prefs.getString(hookSlotSelectionKey(target), null) ?: continue
            require(slot.length <= 16_384) { "Existing slot selection too large" }
            files += JSONObject(slot).getString("file")
        }
    }
    return files
}

internal fun openTargetAppSettings(context: Context, target: String): Boolean {
    return runCatching {
        context.packageManager.getApplicationInfo(target, 0)
        val uri = Uri.fromParts("package", target, null)
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}

internal fun InputStream.bounded(limit: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        require(out.size() + count <= limit) { "Hook payload exceeds limit" }
        out.write(buffer, 0, count)
    }
    return out.toByteArray()
}
internal fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(bytes).joinToString("") { "%02x".format(it) }

internal data class HookDescriptor(
    val id: String,
    val version: Long,
    val target: String,
    val entry: String,
    val targets: List<String> = listOf(target),
) {
    val displayTargets: String get() = targets.joinToString(", ")
    val canonicalScopes: List<String>
        get() = targets.map { HookTargetPolicy.canonicalScopeFor(it) }.distinct()
    val displayScopes: String get() = canonicalScopes.joinToString(", ")

    companion object {
        fun read(bytes: ByteArray): HookDescriptor {
            var manifest: ByteArray? = null
            ZipInputStream(bytes.inputStream()).use { zip ->
                var entries = 0
                var expanded = 0
                while (true) {
                    val item = zip.nextEntry ?: break
                    require(++entries <= 4096)
                    val part = zip.bounded(2 * HOOK_LIMIT - expanded)
                    expanded += part.size
                    if (item.name == "assets/theta-hook.json") {
                        require(manifest == null && part.size <= 16384)
                        manifest = part
                    }
                }
            }
            val json = JSONObject(checkNotNull(manifest) { "Missing assets/theta-hook.json" }.decodeToString())
            require(json.getInt("schema") == 1)
            val id = json.getString("id")
            val version = json.getLong("version")
            val primaryTarget = json.getString("target")
            val entry = json.getString("entry")
            require(validHookId(id))
            require(entry.matches(Regex("[A-Za-z][A-Za-z0-9_.$]{0,199}")))
            require(version > 0)
            HookTargetPolicy.checkTarget(primaryTarget)
            val targets = if (json.has("targets")) {
                val arr = json.getJSONArray("targets")
                require(arr.length() in 1..8) { "Hook targets array must have 1..8 entries" }
                val parsed = mutableListOf<String>()
                val seen = mutableSetOf<String>()
                for (i in 0 until arr.length()) {
                    val raw = arr.get(i)
                    require(raw is String) { "Hook targets entry must be a string" }
                    HookTargetPolicy.checkTarget(raw)
                    require(seen.add(raw)) { "Duplicate hook target: $raw" }
                    parsed += raw
                }
                require(primaryTarget in parsed) { "Hook targets must include primary target" }
                parsed
            } else {
                listOf(primaryTarget)
            }
            return HookDescriptor(id, version, primaryTarget, entry, targets)
        }
    }
}

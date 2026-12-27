package io.github.bytejuno.thetacore.hook

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.ParcelFileDescriptor
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.PlatformPluginSignatureVerifier
import io.github.bytejuno.thetacore.sdk.HookSlotStatus
import io.github.bytejuno.thetacore.sdk.HookStatusBridge
import io.github.bytejuno.thetacore.uiText
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal data class HookImport(val bytes: ByteArray, val descriptor: HookDescriptor, val signers: String)
internal data class HookPublishGrant(
    val service: XposedService,
    val action: Long,
    val target: String,
    val targets: List<String> = listOf(target),
)

private const val LOCAL_HOOK_REGISTRY_PREFS = "theta-hook-registry"

/** Pure slot-mutation helpers shared by [HookHost] and JVM unit tests. */
internal object HookSlotPreferences {
    fun writePublication(
        preferences: SharedPreferences,
        descriptor: HookDescriptor,
        fileName: String,
        sha256: String,
        size: Int,
        signers: String,
        publishedBootCount: Long = -1L,
        publishedAtMillis: Long = 0L,
        keepRunningOnUpdate: Boolean = false,
        slotTarget: String = descriptor.target,
    ): Boolean {
        require(slotTarget in descriptor.targets) { "Hook slot target not declared in descriptor" }
        HookTargetPolicy.checkTarget(slotTarget)
        val selection = JSONObject()
            .put("file", fileName)
            .put("sha256", sha256)
            .put("size", size)
            .put("id", descriptor.id)
            .put("version", descriptor.version)
            .put("target", slotTarget)
            .put("signers", signers)
            .put("publishedBootCount", publishedBootCount)
            .put("publishedAtMillis", publishedAtMillis)
            .put("keepRunningOnUpdate", keepRunningOnUpdate)
            .toString()
        val targets = readHookTargets(preferences) + slotTarget
        val editor = preferences.edit()
            .putString(HOOK_SLOTS_KEY, encodeHookTargets(targets))
            .putString(hookSlotSelectionKey(slotTarget), selection)
            .putBoolean(hookSlotEnabledKey(slotTarget), true)
        if (slotTarget == HOOK_TARGET) {
            editor.putString("selection", selection).putBoolean("enabled", true)
        }
        return editor.commit()
    }

    fun writeTargetEnabled(preferences: SharedPreferences, target: String, enabled: Boolean): Boolean {
        HookTargetPolicy.checkTarget(target)
        val editor = preferences.edit().putBoolean(hookSlotEnabledKey(target), enabled)
        if (target == HOOK_TARGET) {
            editor.putBoolean("enabled", enabled)
        }
        return editor.commit()
    }

    fun writeGlobalDisable(preferences: SharedPreferences): Boolean {
        val editor = preferences.edit().putBoolean("enabled", false)
        for (target in readHookTargets(preferences)) {
            editor.putBoolean(hookSlotEnabledKey(target), false)
        }
        return editor.commit()
    }

    fun removeTargets(preferences: SharedPreferences, targetsToRemove: Set<String>): Boolean {
        if (targetsToRemove.isEmpty()) return true
        val remaining = readHookTargets(preferences) - targetsToRemove
        val editor = preferences.edit()
        if (remaining.isEmpty()) {
            editor.remove(HOOK_SLOTS_KEY)
        } else {
            editor.putString(HOOK_SLOTS_KEY, encodeHookTargets(remaining))
        }
        for (target in targetsToRemove) {
            editor.remove(hookSlotSelectionKey(target))
                .remove(hookSlotEnabledKey(target))
                .remove(hookSlotResetKey(target))
            if (target == HOOK_TARGET) {
                editor.remove("selection").remove("enabled")
            }
        }
        return editor.commit()
    }
}

/** The official bootstrap delegate is reached through the platform-UID-gated provider. */
internal object HookHost {
    private val actions = HookActionStatus()
    val status = actions.status
    private val mutablePublishedHooks = MutableStateFlow<List<PublishedHook>>(emptyList())
    val publishedHooks = mutablePublishedHooks.asStateFlow()
    private val mutableGrantedScopes = MutableStateFlow<Set<String>?>(null)
    val grantedScopes = mutableGrantedScopes.asStateFlow()
    private val mutableHookStatuses = MutableStateFlow<List<HookSlotStatus>>(emptyList())
    val hookStatuses = mutableHookStatuses.asStateFlow()
    private val runtimeStore = HookRuntimeStore()
    @Volatile private var service: XposedService? = null
    @Volatile private var appContext: Context? = null
    private val registered = AtomicBoolean()
    private val connectionLock = Any()
    private var ambiguous = false
    val isConnected: Boolean
        get() = synchronized(connectionLock) { service != null && !ambiguous }
    private val order = HookHostOrder()
    private val scopeBudget = HookScopeBudget()
    // Official RemotePreferences updates its local map BEFORE IPC, even when commit fails.
    // Never use that cache to choose a file to delete after an ambiguous selection commit.
    private val selectionFence = HookSelectionFence()

    private fun localRegistryPrefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(LOCAL_HOOK_REGISTRY_PREFS, Context.MODE_PRIVATE)

    private fun runtimeCachePrefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(HOOK_RUNTIME_CACHE_PREFS, Context.MODE_PRIVATE)

    private fun runtimeToken(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(HOOK_RUNTIME_TOKEN_PREF, Context.MODE_PRIVATE)
        val existing = prefs.getString(HOOK_RUNTIME_TOKEN_VALUE_KEY, null)
        if (!existing.isNullOrBlank()) return existing
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val generated = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(HOOK_RUNTIME_TOKEN_VALUE_KEY, generated).commit()
        return generated
    }

    private fun syncRuntimeToken(context: Context, remote: SharedPreferences) {
        val token = runtimeToken(context)
        if (remote.getString(HOOK_RUNTIME_TOKEN_KEY, null) != token) {
            runCatching { remote.edit().putString(HOOK_RUNTIME_TOKEN_KEY, token).commit() }
        }
    }

    private fun rebuildStatuses() {
        val hooks = mutablePublishedHooks.value
        val scopes = mutableGrantedScopes.value
        val boot = readCurrentBootCount(appContext)
        mutableHookStatuses.value = hooks.map { published ->
            HookRuntimeResolver.resolve(
                published = published,
                report = runtimeStore.get(published.target),
                grantedScopes = scopes,
                currentBootCount = boot,
            )
        }
    }

    fun onRuntimeReportReceived(report: HookRuntimeReport, context: Context? = appContext) {
        if (context != null && appContext == null) {
            appContext = context.applicationContext
        }
        val prefs = context?.let(::runtimeCachePrefs)
        runtimeStore.record(report, prefs)
        rebuildStatuses()
    }

    fun statusForId(hookId: String): HookSlotStatus? {
        val list = mutableHookStatuses.value
        return list.firstOrNull { it.id == hookId }
    }

    fun statusForTarget(target: String): HookSlotStatus? {
        val list = mutableHookStatuses.value
        return list.firstOrNull { it.target == target }
    }

    fun hookStatusBridge(context: Context): HookStatusBridge = object : HookStatusBridge {
        override fun statusForPlugin(hookId: String): HookSlotStatus? {
            if (mutableHookStatuses.value.isEmpty()) {
                runCatching { loadRegistry(context) }
            }
            return statusForId(hookId)
        }

        override fun statusForTarget(target: String): HookSlotStatus? {
            if (mutableHookStatuses.value.isEmpty()) {
                runCatching { loadRegistry(context) }
            }
            return this@HookHost.statusForTarget(target)
        }

        override fun listStatuses(): List<HookSlotStatus> {
            if (mutableHookStatuses.value.isEmpty()) {
                runCatching { loadRegistry(context) }
            }
            return mutableHookStatuses.value
        }

        override fun refresh(): List<HookSlotStatus> {
            runCatching { refreshRuntimeStatusBlocking(context) }
            return mutableHookStatuses.value
        }
    }

    fun loadRegistry(context: Context) {
        val app = context.applicationContext
        appContext = app
        runtimeStore.hydrateFrom(runtimeCachePrefs(app))
        val current = service
        val hooks = if (current != null) {
            runCatching {
                mutableGrantedScopes.value = runCatching { current.scope.toSet() }.getOrNull()
                val remote = current.getRemotePreferences(HOOK_GROUP)
                syncRuntimeToken(app, remote)
                syncRemoteWithLocal(app, remote)
            }.getOrElse { readPublishedHooksFromPrefs(localRegistryPrefs(app)) }
        } else {
            readPublishedHooksFromPrefs(localRegistryPrefs(app))
        }
        mutablePublishedHooks.value = hooks
        rebuildStatuses()
    }

    private fun readRuntimeFilesViaRoot(targets: List<String>): Map<String, String> {
        val userId = (android.os.Process.myUid() / 100_000).coerceAtLeast(0)
        val indexedTargets = mutableListOf<Pair<Int, String>>()
        val indexedPaths = mutableListOf<Pair<Int, String>>()
        for (target in targets.distinct()) {
            val path = hookRuntimeFilePath(target, userId) ?: continue
            val index = indexedTargets.size
            indexedTargets += index to target
            indexedPaths += index to path
        }
        if (indexedPaths.isEmpty()) return emptyMap()
        val script = buildRootRuntimeReportBatchScript(indexedPaths)
        val maxOutputBytes = (indexedPaths.size * (HOOK_RUNTIME_MAX_JSON_BYTES + 256))
            .coerceIn(HOOK_RUNTIME_MAX_JSON_BYTES, 512 * 1024)
        return runCatching {
            val shell = "if command -v nsenter >/dev/null 2>&1 && nsenter -t 1 -m -- true 2>/dev/null; then " +
                "exec nsenter -t 1 -m -- sh -s; else exec sh -s; fi"
            val proc = ProcessBuilder("su", "-c", shell)
                .redirectErrorStream(false)
                .start()
            proc.outputStream.use { out ->
                out.write(script.toByteArray(Charsets.UTF_8))
                out.flush()
            }
            val captured = java.util.concurrent.atomic.AtomicReference("")
            val readerThread = Thread {
                runCatching {
                    proc.inputStream.use { input ->
                        captured.set(input.bounded(maxOutputBytes).decodeToString())
                    }
                }
            }.apply {
                isDaemon = true
                name = "theta-hook-root-read"
                start()
            }
            val finished = proc.waitFor(5, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                readerThread.join(500)
                return emptyMap()
            }
            readerThread.join(1_000)
            val output = captured.get()
            if (proc.exitValue() != 0 || output.isBlank()) return emptyMap()
            parseRootRuntimeReportBatch(output, indexedTargets.toMap())
        }.getOrDefault(emptyMap())
    }

    fun refreshRuntimeStatusBlocking(
        context: Context,
        rootFileReader: ((String) -> String?)? = null,
    ): List<HookSlotStatus> {
        loadRegistry(context)
        val app = context.applicationContext
        val cachePrefs = runtimeCachePrefs(app)
        val hooks = mutablePublishedHooks.value
        val rawByTarget = if (rootFileReader != null) {
            buildMap {
                for (hook in hooks) {
                    val raw = runCatching { rootFileReader(hook.target) }.getOrNull()
                    if (!raw.isNullOrBlank()) put(hook.target, raw)
                }
            }
        } else {
            readRuntimeFilesViaRoot(hooks.map { it.target })
        }
        for (hook in hooks) {
            val raw = rawByTarget[hook.target] ?: continue
            val report = HookRuntimeReport.fromJson(raw) ?: continue
            if (report.target != hook.target) continue
            runtimeStore.record(report, cachePrefs)
        }
        rebuildStatuses()
        return mutableHookStatuses.value
    }

    suspend fun refreshRuntimeStatus(
        context: Context,
        rootFileReader: ((String) -> String?)? = null,
    ): List<HookSlotStatus> = withContext(Dispatchers.IO) {
        refreshRuntimeStatusBlocking(context, rootFileReader)
    }

    fun installedHooks(context: Context): List<PublishedHook> {
        loadRegistry(context)
        return mutablePublishedHooks.value
    }

    private fun syncRemoteWithLocal(context: Context, remote: SharedPreferences): List<PublishedHook> {
        val local = localRegistryPrefs(context)
        val localHooks = readPublishedHooksFromPrefs(local).associateBy { it.target }
        val remoteHooks = readPublishedHooksFromPrefs(remote)
        // Reconcile any revocation/disable recorded locally while framework was disconnected.
        for (hook in remoteHooks) {
            val localMatch = localHooks[hook.target]
            if (localMatch != null && localMatch.id == hook.id && localMatch.version == hook.version &&
                !localMatch.enabled && hook.enabled
            ) {
                runCatching { HookSlotPreferences.writeTargetEnabled(remote, hook.target, false) }
            }
        }
        val effective = readPublishedHooksFromPrefs(remote)
        mirrorToLocal(local, effective)
        return effective
    }

    private fun mirrorToLocal(local: SharedPreferences, hooks: List<PublishedHook>) {
        val editor = local.edit().clear()
        if (hooks.isNotEmpty()) {
            editor.putString(HOOK_SLOTS_KEY, encodeHookTargets(hooks.map { it.target }))
            for (hook in hooks) {
                val json = JSONObject()
                    .put("file", hook.file)
                    .put("sha256", hook.sha256)
                    .put("size", 1)
                    .put("id", hook.id)
                    .put("version", hook.version)
                    .put("target", hook.target)
                    .put("signers", hook.signers)
                    .put("publishedBootCount", hook.publishedBootCount)
                    .put("publishedAtMillis", hook.publishedAtMillis)
                    .put("keepRunningOnUpdate", hook.keepRunningOnUpdate)
                    .toString()
                editor.putString(hookSlotSelectionKey(hook.target), json)
                editor.putBoolean(hookSlotEnabledKey(hook.target), hook.enabled)
            }
        }
        editor.commit()
    }

    // Neither Main nor the connection-state lock waits for publication/remote storage IO.
    suspend fun connect() = withContext(Dispatchers.IO) {
        if (!registered.compareAndSet(false, true)) return@withContext
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(value: XposedService) {
                try {
                    require(value.apiVersion >= 102) { "Framework API 102 required" }
                    require(value.frameworkProperties and XposedService.PROP_CAP_REMOTE != 0L) { "Remote storage unavailable" }
                    synchronized(connectionLock) {
                        if (ambiguous || (service != null && service !== value)) {
                            ambiguous = true
                            service = null
                            actions.connection(order.next(), uiText(R.string.status_framework_multiple))
                        } else if (service !== value) {
                            service = value
                            actions.connection(order.next(), uiText(R.string.status_framework_connected))
                        }
                    }
                    mutableGrantedScopes.value = runCatching { value.scope.toSet() }.getOrNull()
                    appContext?.let { ctx ->
                        runCatching {
                            val remote = value.getRemotePreferences(HOOK_GROUP)
                            syncRuntimeToken(ctx, remote)
                            mutablePublishedHooks.value = syncRemoteWithLocal(ctx, remote)
                        }
                    }
                    rebuildStatuses()
                } catch (error: Throwable) { fail(error) }
            }
            override fun onServiceDied(value: XposedService) {
                synchronized(connectionLock) {
                    if (service === value) {
                        service = null
                        mutableGrantedScopes.value = null
                        actions.connection(order.next(), uiText(R.string.status_framework_disconnected))
                    }
                }
                rebuildStatuses()
            }
        })
    }

    fun inspect(context: Context, uri: Uri): HookImport {
        val bytes = readHookSource { context.contentResolver.openInputStream(uri) }
        return inspectBytes(context, bytes)
    }

    fun inspectBytes(context: Context, bytes: ByteArray): HookImport {
        val file = File.createTempFile("hook-review-", ".apk", context.cacheDir)
        try {
            file.writeBytes(bytes)
            val signers = runCatching {
                PlatformPluginSignatureVerifier(context.packageManager).verify(file).sha256.joinToString(",")
            }.getOrDefault("")
            val descriptor = HookDescriptor.read(bytes)
            descriptor.targets.forEach { HookTargetPolicy.check(context, it) }
            return HookImport(bytes, descriptor, signers)
        } finally { file.delete() }
    }

    /** Record the explicit user's intent before dispatching work, not when IO happens to run. */
    fun beginAction(): Long = order.next().also(actions::begin)

    suspend fun runAction(action: Long, operation: suspend () -> Unit) =
        actions.run(action, Dispatchers.IO, { logFailure(it) }, operation)

    /** Callback receives only a detachable, bounded ticket; never the reviewed APK bytes. */
    private class ScopeListener(private val ticket: HookScopeTicket) : XposedService.OnScopeEventListener {
        override fun onScopeRequestApproved(approved: List<String>) {
            ticket.finish(HookTargetPolicy.isScopeGranted(ticket.target, approved))
        }
        override fun onScopeRequestFailed(message: String) { ticket.finish(false) }
    }

    private class MultiScopeListener(
        private val ticket: HookScopeTicket,
        private val requestedScopes: List<String>,
    ) : XposedService.OnScopeEventListener {
        override fun onScopeRequestApproved(approved: List<String>) {
            ticket.finish(requestedScopes.any { HookTargetPolicy.isScopeGranted(it, approved) })
        }
        override fun onScopeRequestFailed(message: String) { ticket.finish(false) }
    }

    suspend fun requestScopes(targets: List<String>, action: Long): HookPublishGrant {
        order.checkCurrent(action)
        val distinctTargets = targets.distinct()
        require(distinctTargets.isNotEmpty()) { "Hook targets must not be empty" }
        distinctTargets.forEach { HookTargetPolicy.checkTarget(it) }
        val current = service ?: error("Framework unavailable")
        val canonicalScopes = distinctTargets.map { HookTargetPolicy.canonicalScopeFor(it) }.distinct()
        val initialRaw = current.scope
        mutableGrantedScopes.value = initialRaw.toSet()
        val missingScopes = canonicalScopes.filterNot { HookTargetPolicy.isScopeGranted(it, initialRaw) }
        if (missingScopes.isNotEmpty()) {
            check(service === current) { "Framework connection changed" }
            order.checkCurrent(action)
            val ticket = scopeBudget.reserve(missingScopes.joinToString(","))
            val outcome = ticket.outcome()
            actions.waiting(action)
            try {
                current.requestScope(missingScopes, MultiScopeListener(ticket, missingScopes))
                val approved = withTimeout(60_000) { outcome.await() }
                if (!approved && missingScopes.any { HookTargetPolicy.isSystemTarget(it) }) {
                    android.util.Log.w(
                        "ThetaHook",
                        "Scope request for '$missingScopes' was not approved; check LSPosed Manager system scope",
                    )
                }
            } finally { ticket.detach() }
        }
        val rawScope = current.scope
        mutableGrantedScopes.value = rawScope.toSet()
        check(service === current) { "Framework connection changed" }
        order.checkCurrent(action)
        val grantedTargets = distinctTargets.filter { HookTargetPolicy.isScopeGranted(it, rawScope) }
        check(grantedTargets.isNotEmpty()) { "Target scope not approved" }
        rebuildStatuses()
        return HookPublishGrant(current, action, grantedTargets.first(), grantedTargets)
    }

    suspend fun requestScope(target: String, action: Long): HookPublishGrant {
        order.checkCurrent(action)
        HookTargetPolicy.checkTarget(target)
        val current = service ?: error("Framework unavailable")
        val requestedScope = HookTargetPolicy.canonicalScopeFor(target)
        val readNormalizedScope: () -> Collection<String> = {
            val raw = current.scope
            mutableGrantedScopes.value = raw.toSet()
            if (HookTargetPolicy.isScopeGranted(target, raw)) raw + requestedScope else raw
        }
        ensureHookScope(requestedScope, readScope = readNormalizedScope, checkCurrent = {
            check(service === current) { "Framework connection changed" }
            order.checkCurrent(action)
        }) {
            val ticket = scopeBudget.reserve(requestedScope)
            val outcome = ticket.outcome()
            actions.waiting(action)
            try {
                current.requestScope(listOf(requestedScope), ScopeListener(ticket))
                val approved = withTimeout(60_000) { outcome.await() }
                if (!approved && HookTargetPolicy.isSystemTarget(target)) {
                    android.util.Log.w(
                        "ThetaHook",
                        "Scope request for '$requestedScope' was not approved; check LSPosed Manager system scope",
                    )
                }
                check(approved || HookTargetPolicy.isScopeGranted(target, current.scope)) {
                    "Target scope not approved"
                }
            } finally { ticket.detach() }
        }
        rebuildStatuses()
        return HookPublishGrant(current, action, target)
    }

    /** Call off Main. Immutable remote file is committed before enabled selection.
     * Disable and publication share ONLY this IO lock; connection registration does not.
     */
    fun publish(context: Context, value: HookImport, grant: HookPublishGrant) = order.exclusive {
        appContext = context.applicationContext
        val current = grant.service
        order.checkCurrent(grant.action)
        check(service === current) { "Framework connection changed" }
        val publishTargets = grant.targets.distinct().ifEmpty { listOf(grant.target) }
        for (t in publishTargets) {
            check(
                t in value.descriptor.targets ||
                    value.descriptor.targets.any { HookTargetPolicy.canonicalScopeFor(it) == t },
            ) { "Scope grant target changed" }
            HookTargetPolicy.check(context, t)
            check(HookTargetPolicy.isScopeGranted(t, current.scope)) {
                "Target absent from granted scope"
            }
        }
        mutableGrantedScopes.value = current.scope.toSet()
        val hash = digest(value.bytes)
        val name = newHookPayloadName()
        val preferences = current.getRemotePreferences(HOOK_GROUP)
        syncRuntimeToken(context.applicationContext, preferences)
        val existingByTarget = readPublishedHooksFromPrefs(preferences).associateBy { it.target }
        val keepRunningByTarget = publishTargets.associateWith { t ->
            val existingForTarget = existingByTarget[t]
            HookTargetPolicy.isSystemTarget(t) &&
                existingForTarget != null &&
                existingForTarget.id == value.descriptor.id &&
                existingForTarget.enabled
        }
        val retention = HookPayloadRetention(object : HookPayloadDirectory {
            override fun list() = current.listRemoteFiles().toList()
            override fun selected(): String? {
                val text = preferences.getString("selection", null) ?: return null
                require(text.length <= 16384) { "Existing selection too large" }
                return JSONObject(text).getString("file")
            }
            override fun selectedFiles(): Set<String> = readSelectedRemoteFiles(preferences)
            override fun delete(name: String) { current.deleteRemoteFile(name) }
        }, selectionFence)
        // Reclaim only obsolete owned files, preserving all targets' selections even when disabled.
        retention.prepare(name)
        order.checkCurrent(grant.action)
        // Keep same-ID system hooks active until reboot to avoid a dead window; pause all other updates.
        for (t in publishTargets) {
            if (keepRunningByTarget[t] != true) {
                check(HookSlotPreferences.writeTargetEnabled(preferences, t, false)) {
                    "Could not pause prior selection"
                }
            }
        }
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(current.openRemoteFile(name)).use {
                it.write(value.bytes)
                it.flush()
            }
            val actual = ParcelFileDescriptor.AutoCloseInputStream(current.openRemoteFile(name)).use { it.bounded(HOOK_LIMIT) }
            check(digest(actual) == hash) { "Remote payload readback mismatch" }
            check(service === current) { "Framework connection changed during publication" }
            order.checkCurrent(grant.action)
            if (value.signers.isNotEmpty()) {
                val pins = context.getSharedPreferences("hook-signers", Context.MODE_PRIVATE)
                pins.edit().putString(value.descriptor.id, value.signers).commit()
            }
            order.checkCurrent(grant.action)
            val bootCount = readCurrentBootCount(context)
            val nowMillis = System.currentTimeMillis()
            selectionFence.beforeCommit()
            for (t in publishTargets) {
                check(
                    HookSlotPreferences.writePublication(
                        preferences = preferences,
                        descriptor = value.descriptor,
                        fileName = name,
                        sha256 = hash,
                        size = value.bytes.size,
                        signers = value.signers,
                        publishedBootCount = bootCount,
                        publishedAtMillis = nowMillis,
                        keepRunningOnUpdate = keepRunningByTarget[t] == true,
                        slotTarget = t,
                    ),
                ) {
                    "Selection commit failed; restart Theta to reload framework state before retry"
                }
            }
            selectionFence.committed()
            // A disable/new action arriving during commit must win, not be lost in the IO queue.
            order.checkCurrent(grant.action)
            check(service === current) { "Framework connection changed during selection commit" }
            val publishTargetSet = publishTargets.toSet()
            val declaredTargetSet = value.descriptor.targets.toSet()
            val existingSameId = readPublishedHooksFromPrefs(preferences).filter { it.id == value.descriptor.id }
            for (slot in existingSameId) {
                val isStaleUndeclared = slot.target !in declaredTargetSet
                val isSystemAlias = publishTargets.any { t ->
                    HookTargetPolicy.isSystemTarget(t) &&
                        slot.target != t &&
                        slot.target !in publishTargetSet &&
                        HookTargetPolicy.isSystemTarget(slot.target)
                }
                if ((isStaleUndeclared || isSystemAlias) && slot.enabled) {
                    runCatching { HookSlotPreferences.writeTargetEnabled(preferences, slot.target, false) }
                }
            }
            order.published(grant.action)
            val updated = readPublishedHooksFromPrefs(preferences)
            mirrorToLocal(localRegistryPrefs(context), updated)
            mutablePublishedHooks.value = updated
            rebuildStatuses()
        } catch (error: Throwable) {
            var allPaused = true
            var anyPaused = false
            for (t in publishTargets) {
                if (keepRunningByTarget[t] != true) {
                    anyPaused = true
                    val ok = runCatching {
                        HookSlotPreferences.writeTargetEnabled(preferences, t, false)
                    }.getOrDefault(false)
                    allPaused = allPaused && ok
                }
            }
            val paused = anyPaused && allPaused
            val cleaned = runCatching { retention.clean() }.isSuccess
            throw IllegalStateException("Publication failed; pause=$paused cleanup=$cleaned; ${error.message.orEmpty().take(150)}", error)
        }
        val cleaned = runCatching { retention.clean() }.isSuccess
        val publishTargetSet = publishTargets.toSet()
        val skippedTargets = value.descriptor.targets.filterNot { it in publishTargetSet }
        if (skippedTargets.isNotEmpty()) {
            actions.complete(
                grant.action,
                uiText(
                    R.string.status_hook_published_partial,
                    value.descriptor.id,
                    publishTargets.joinToString(", "),
                    skippedTargets.joinToString(", "),
                ),
            )
        } else {
            actions.complete(grant.action, uiText(R.string.hook_publication_status,
                uiText(R.string.status_hook_published, value.descriptor.id),
                if (cleaned) uiText(R.string.empty) else uiText(R.string.status_hook_cleanup_incomplete)))
        }
    }

    fun disableTarget(context: Context, target: String, action: Long) = order.exclusive {
        appContext = context.applicationContext
        HookTargetPolicy.checkTarget(target)
        val current = service
        if (current != null) {
            val preferences = current.getRemotePreferences(HOOK_GROUP)
            check(HookSlotPreferences.writeTargetEnabled(preferences, target, false)) {
                "Target switch write failed"
            }
            val updated = readPublishedHooksFromPrefs(preferences)
            mirrorToLocal(localRegistryPrefs(context), updated)
            mutablePublishedHooks.value = updated
        } else {
            val local = localRegistryPrefs(context)
            check(HookSlotPreferences.writeTargetEnabled(local, target, false)) {
                "Local hook switch write failed"
            }
            mutablePublishedHooks.value = readPublishedHooksFromPrefs(local)
        }
        rebuildStatuses()
        order.disabled(action)
        actions.complete(action, uiText(R.string.status_hook_target_disabled, target))
    }

    fun enableTarget(context: Context, target: String, action: Long) = order.exclusive {
        appContext = context.applicationContext
        HookTargetPolicy.checkTarget(target)
        val current = service
        if (current != null) {
            val preferences = current.getRemotePreferences(HOOK_GROUP)
            check(readHookSlotRaw(preferences, target) != null) { "No Hook published for $target" }
            check(HookSlotPreferences.writeTargetEnabled(preferences, target, true)) {
                "Target switch write failed"
            }
            val updated = readPublishedHooksFromPrefs(preferences)
            mirrorToLocal(localRegistryPrefs(context), updated)
            mutablePublishedHooks.value = updated
        } else {
            val local = localRegistryPrefs(context)
            check(readHookSlotRaw(local, target) != null) { "No Hook published for $target" }
            check(HookSlotPreferences.writeTargetEnabled(local, target, true)) {
                "Local hook switch write failed"
            }
            mutablePublishedHooks.value = readPublishedHooksFromPrefs(local)
        }
        rebuildStatuses()
        order.published(action)
        actions.complete(action, uiText(R.string.status_hook_target_enabled, target))
    }

    fun resetQuarantine(context: Context, target: String, action: Long) = order.exclusive {
        appContext = context.applicationContext
        HookTargetPolicy.checkTarget(target)
        runtimeStore.clearTarget(target, runtimeCachePrefs(context))
        val current = service
        val resetAt = System.currentTimeMillis()
        if (current != null) {
            val preferences = current.getRemotePreferences(HOOK_GROUP)
            preferences.edit().putLong(hookSlotResetKey(target), resetAt).commit()
            if (readHookSlotRaw(preferences, target) != null) {
                HookSlotPreferences.writeTargetEnabled(preferences, target, true)
            }
            val updated = readPublishedHooksFromPrefs(preferences)
            mirrorToLocal(localRegistryPrefs(context), updated)
            mutablePublishedHooks.value = updated
        }
        rebuildStatuses()
        order.published(action)
        actions.complete(action, uiText(R.string.status_hook_quarantine_reset, target))
    }

    /** Used by Market revocation and plugin lifecycle sync; disables all published slots matching [id]. */
    fun disableById(context: Context, id: String) = order.exclusive {
        appContext = context.applicationContext
        val local = localRegistryPrefs(context)
        val current = service
        val remote = current?.getRemotePreferences(HOOK_GROUP)
        val targets = ((remote?.let(::readPublishedHooksFromPrefs).orEmpty()) + readPublishedHooksFromPrefs(local))
            .filter { it.id == id }
            .map { it.target }
            .distinct()
        if (targets.isEmpty()) return@exclusive
        for (target in targets) {
            if (remote != null) {
                check(HookSlotPreferences.writeTargetEnabled(remote, target, false)) {
                    "Remote hook revocation disable failed"
                }
            }
            check(HookSlotPreferences.writeTargetEnabled(local, target, false)) {
                "Local hook revocation disable failed"
            }
        }
        val updated = if (remote != null) {
            readPublishedHooksFromPrefs(remote).also { mirrorToLocal(local, it) }
        } else {
            readPublishedHooksFromPrefs(local)
        }
        mutablePublishedHooks.value = updated
        rebuildStatuses()
    }

    /** Removes all published hook slots matching [id] from remote/local registries and cleans orphan payloads. */
    fun removeById(context: Context, id: String) = order.exclusive {
        appContext = context.applicationContext
        val local = localRegistryPrefs(context)
        val current = service
        val remote = current?.getRemotePreferences(HOOK_GROUP)
        val targets = ((remote?.let(::readPublishedHooksFromPrefs).orEmpty()) + readPublishedHooksFromPrefs(local))
            .filter { it.id == id }
            .map { it.target }
            .toSet()
        if (targets.isEmpty()) return@exclusive
        if (remote != null) {
            check(HookSlotPreferences.removeTargets(remote, targets)) {
                "Remote hook slot removal failed"
            }
            runCatching {
                HookPayloadRetention(
                    object : HookPayloadDirectory {
                        override fun list() = current.listRemoteFiles().toList()
                        override fun selected(): String? {
                            val text = remote.getString("selection", null) ?: return null
                            require(text.length <= 16384) { "Existing selection too large" }
                            return JSONObject(text).getString("file")
                        }
                        override fun selectedFiles(): Set<String> = readSelectedRemoteFiles(remote)
                        override fun delete(name: String) { current.deleteRemoteFile(name) }
                    },
                    selectionFence,
                ).clean()
            }
        }
        check(HookSlotPreferences.removeTargets(local, targets)) {
            "Local hook slot removal failed"
        }
        val cachePrefs = runtimeCachePrefs(context)
        targets.forEach { runtimeStore.clearTarget(it, cachePrefs) }
        val updated = if (remote != null) {
            readPublishedHooksFromPrefs(remote).also { mirrorToLocal(local, it) }
        } else {
            readPublishedHooksFromPrefs(local)
        }
        mutablePublishedHooks.value = updated
        rebuildStatuses()
    }

    fun enableById(context: Context, id: String, action: Long) = order.exclusive {
        appContext = context.applicationContext
        val local = localRegistryPrefs(context)
        val current = service
        val remote = current?.getRemotePreferences(HOOK_GROUP)
        val targets = ((remote?.let(::readPublishedHooksFromPrefs).orEmpty()) + readPublishedHooksFromPrefs(local))
            .filter { it.id == id }
            .map { it.target }
            .distinct()
        if (targets.isEmpty()) return@exclusive
        for (target in targets) {
            if (remote != null && readHookSlotRaw(remote, target) != null) {
                check(HookSlotPreferences.writeTargetEnabled(remote, target, true)) {
                    "Remote hook enable failed"
                }
            }
            if (readHookSlotRaw(local, target) != null) {
                check(HookSlotPreferences.writeTargetEnabled(local, target, true)) {
                    "Local hook enable failed"
                }
            }
        }
        val updated = if (remote != null) {
            readPublishedHooksFromPrefs(remote).also { mirrorToLocal(local, it) }
        } else {
            readPublishedHooksFromPrefs(local)
        }
        mutablePublishedHooks.value = updated
        rebuildStatuses()
        order.published(action)
        if (targets.isNotEmpty()) {
            actions.complete(action, uiText(R.string.status_hook_target_enabled, targets.joinToString()))
        }
    }

    /** Record a hook directly into local registry (for tests and offline revocation fixtures). */
    internal fun recordLocalPublishedHookForTest(context: Context, descriptor: HookDescriptor, fileName: String, sha256: String, signers: String) {
        val local = localRegistryPrefs(context)
        HookSlotPreferences.writePublication(local, descriptor, fileName, sha256, 1, signers)
        mutablePublishedHooks.value = readPublishedHooksFromPrefs(local)
        rebuildStatuses()
    }

    internal fun resetRuntimeStoreForTest(context: Context? = null, clearPersisted: Boolean = false) {
        runtimeStore.clearAll(if (clearPersisted && context != null) runtimeCachePrefs(context) else null)
        rebuildStatuses()
    }

    fun disable(action: Long) = order.exclusive {
        if (order.shouldDisable(action)) {
            val current = service ?: error("Framework unavailable; disable module/scope in framework manager")
            val preferences = current.getRemotePreferences(HOOK_GROUP)
            check(HookSlotPreferences.writeGlobalDisable(preferences)) {
                "Global switch write failed"
            }
            appContext?.let { ctx ->
                val updated = readPublishedHooksFromPrefs(preferences)
                mirrorToLocal(localRegistryPrefs(ctx), updated)
                mutablePublishedHooks.value = updated
            }
            rebuildStatuses()
            order.disabled(action)
            actions.complete(action, uiText(R.string.status_hook_disabled))
        }
    }

    fun fail(error: Throwable) {
        logFailure(error)
        actions.report(uiText(R.string.operation_failed, error.javaClass.simpleName))
    }

    private fun logFailure(error: Throwable) { android.util.Log.w("ThetaHook", "Hook operation failed", error) }
}

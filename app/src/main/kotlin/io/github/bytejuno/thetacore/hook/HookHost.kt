package io.github.bytejuno.thetacore.hook

import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.uiText

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.ParcelFileDescriptor
import io.github.bytejuno.thetacore.plugin.PlatformPluginSignatureVerifier
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

internal data class HookImport(val bytes: ByteArray, val descriptor: HookDescriptor, val signers: String)
internal data class HookPublishGrant(val service: XposedService, val action: Long, val target: String)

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
    ): Boolean {
        HookTargetPolicy.checkTarget(descriptor.target)
        val selection = JSONObject()
            .put("file", fileName)
            .put("sha256", sha256)
            .put("size", size)
            .put("id", descriptor.id)
            .put("version", descriptor.version)
            .put("target", descriptor.target)
            .put("signers", signers)
            .toString()
        val targets = readHookTargets(preferences) + descriptor.target
        val editor = preferences.edit()
            .putString(HOOK_SLOTS_KEY, encodeHookTargets(targets))
            .putString(hookSlotSelectionKey(descriptor.target), selection)
            .putBoolean(hookSlotEnabledKey(descriptor.target), true)
        if (descriptor.target == HOOK_TARGET) {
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
}

/** The official bootstrap delegate is reached through the platform-UID-gated provider. */
internal object HookHost {
    private val actions = HookActionStatus()
    val status = actions.status
    private val mutablePublishedHooks = MutableStateFlow<List<PublishedHook>>(emptyList())
    val publishedHooks = mutablePublishedHooks.asStateFlow()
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

    fun loadRegistry(context: Context) {
        appContext = context.applicationContext
        val current = service
        val hooks = if (current != null) {
            runCatching {
                val remote = current.getRemotePreferences(HOOK_GROUP)
                syncRemoteWithLocal(context.applicationContext, remote)
            }.getOrElse { readPublishedHooksFromPrefs(localRegistryPrefs(context)) }
        } else {
            readPublishedHooksFromPrefs(localRegistryPrefs(context))
        }
        mutablePublishedHooks.value = hooks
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
                    appContext?.let { ctx ->
                        runCatching {
                            mutablePublishedHooks.value = syncRemoteWithLocal(ctx, value.getRemotePreferences(HOOK_GROUP))
                        }
                    }
                } catch (error: Throwable) { fail(error) }
            }
            override fun onServiceDied(value: XposedService) {
                synchronized(connectionLock) {
                    if (service === value) {
                        service = null
                        actions.connection(order.next(), uiText(R.string.status_framework_disconnected))
                    }
                }
            }
        })
    }

    fun inspect(context: Context, uri: Uri): HookImport {
        val bytes = readHookSource { context.contentResolver.openInputStream(uri) }
        val file = File.createTempFile("hook-review-", ".apk", context.cacheDir)
        try {
            file.writeBytes(bytes)
            val signers = runCatching {
                PlatformPluginSignatureVerifier(context.packageManager).verify(file).sha256.joinToString(",")
            }.getOrDefault("")
            val descriptor = HookDescriptor.read(bytes)
            HookTargetPolicy.check(context, descriptor.target)
            return HookImport(bytes, descriptor, signers)
        } finally { file.delete() }
    }

    /** Record the explicit user's intent before dispatching work, not when IO happens to run. */
    fun beginAction(): Long = order.next().also(actions::begin)

    suspend fun runAction(action: Long, operation: suspend () -> Unit) =
        actions.run(action, Dispatchers.IO, { logFailure(it) }, operation)

    /** Callback receives only a detachable, bounded ticket; never the reviewed APK bytes. */
    private class ScopeListener(private val ticket: HookScopeTicket) : XposedService.OnScopeEventListener {
        override fun onScopeRequestApproved(approved: List<String>) { ticket.finish(ticket.target in approved) }
        override fun onScopeRequestFailed(message: String) { ticket.finish(false) }
    }

    suspend fun requestScope(target: String, action: Long): HookPublishGrant {
        order.checkCurrent(action)
        HookTargetPolicy.checkTarget(target)
        val current = service ?: error("Framework unavailable")
        ensureHookScope(target, readScope = { current.scope }, checkCurrent = {
            check(service === current) { "Framework connection changed" }
            order.checkCurrent(action)
        }) {
            val ticket = scopeBudget.reserve(target)
            val outcome = ticket.outcome()
            actions.waiting(action)
            try {
                current.requestScope(listOf(target), ScopeListener(ticket))
                check(withTimeout(60_000) { outcome.await() }) { "Target scope not approved" }
            } finally { ticket.detach() }
        }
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
        check(value.descriptor.target == grant.target) { "Scope grant target changed" }
        HookTargetPolicy.check(context, value.descriptor.target)
        check(value.descriptor.target in current.scope) { "Target absent from granted scope" }
        val hash = digest(value.bytes)
        val name = newHookPayloadName()
        val preferences = current.getRemotePreferences(HOOK_GROUP)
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
        // Only pause the target being updated; never disturb unrelated targets.
        check(HookSlotPreferences.writeTargetEnabled(preferences, value.descriptor.target, false)) {
            "Could not pause prior selection"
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
            selectionFence.beforeCommit()
            check(HookSlotPreferences.writePublication(preferences, value.descriptor, name, hash, value.bytes.size, value.signers)) {
                "Selection commit failed; restart Theta to reload framework state before retry"
            }
            selectionFence.committed()
            // A disable/new action arriving during commit must win, not be lost in the IO queue.
            order.checkCurrent(grant.action)
            check(service === current) { "Framework connection changed during selection commit" }
            order.published(grant.action)
            val updated = readPublishedHooksFromPrefs(preferences)
            mirrorToLocal(localRegistryPrefs(context), updated)
            mutablePublishedHooks.value = updated
        } catch (error: Throwable) {
            val paused = runCatching {
                HookSlotPreferences.writeTargetEnabled(preferences, value.descriptor.target, false)
            }.getOrDefault(false)
            val cleaned = runCatching { retention.clean() }.isSuccess
            throw IllegalStateException("Publication failed; pause=$paused cleanup=$cleaned; ${error.message.orEmpty().take(150)}", error)
        }
        val cleaned = runCatching { retention.clean() }.isSuccess
        actions.complete(grant.action, uiText(R.string.hook_publication_status,
            uiText(R.string.status_hook_published, value.descriptor.id),
            if (cleaned) uiText(R.string.empty) else uiText(R.string.status_hook_cleanup_incomplete)))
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
        order.published(action)
        actions.complete(action, uiText(R.string.status_hook_target_enabled, target))
    }

    /** Used by Market revocation enforcement; disables all published slots matching [id]. */
    fun disableById(context: Context, id: String) = order.exclusive {
        appContext = context.applicationContext
        val local = localRegistryPrefs(context)
        val current = service
        val remote = current?.getRemotePreferences(HOOK_GROUP)
        val targets = ((remote?.let(::readPublishedHooksFromPrefs).orEmpty()) + readPublishedHooksFromPrefs(local))
            .filter { it.id == id }
            .map { it.target }
            .distinct()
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

package io.github.bytejuno.thetacore.hook

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.UserManager
import dalvik.system.InMemoryDexClassLoader
import io.github.bytejuno.thetacore.sdk.HookEnvironment
import io.github.bytejuno.thetacore.sdk.HookMethodCallback
import io.github.bytejuno.thetacore.sdk.HookPlugin
import io.github.bytejuno.thetacore.sdk.HookRuntimeState
import io.github.bytejuno.thetacore.sdk.HookStringCallback
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

/** Static bridge: dynamically loaded plugins never invoke libxposed API themselves. */
class ThetaHookModule : XposedModule() {
    private class TargetSlotState {
        val attempted = AtomicBoolean(false)
        val allowed = AtomicBoolean(false)
        val reportDelivered = AtomicBoolean(false)
        val unlockReceiverRegistered = AtomicBoolean(false)
        @Volatile var preferences: SharedPreferences? = null
        @Volatile var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        @Volatile var selectionText: String? = null
        @Volatile var descriptorId: String = ""
        @Volatile var loadedVersion: Long = 0L
        @Volatile var lastState: HookRuntimeState = HookRuntimeState.UNKNOWN
        @Volatile var lastError: String? = null
        @Volatile var journalDir: File? = null
        @Volatile var hostContext: Context? = null
        private val logs = ArrayDeque<String>(HOOK_RUNTIME_MAX_LOGS)

        @Synchronized fun addLog(message: String) {
            val sanitized = message.replace('\n', ' ').replace('\r', ' ').trim().take(240)
            if (sanitized.isEmpty()) return
            while (logs.size >= HOOK_RUNTIME_MAX_LOGS) logs.removeFirst()
            logs.addLast(sanitized)
        }

        @Synchronized fun snapshotLogs(): List<String> = logs.toList()
    }

    private val attachHooked = AtomicBoolean(false)
    private val slots = ConcurrentHashMap<String, TargetSlotState>()
    @Volatile private var isSystemServer = false
    @Volatile private var processName = ""

    override fun onModuleLoaded(param: XposedModuleInterface.ModuleLoadedParam) {
        isSystemServer = param.isSystemServer
        processName = param.processName
    }

    override fun onSystemServerStarting(param: XposedModuleInterface.SystemServerStartingParam) {
        if (apiVersion < 102 || frameworkProperties and XposedInterface.PROP_CAP_REMOTE == 0L) return
        val prefs = runCatching { getRemotePreferences(HOOK_GROUP) }.getOrNull() ?: return
        val enabledSlots = HookTargetPolicy.SYSTEM_FRAMEWORK_TARGETS.mapNotNull { target ->
            val (raw, enabled) = readHookSlotRaw(prefs, target) ?: return@mapNotNull null
            if (!enabled) return@mapNotNull null
            val parsed = parsePublishedHook(raw, enabled = true) ?: return@mapNotNull null
            target to parsed
        }
        for ((target, _) in selectSystemSlotsToLoad(enabledSlots)) {
            val state = slots.computeIfAbsent(target) { TargetSlotState() }
            if (state.attempted.compareAndSet(false, true)) {
                try {
                    load(context = null, targetLoader = param.classLoader, target = target, state = state)
                } catch (_: Throwable) {
                    state.allowed.set(false)
                }
            }
        }
    }

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        if (apiVersion < 102 || frameworkProperties and XposedInterface.PROP_CAP_REMOTE == 0L) return
        val candidates = if (param.packageName == HOOK_TARGET) {
            // Preserve exact S1 main-process semantics for the dedicated S1 fixture target.
            if (processName != HOOK_TARGET) return
            listOf(HOOK_TARGET)
        } else {
            listOf(param.packageName, processName)
                .filter { it.isNotBlank() && runCatching { HookTargetPolicy.checkTarget(it) }.isSuccess }
                .filterNot { HookTargetPolicy.isSystemTarget(it) }
                .distinct()
        }
        if (candidates.isEmpty()) return
        val prefs = runCatching { getRemotePreferences(HOOK_GROUP) }.getOrNull() ?: return
        val configured = candidates.filter { target -> readHookSlotRaw(prefs, target)?.second == true }
        if (configured.isEmpty()) return
        if (!attachHooked.compareAndSet(false, true)) return
        val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
        hook(attach).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
            val result = chain.proceed() // Never swallow/retry an original exception.
            val context = chain.getArg(0) as? Context
            if (context != null) {
                for (target in configured) {
                    if (target == HOOK_TARGET && context.packageName != HOOK_TARGET) continue
                    val state = slots.computeIfAbsent(target) { TargetSlotState() }
                    if (state.attempted.compareAndSet(false, true)) {
                        try {
                            load(context = context, targetLoader = param.classLoader, target = target, state = state)
                        } catch (_: Throwable) {
                            state.allowed.set(false)
                        }
                    }
                }
            }
            result
        }
    }

    private fun isSlotEnabled(state: TargetSlotState, target: String): Boolean = try {
        val prefs = state.preferences ?: return false
        val current = readHookSlotRaw(prefs, target) ?: return false
        if (!state.allowed.get() || !current.second) return false
        if (current.first == state.selectionText) return true
        shouldKeepRunningOnUpdate(target, state.descriptorId, current.first, current.second)
    } catch (_: Throwable) {
        false
    }

    private fun load(context: Context?, targetLoader: ClassLoader, target: String, state: TargetSlotState) {
        HookTargetPolicy.checkTarget(target)
        val prefs = getRemotePreferences(HOOK_GROUP)
        val (text, initialEnabled) = readHookSlotRaw(prefs, target) ?: return
        if (!initialEnabled) return
        require(text.length <= 16384)
        val selected = JSONObject(text)
        require(selected.getString("target") == target)
        val name = selected.getString("file")
        require(name.matches(Regex("[A-Za-z0-9_.-]{1,240}\\.apk")) && !name.contains(".."))
        val expected = selected.getString("sha256")
        require(expected.matches(Regex("[0-9a-f]{64}")))
        val size = selected.getInt("size")
        require(size in 1..HOOK_LIMIT)
        val bytes = ParcelFileDescriptor.AutoCloseInputStream(openRemoteFile(name)).use { it.bounded(HOOK_LIMIT) }
        require(bytes.size == size && digest(bytes) == expected)
        val descriptor = HookDescriptor.read(bytes)
        require(
            descriptor.id == selected.getString("id") &&
                descriptor.version == selected.getLong("version") &&
                target in descriptor.targets,
        )
        val version = if (context != null) {
            runCatching { context.packageManager.getPackageInfo(target, 0).longVersionCode }.getOrDefault(0L)
        } else 0L
        val journalKeyInput = if (target == HOOK_TARGET) {
            "${descriptor.id}:${descriptor.version}:$version"
        } else {
            "${descriptor.id}:${descriptor.version}:$target:$version"
        }
        val journalKey = digest(journalKeyInput.toByteArray())
        val journalDir = resolveJournalDir(context)
        state.descriptorId = descriptor.id
        state.loadedVersion = descriptor.version
        state.journalDir = journalDir
        state.hostContext = context
        state.preferences = prefs
        state.selectionText = text
        if (journalDir != null) {
            runCatching {
                val resetAt = prefs.getLong(hookSlotResetKey(target), 0L)
                val stateFile = File(journalDir, "$journalKey.state")
                if (resetAt > 0L && stateFile.exists() && resetAt > stateFile.lastModified()) {
                    stateFile.delete()
                    state.addLog("Cleared quarantine state after host reset")
                }
            }
        }
        val startup = if (journalDir != null) {
            val journal = HookStartupJournal(journalDir, journalKey)
            if (!journal.begin()) {
                state.lastState = HookRuntimeState.QUARANTINED
                state.lastError = "Startup journal quarantined after repeated incomplete starts"
                state.addLog("Quarantined: startup journal blocked admission for v${descriptor.version}")
                emitRuntimeReport(state, target, HookRuntimeState.QUARANTINED, state.lastError)
                return
            }
            HookStartupLifecycle(journal)
        } else null
        val handles = mutableListOf<XposedInterface.HookHandle>()
        val installing = AtomicBoolean(true)
        fun observeSelection() {
            try {
                // A changed selection never loads a replacement in this process.
                val current = readHookSlotRaw(prefs, target)
                if (current == null || !current.second) {
                    state.allowed.set(false)
                    startup?.disable()
                    state.lastState = HookRuntimeState.DISABLED
                    state.addLog("Disabled by host selection change")
                    emitRuntimeReport(state, target, HookRuntimeState.DISABLED, state.lastError)
                } else if (current.first != text) {
                    if (shouldKeepRunningOnUpdate(target, descriptor.id, current.first, current.second)) {
                        state.addLog("Keeping v${descriptor.version} active until reboot (newer version published)")
                        emitRuntimeReport(state, target, HookRuntimeState.ACTIVE, state.lastError)
                    } else {
                        state.allowed.set(false)
                        startup?.disable()
                        state.lastState = HookRuntimeState.DISABLED
                        state.addLog("Paused v${descriptor.version} pending restart (selection changed)")
                        emitRuntimeReport(state, target, HookRuntimeState.DISABLED, state.lastError)
                    }
                }
            } catch (error: Throwable) {
                state.allowed.set(false)
                state.lastError = error.message ?: error.javaClass.simpleName
                state.lastState = HookRuntimeState.ERROR
                runCatching { startup?.failure() }
                emitRuntimeReport(state, target, HookRuntimeState.ERROR, state.lastError)
            }
        }
        val breaker = HookCircuitBreaker(HOOK_CIRCUIT_BREAKER_THRESHOLD) {
            state.allowed.set(false)
            state.lastState = HookRuntimeState.CIRCUIT_OPEN
            state.lastError = "Circuit breaker tripped after consecutive callback faults"
            state.addLog("Circuit breaker opened for v${descriptor.version}")
            runCatching { startup?.failure() }
            emitRuntimeReport(state, target, HookRuntimeState.CIRCUIT_OPEN, state.lastError)
        }
        try {
            // Publish before registering: a concurrent disable must never be undone
            // by the install path setting allowed back to true.
            state.allowed.set(true)
            state.listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
                observeSelection()
            }.also { prefs.registerOnSharedPreferenceChangeListener(it) }
            observeSelection()
            val dex = mutableListOf<ByteBuffer>()
            var total = 0
            val names = mutableSetOf<String>()
            ZipInputStream(bytes.inputStream()).use { zip ->
                var entries = 0
                while (true) {
                    val item = zip.nextEntry ?: break
                    require(++entries <= 4096)
                    val part = zip.bounded(2 * HOOK_LIMIT - total)
                    total += part.size
                    if (item.name.matches(Regex("classes([2-9]|[1-9][0-9]+)?\\.dex"))) {
                        require(names.add(item.name) && names.size <= 8)
                        require(part.size >= 8 && part.copyOfRange(0, 4).contentEquals(byteArrayOf(100, 101, 120, 10)))
                        dex += ByteBuffer.wrap(part)
                    }
                }
            }
            require(dex.isNotEmpty())
            val loader = InMemoryDexClassLoader(dex.toTypedArray(), HookPlugin::class.java.classLoader)
            val plugin = loader.loadClass(descriptor.entry).getDeclaredConstructor().newInstance() as HookPlugin
            plugin.install(object : HookEnvironment {
                override val target: String = target
                override val classLoader: ClassLoader = targetLoader
                override val processName: String = this@ThetaHookModule.processName
                override val appContext: Any? = context

                private fun registerBefore(executable: java.lang.reflect.Executable, callback: HookMethodCallback) {
                    check(installing.get() && handles.size < MAX_HOOK_HANDLES)
                    handles += hook(executable).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                        val originalArgs = chain.args.toTypedArray()
                        HookMethodInterceptors.invokeBeforeMethod(
                            isEnabled = { isSlotEnabled(state, target) },
                            breaker = breaker,
                            callback = callback,
                            thisObject = chain.thisObject,
                            originalArgs = originalArgs,
                            proceed = { updatedArgs -> chain.proceed(updatedArgs) },
                        )
                    }
                }

                private fun registerAfter(executable: java.lang.reflect.Executable, callback: HookMethodCallback) {
                    check(installing.get() && handles.size < MAX_HOOK_HANDLES)
                    handles += hook(executable).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                        val originalArgs = chain.args.toTypedArray()
                        HookMethodInterceptors.invokeAfterMethod(
                            isEnabled = { isSlotEnabled(state, target) },
                            breaker = breaker,
                            callback = callback,
                            thisObject = chain.thisObject,
                            originalArgs = originalArgs,
                            proceed = { chain.proceed() },
                        )
                    }
                }

                override fun afterString(className: String, methodName: String, callback: HookStringCallback) {
                    check(installing.get() && handles.size < MAX_HOOK_HANDLES)
                    val method = resolveHookMethod(targetLoader, className, methodName, emptyList())
                    require(method.returnType == String::class.java)
                    handles += hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                        HookMethodInterceptors.invokeAfterString(
                            isEnabled = { isSlotEnabled(state, target) },
                            breaker = breaker,
                            callback = callback,
                            proceed = { chain.proceed() },
                        )
                    }
                }

                override fun beforeMethod(
                    className: String,
                    methodName: String,
                    parameterTypes: List<String>,
                    callback: HookMethodCallback,
                ) {
                    registerBefore(resolveHookMethod(targetLoader, className, methodName, parameterTypes), callback)
                }

                override fun afterMethod(
                    className: String,
                    methodName: String,
                    parameterTypes: List<String>,
                    callback: HookMethodCallback,
                ) {
                    registerAfter(resolveHookMethod(targetLoader, className, methodName, parameterTypes), callback)
                }

                override fun beforeAllMethods(
                    className: String,
                    methodName: String,
                    callback: HookMethodCallback,
                ): Int {
                    val methods = resolveAllHookMethods(targetLoader, className, methodName)
                    methods.forEach { registerBefore(it, callback) }
                    return methods.size
                }

                override fun afterAllMethods(
                    className: String,
                    methodName: String,
                    callback: HookMethodCallback,
                ): Int {
                    val methods = resolveAllHookMethods(targetLoader, className, methodName)
                    methods.forEach { registerAfter(it, callback) }
                    return methods.size
                }

                override fun beforeDeclaredMethod(method: java.lang.reflect.Method, callback: HookMethodCallback) {
                    registerBefore(method, callback)
                }

                override fun afterDeclaredMethod(method: java.lang.reflect.Method, callback: HookMethodCallback) {
                    registerAfter(method, callback)
                }

                override fun beforeConstructor(
                    className: String,
                    parameterTypes: List<String>,
                    callback: HookMethodCallback,
                ) {
                    registerBefore(resolveHookConstructor(targetLoader, className, parameterTypes), callback)
                }

                override fun afterConstructor(
                    className: String,
                    parameterTypes: List<String>,
                    callback: HookMethodCallback,
                ) {
                    registerAfter(resolveHookConstructor(targetLoader, className, parameterTypes), callback)
                }

                override fun launchThetaWakeup(
                    context: Any,
                    initialText: String?,
                    autoSend: Boolean,
                ): Boolean = launchThetaWakeupFromContext(context, initialText, autoSend)

                override fun startThetaIntent(
                    context: Any,
                    action: String,
                    extras: Map<String, String>,
                ): Boolean = startThetaIntentFromContext(context, action, extras)

                override fun logDiagnostic(message: String) {
                    runCatching {
                        state.addLog(message)
                        writeRuntimeFile(state, target, state.lastState, state.lastError)
                    }
                }
            })
            check(handles.isNotEmpty())
            startup?.installed()
            state.lastState = HookRuntimeState.ACTIVE
            state.lastError = null
            state.addLog("Installed ${handles.size} hook handle(s) for v${descriptor.version} on $target")
            emitRuntimeReport(state, target, HookRuntimeState.ACTIVE, null)
            observeSelection()
        } catch (error: Throwable) {
            state.allowed.set(false)
            state.lastState = HookRuntimeState.ERROR
            state.lastError = error.message ?: error.javaClass.simpleName
            state.addLog("Load error: ${state.lastError}")
            emitRuntimeReport(state, target, HookRuntimeState.ERROR, state.lastError)
            runCatching { startup?.failure() }
            handles.forEach { runCatching { it.unhook() } }
            throw error
        } finally {
            installing.set(false)
        }
        // A successful deliberate disable acknowledges immediately. Otherwise, an
        // abnormal exit before this timer still counts conservatively as incomplete.
        val looper = Looper.getMainLooper()
        if (looper != null) {
            val handler = Handler(looper)
            if (isSystemServer) {
                // Retry pushing live status after system boot settles so Theta receives it cleanly.
                handler.postDelayed({ emitRuntimeReport(state, target, state.lastState, state.lastError, isRetry = true) }, 15_000)
                handler.postDelayed({ emitRuntimeReport(state, target, state.lastState, state.lastError, isRetry = true) }, 30_000)
            } else {
                // Early-boot processes such as SystemUI load during Direct Boot before Theta's CE
                // provider/token are reachable. Re-emit once the user unlocks and retry if undelivered.
                val appCtx = context?.applicationContext ?: context
                val unlocked = runCatching {
                    appCtx?.getSystemService(UserManager::class.java)?.isUserUnlocked
                }.getOrNull()
                if (appCtx != null && unlocked == false && state.unlockReceiverRegistered.compareAndSet(false, true)) {
                    runCatching {
                        val receiver = object : BroadcastReceiver() {
                            override fun onReceive(receiverCtx: Context?, intent: Intent?) {
                                runCatching { appCtx.unregisterReceiver(this) }
                                handler.postDelayed(
                                    { emitRuntimeReport(state, target, state.lastState, state.lastError, isRetry = true) },
                                    3_000,
                                )
                            }
                        }
                        appCtx.registerReceiver(
                            receiver,
                            IntentFilter(Intent.ACTION_USER_UNLOCKED),
                            Context.RECEIVER_NOT_EXPORTED,
                        )
                    }
                }
                handler.postDelayed({
                    if (!state.reportDelivered.get()) {
                        emitRuntimeReport(state, target, state.lastState, state.lastError, isRetry = true)
                    }
                }, 15_000)
                handler.postDelayed({
                    if (!state.reportDelivered.get()) {
                        emitRuntimeReport(state, target, state.lastState, state.lastError, isRetry = true)
                    }
                }, 45_000)
            }
            if (startup != null) {
                handler.postDelayed({
                    runCatching { startup.stable() }.onFailure { state.allowed.set(false) }
                }, 30_000)
            }
        }
    }

    private fun resolveReportContext(state: TargetSlotState): Context? {
        state.hostContext?.let { return it }
        return runCatching {
            val activityThread = Class.forName("android.app.ActivityThread")
            val current = activityThread.getMethod("currentActivityThread").invoke(null) ?: return null
            activityThread.getMethod("getSystemContext").invoke(current) as? Context
        }.getOrNull()
    }

    private fun buildRuntimeReport(
        state: TargetSlotState,
        target: String,
        runtimeState: HookRuntimeState,
        lastError: String?,
    ): HookRuntimeReport {
        val reportCtx = resolveReportContext(state)
        return HookRuntimeReport(
            id = state.descriptorId,
            target = target,
            loadedVersion = state.loadedVersion,
            state = runtimeState,
            processName = processName.ifBlank { if (isSystemServer) "system_server" else target },
            pid = runCatching { Process.myPid() }.getOrDefault(0),
            bootCount = readCurrentBootCount(reportCtx),
            updatedAtMillis = System.currentTimeMillis(),
            lastError = lastError,
            diagnosticLogs = state.snapshotLogs(),
        )
    }

    private fun writeRuntimeFile(
        state: TargetSlotState,
        target: String,
        runtimeState: HookRuntimeState,
        lastError: String?,
    ) {
        val dir = state.journalDir ?: return
        if (state.descriptorId.isBlank()) return
        runCatching {
            if (!dir.isDirectory && !dir.mkdirs()) return
            val payload = buildRuntimeReport(state, target, runtimeState, lastError).toJson().toString()
            val file = File(dir, safeHookRuntimeFileName(target))
            val pending = File(dir, "${file.name}.pending")
            pending.outputStream().use {
                it.write(payload.toByteArray())
                it.fd.sync()
            }
            Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun emitRuntimeReport(
        state: TargetSlotState,
        target: String,
        runtimeState: HookRuntimeState,
        lastError: String?,
        isRetry: Boolean = false,
    ) {
        if (state.descriptorId.isBlank()) return
        if (!isRetry) {
            state.reportDelivered.set(false)
        }
        runCatching {
            val report = buildRuntimeReport(state, target, runtimeState, lastError)
            val payload = report.toJson().toString()
            val dir = state.journalDir
            if (dir != null) {
                runCatching {
                    if (dir.isDirectory || dir.mkdirs()) {
                        val file = File(dir, safeHookRuntimeFileName(target))
                        val pending = File(dir, "${file.name}.pending")
                        pending.outputStream().use {
                            it.write(payload.toByteArray())
                            it.fd.sync()
                        }
                        Files.move(pending.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    }
                }
            }
            val token = state.preferences?.getString(HOOK_RUNTIME_TOKEN_KEY, null).orEmpty()
            val ctx = resolveReportContext(state)
            if (token.isNotBlank() && ctx != null) {
                val thread = Thread {
                    runCatching {
                        val extras = Bundle().apply {
                            putString("token", token)
                            putString("payload", payload)
                        }
                        val reply = ctx.contentResolver.call(
                            Uri.parse("content://$HOOK_RUNTIME_AUTHORITY"),
                            HOOK_RUNTIME_METHOD_REPORT,
                            null,
                            extras,
                        )
                        if (reply?.getBoolean("ok", false) == true) {
                            state.reportDelivered.set(true)
                        }
                    }
                }
                thread.isDaemon = true
                thread.name = "theta-hook-report"
                thread.start()
            }
        }
    }

    private fun resolveJournalDir(context: Context?): File? {
        if (context != null) {
            return File(context.createDeviceProtectedStorageContext().filesDir, "theta-hook-s1")
        }
        val systemDir = File(HOOK_RUNTIME_DIR_SYSTEM)
        return if ((systemDir.isDirectory && systemDir.canWrite()) || systemDir.mkdirs()) systemDir else null
    }

    private companion object {
        const val MAX_HOOK_HANDLES = 128
    }
}

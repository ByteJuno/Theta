package io.github.bytejuno.thetacore.hook

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import dalvik.system.InMemoryDexClassLoader
import io.github.bytejuno.thetacore.sdk.HookEnvironment
import io.github.bytejuno.thetacore.sdk.HookMethodCallback
import io.github.bytejuno.thetacore.sdk.HookPlugin
import io.github.bytejuno.thetacore.sdk.HookStringCallback
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream

/** Static bridge: dynamically loaded plugins never invoke libxposed API themselves. */
class ThetaHookModule : XposedModule() {
    private class TargetSlotState {
        val attempted = AtomicBoolean(false)
        val allowed = AtomicBoolean(false)
        @Volatile var preferences: SharedPreferences? = null
        @Volatile var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        @Volatile var selectionText: String? = null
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
        for (target in listOf("system_server", "android")) {
            val slotRaw = readHookSlotRaw(prefs, target) ?: continue
            if (!slotRaw.second) continue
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
        state.allowed.get() && current.second && current.first == state.selectionText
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
                descriptor.target == target,
        )
        val version = if (context != null) {
            runCatching { context.packageManager.getPackageInfo(target, 0).longVersionCode }.getOrDefault(0L)
        } else 0L
        val journalKeyInput = if (target == HOOK_TARGET) {
            "${descriptor.id}:${descriptor.version}:$version"
        } else {
            "${descriptor.id}:${descriptor.version}:${descriptor.target}:$version"
        }
        val journalDir = resolveJournalDir(context)
        val startup = if (journalDir != null) {
            val journal = HookStartupJournal(journalDir, digest(journalKeyInput.toByteArray()))
            if (!journal.begin()) return
            HookStartupLifecycle(journal)
        } else null
        val handles = mutableListOf<XposedInterface.HookHandle>()
        val installing = AtomicBoolean(true)
        fun observeSelection() {
            try {
                // A changed selection never loads a replacement in this process.
                val current = readHookSlotRaw(prefs, target)
                if (current == null || current.first != text || !current.second) {
                    state.allowed.set(false)
                    startup?.disable()
                }
            } catch (_: Throwable) {
                state.allowed.set(false)
                runCatching { startup?.failure() }
            }
        }
        val breaker = HookCircuitBreaker(HOOK_CIRCUIT_BREAKER_THRESHOLD) {
            state.allowed.set(false)
            runCatching { startup?.failure() }
        }
        try {
            state.preferences = prefs
            state.selectionText = text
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
                    check(installing.get() && handles.size < MAX_HOOK_HANDLES)
                    val method = resolveHookMethod(targetLoader, className, methodName, parameterTypes)
                    handles += hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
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

                override fun afterMethod(
                    className: String,
                    methodName: String,
                    parameterTypes: List<String>,
                    callback: HookMethodCallback,
                ) {
                    check(installing.get() && handles.size < MAX_HOOK_HANDLES)
                    val method = resolveHookMethod(targetLoader, className, methodName, parameterTypes)
                    handles += hook(method).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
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

                override fun launchThetaWakeup(
                    context: Any,
                    initialText: String?,
                    autoSend: Boolean,
                ): Boolean = launchThetaWakeupFromContext(context, initialText, autoSend)
            })
            check(handles.isNotEmpty())
            startup?.installed()
            observeSelection()
        } catch (error: Throwable) {
            state.allowed.set(false)
            runCatching { startup?.failure() }
            handles.forEach { runCatching { it.unhook() } }
            throw error
        } finally {
            installing.set(false)
        }
        // A successful deliberate disable acknowledges immediately. Otherwise, an
        // abnormal exit before this timer still counts conservatively as incomplete.
        if (startup != null) {
            val looper = Looper.getMainLooper()
            if (looper != null) {
                Handler(looper).postDelayed({
                    runCatching { startup.stable() }.onFailure { state.allowed.set(false) }
                }, 30_000)
            }
        }
    }

    private fun resolveJournalDir(context: Context?): File? {
        if (context != null) {
            return File(context.createDeviceProtectedStorageContext().filesDir, "theta-hook-s1")
        }
        val systemDir = File("/data/system/theta-hook-s1")
        return if ((systemDir.isDirectory && systemDir.canWrite()) || systemDir.mkdirs()) systemDir else null
    }

    private companion object {
        const val MAX_HOOK_HANDLES = 64
    }
}

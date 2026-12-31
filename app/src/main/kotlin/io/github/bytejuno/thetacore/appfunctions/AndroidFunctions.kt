package io.github.bytejuno.thetacore.appfunctions

import android.app.appfunctions.*
import android.app.appsearch.GenericDocument
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.annotation.RequiresApi
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.*
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private fun Context.preferences() = getSharedPreferences("app_function_access", Context.MODE_PRIVATE)
internal fun Context.canExecuteFunctions() = checkSelfPermission("android.permission.EXECUTE_APP_FUNCTIONS") == PackageManager.PERMISSION_GRANTED
internal fun Context.appFunctionAccess(write: Boolean) = preferences().getBoolean("discover", false) &&
    (!write || canExecuteFunctions() && preferences().getBoolean("execute", false))
internal fun Context.setFunctionAccess(write: Boolean, enabled: Boolean) {
    val prefs = preferences().edit()
    if (write) prefs.putBoolean("execute", enabled && appFunctionAccess(false) && canExecuteFunctions())
    else {
        prefs.putBoolean("discover", enabled)
        if (!enabled) prefs.putBoolean("execute", false)
    }
    prefs.apply()
}

private const val SERVICE = "android.app.appfunctions.AppFunctionService"
private const val BIND = "android.permission.BIND_APP_FUNCTION_SERVICE"

private class FunctionLabels(private val context: Context) {
    private val labels = mutableMapOf<String, String>()
    fun label(packageName: String): String = labels.getOrPut(packageName) {
        val pm = context.packageManager
        try {
            pm.getApplicationLabel(pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))).toString().take(256)
        } catch (_: PackageManager.NameNotFoundException) { "" }
    }
}

internal fun appFunctionTools(context: Context) =
    if (Build.VERSION.SDK_INT >= 36) functionTools(AndroidFunctions(context)) else emptyList()

@RequiresApi(36)
private class AndroidFunctions(private val context: Context) : FunctionGateway {
    private val executor = Executor { it.run() }
    private fun manager() = context.getSystemService(AppFunctionManager::class.java) ?: throw UnsupportedOperationException()

    override suspend fun discover(target: String?, id: String?, query: FunctionQuery): JsonObject {
        if (!context.appFunctionAccess(false)) throw FunctionAccessDisabled()
        val labels = FunctionLabels(context)
        if (Build.VERSION.SDK_INT >= 37) {
            try { return Search37.search(manager(), executor, target, id, query, labels) }
            catch (_: SecurityException) { /* Show visible providers and report partial discovery. */ }
        }
        val intent = Intent(SERVICE).apply { if (target != null) setPackage(target) }
        val packages = context.packageManager.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0))
            .mapNotNull { it.serviceInfo?.takeIf { service -> service.exported && service.permission == BIND }?.packageName }
            .distinct().sorted()
        val matches = query.page(packages) { FunctionFields(it, labels.label(it)) }
        val page = FunctionCatalogPage<JsonElement>(matches.entries.map(::JsonPrimitive), matches.truncated)
            .fitDiscoveryBudget()
        return buildJsonObject {
            put("providers_only", true)
            put("truncated", page.truncated)
            put("packages", JsonArray(page.entries))
            put("notice", "Full metadata discovery requires Android 17 and system permission.")
            if (target != null && id != null && target in packages) {
                try { put("enabled", enabled(target, id)) }
                catch (_: SecurityException) { put("access_limited", true) }
            }
        }
    }

    private suspend fun enabled(target: String, id: String): Boolean = suspendCancellableCoroutine { pending ->
        manager().isAppFunctionEnabled(id, target, executor, object : OutcomeReceiver<Boolean, Exception> {
            override fun onResult(result: Boolean) { if (pending.isActive) pending.resume(result) }
            override fun onError(error: Exception) { if (pending.isActive) pending.resumeWithException(error) }
        })
    }

    override suspend fun execute(target: String, id: String, parameters: JsonObject, onSubmit: () -> Unit): JsonObject {
        if (!context.appFunctionAccess(true)) throw FunctionAccessDisabled()
        if (!enabled(target, id)) throw UnsupportedOperationException()
        val request = ExecuteAppFunctionRequest.Builder(target, id).setParameters(parameterDocument(parameters)).build()
        val reply = suspendCancellableCoroutine<ExecuteAppFunctionResponse> { pending ->
            val signal = CancellationSignal()
            pending.invokeOnCancellation { signal.cancel() }
            if (!context.appFunctionAccess(true)) throw FunctionAccessDisabled()
            val system = manager()
            if (!pending.isActive) return@suspendCancellableCoroutine
            onSubmit()
            system.executeAppFunction(request, executor, signal, object : OutcomeReceiver<ExecuteAppFunctionResponse, AppFunctionException> {
                override fun onResult(result: ExecuteAppFunctionResponse) { if (pending.isActive) pending.resume(result) }
                override fun onError(error: AppFunctionException) { if (pending.isActive) pending.resumeWithException(error) }
            })
        }
        return buildJsonObject {
            put("package", target)
            put("function_id", id)
            put("result", documentJson(reply.resultDocument))
        }
    }
}

@RequiresApi(37)
private object Search37 {
    suspend fun search(manager: AppFunctionManager, executor: Executor, target: String?, id: String?,
        query: FunctionQuery, labels: FunctionLabels): JsonObject {
        val spec = AppFunctionSearchSpec.Builder().setScopes(setOf(AppFunctionMetadata.SCOPE_GLOBAL)).apply {
            if (id != null && target != null) setFunctionNames(setOf(AppFunctionName(target, id)))
            else if (target != null) setPackageNames(setOf(target))
        }.build()
        val rows = suspendCancellableCoroutine<List<AppFunctionMetadata>> { pending ->
            manager.searchAppFunctions(spec, executor, object : OutcomeReceiver<List<AppFunctionMetadata>, Exception> {
                override fun onResult(result: List<AppFunctionMetadata>) { if (pending.isActive) pending.resume(result) }
                override fun onError(error: Exception) { if (pending.isActive) pending.resumeWithException(error) }
            })
        }
        val page = query.page(rows) { row ->
            val name = row.name
            val schema = row.schemaMetadata
            FunctionFields(name.packageName, labels.label(name.packageName), name.functionIdentifier,
                schema?.name.orEmpty(), schema?.category.orEmpty())
        }
        val results = FunctionCatalogPage<JsonElement>(page.entries.map { row ->
            buildJsonObject {
                put("package", row.name.packageName)
                put("function_id", row.name.functionIdentifier)
                if (id != null) put("metadata", documentJson(row.metadataDocument))
            }
        }, page.truncated)
        // Exact lookups can include one large metadata document; preserve the tool's excerpt fallback.
        val response = if (id == null) results.fitDiscoveryBudget() else results
        return buildJsonObject {
            put("providers_only", false)
            put("truncated", response.truncated)
            put("functions", JsonArray(response.entries))
        }
    }
}

internal fun parameterDocument(parameters: JsonObject): GenericDocument {
    validateParameters(parameters)
    val builder = GenericDocument.Builder<GenericDocument.Builder<*>>("", "", "")
    for ((key, value) in parameters) {
        val values = if (value is JsonArray) value else listOf(value)
        if (values.first() is JsonObject) {
            builder.setPropertyDocument(key, *values.map { parameterDocument(it.jsonObject) }.toTypedArray())
            continue
        }
        val items = values.map { it.jsonPrimitive }
        val first = items.first()
        when {
            first.isString -> builder.setPropertyString(key, *items.map { it.content }.toTypedArray())
            first.booleanOrNull != null -> builder.setPropertyBoolean(key, *items.map { it.boolean }.toBooleanArray())
            first.longOrNull != null -> builder.setPropertyLong(key, *items.map { it.long }.toLongArray())
            else -> builder.setPropertyDouble(key, *items.map { it.double }.toDoubleArray())
        }
    }
    return builder.build()
}

/** Bound work before JSON encoding and omit opaque parcelables, intents and binary payloads. */
internal fun documentJson(document: GenericDocument): JsonObject {
    var remaining = 256
    fun encode(doc: GenericDocument, depth: Int): JsonObject = buildJsonObject {
        if (doc.propertyNames.size > 64) put("_truncated", true)
        for (key in doc.propertyNames.take(64)) {
            if (--remaining <= 0 || depth > 6) { put("_truncated", true); break }
            val raw = doc.getProperty(key) ?: continue
            val size = java.lang.reflect.Array.getLength(raw)
            if (size > 64 || size >= remaining) put("_truncated", true)
            val parts = buildJsonArray {
                for (i in 0 until size.coerceAtMost(64)) {
                    if (--remaining <= 0) break
                    when (val item = java.lang.reflect.Array.get(raw, i)) {
                        is String -> add(JsonPrimitive(item.take(2048)))
                        is Boolean -> add(JsonPrimitive(item))
                        is Long -> add(JsonPrimitive(item))
                        is Double -> if (item.isFinite()) add(JsonPrimitive(item))
                        is GenericDocument -> add(encode(item, depth + 1))
                    }
                }
            }
            if (parts.isNotEmpty()) put(key.take(128), parts.singleOrNull() ?: parts)
        }
    }
    return encode(document, 0)
}

package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.content.Context
import io.github.bytejuno.thetacore.root.*
import io.github.bytejuno.thetacore.screen.screenShellQuote
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.json.*
import java.io.ByteArrayInputStream
import java.nio.file.Files
import kotlin.concurrent.thread

internal val VIRTUAL_DISPLAY_APP_PROCESS_ENV_KEYS = listOf(
    "ANDROID_ROOT",
    "ANDROID_DATA",
    "ANDROID_ART_ROOT",
    "ANDROID_I18N_ROOT",
    "ANDROID_TZDATA_ROOT",
    "ANDROID_ASSETS",
    "ANDROID_STORAGE",
    "BOOTCLASSPATH",
    "DEX2OATBOOTCLASSPATH",
)

/** Pass only allowlisted ART runtime variables needed by app_process inside env -i supervision. */
internal fun virtualDisplayDaemonCommand(
    apkPath: String,
    env: Map<String, String> = System.getenv(),
): String {
    val assignments = buildList {
        for (key in VIRTUAL_DISPLAY_APP_PROCESS_ENV_KEYS) {
            val value = env[key]?.takeIf { it.isNotEmpty() && '\u0000' !in it }
                ?: when (key) {
                    "ANDROID_ROOT" -> "/system"
                    "ANDROID_DATA" -> "/data"
                    else -> null
                }
            if (value != null) add("$key=${screenShellQuote(value)}")
        }
        add("CLASSPATH=${screenShellQuote(apkPath)}")
    }
    return "${assignments.joinToString(" ")} app_process /system/bin " +
        "io.github.bytejuno.thetacore.screen.virtualdisplay.VirtualDisplayDaemon"
}

/** Same process-group receipts as RootBridge. Protocol bytes use stdin/stdout, never argv/logs. */
internal class RootVirtualDisplayTransport(private val context: Context) : VirtualDisplayTransport {
    override val ready get() = RootRuntime.rootReady
    override suspend fun open(): VirtualDisplayConnection {
        if (!ready) throw VirtualDisplayFailure("ROOT_NOT_CONFIRMED")
        currentCoroutineContext().ensureActive()
        val parent = context.noBackupFilesDir.resolve("root-calls").apply { mkdirs() }
        val directory = Files.createTempDirectory(parent.toPath(), "virtual-").toFile()
        val command = virtualDisplayDaemonCommand(context.applicationInfo.sourceDir)
        val builder = ProcessBuilder("su", "-c", rootSupervisorScript(command, directory, interactive = true))
        builder.environment().clear(); builder.environment().putAll(rootProcessEnvironment())
        val process = try { builder.start() } catch (_: Exception) {
            directory.delete(); throw VirtualDisplayFailure("ROOT_START_FAILED")
        }
        // SuRootProcess owns receipt truth; this connection owns both bounded protocol readers.
        val receiptProcess = object : Process() {
            override fun getInputStream() = ByteArrayInputStream(byteArrayOf())
            override fun getErrorStream() = ByteArrayInputStream(byteArrayOf())
            override fun getOutputStream() = process.outputStream
            override fun waitFor() = process.waitFor()
            override fun exitValue() = process.exitValue()
            override fun destroy() = process.destroy()
            override fun destroyForcibly(): Process { process.destroyForcibly(); return this }
            override fun isAlive() = process.isAlive
        }
        return RootVirtualDisplayConnection(process, SuRootProcess(receiptProcess, directory))
    }
}

private class RootVirtualDisplayConnection(private val process: Process, private val supervised: RootProcess) : VirtualDisplayConnection {
    private val replies = Channel<JsonObject>(1)
    private val reader = thread(name = "theta-virtual-replies", isDaemon = true) {
        try {
            process.inputStream.use { input ->
                while (true) {
                    val line = VirtualDisplayProtocol.readLine(input, VirtualDisplayProtocol.RESPONSE_BYTES) ?: break
                    val value = Json.parseToJsonElement(line).jsonObject
                    check(replies.trySend(value).isSuccess)
                }
            }
        } catch (_: Exception) { supervised.requestStop() }
        finally { replies.close() }
    }
    private val errors = thread(name = "theta-virtual-errors", isDaemon = true) {
        // Drain without retaining Android diagnostics or sensitive payloads.
        runCatching { process.errorStream.use { val b = ByteArray(4096); while (it.read(b) >= 0) Unit } }
    }
    override suspend fun exchange(command: VirtualDisplayCommand, size: VirtualDisplaySize?): JsonObject {
        val encoded = try { VirtualDisplayProtocol.encode(command, size) }
        catch (_: Exception) { throw VirtualDisplayFailure("INVALID_COMMAND") }
        var sent = false
        try {
            return withTimeout(25_000) {
                withContext(Dispatchers.IO) {
                    sent = true
                    process.outputStream.write((encoded + "\n").toByteArray()); process.outputStream.flush()
                }
                replies.receive()
            }
        } catch (cancelled: CancellationException) { requestStop(); throw cancelled }
        catch (_: Exception) { throw VirtualDisplayFailure("CHANNEL_LOST", sent && command.writes) }
    }
    override fun requestStop() = supervised.requestStop()
    override suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
        requestStop()
        while (!supervised.actualExit || reader.isAlive || errors.isAlive) delay(20)
        supervised.close()
        replies.cancel()
    }
}

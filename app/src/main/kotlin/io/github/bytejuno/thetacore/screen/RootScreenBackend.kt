package io.github.bytejuno.thetacore.screen

import android.content.Context
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.root.*
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import java.nio.file.Files

internal fun screenShellQuote(value: String) = "'" + value.replace("'", "'\\''") + "'"

/** Only uses an already explicitly confirmed root grant; never probes su on discovery. */
internal class RootScreenBackend(
    private val context: Context,
    private val bridge: RootBridge,
    private val authorized: () -> Boolean = { RootRuntime.rootReady },
    private val persistentInput: RootMainScreenClient? = null,
) : ScreenControlBackend {
    override val ready get() = authorized()
    override suspend fun execute(action: ScreenAction): ScreenReply = withContext(Dispatchers.IO) {
        if (!ready) return@withContext unavailableScreenReply(context.getString(R.string.screen_permission_required))
        persistentInput?.let { client ->
            when (val outcome = client.tryExecute(action)) {
                is RootMainInputOutcome.Handled -> return@withContext outcome.reply
                RootMainInputOutcome.FallbackToShell -> Unit
            }
        }
        val parent = File(context.noBackupFilesDir, "screen-calls").apply { mkdirs() }
        val directory = Files.createTempDirectory(parent.toPath(), "call-").toFile()
        val data = File(directory, "data")
        val readFailure = if (action.name == "screen_ui_tree") R.string.screen_tree_read_failed else R.string.screen_read_failed
        try {
            val output = screenShellQuote(data.absolutePath)
            val command = when (action.name) {
                // Prefer raw RGBA screencap to bypass slow single-threaded zlib PNG encoding;
                // falls back to `screencap -p` below if the device emits an exotic pixel format.
                "screen_capture", "screen_zoom" -> "ulimit -f 98304; screencap > $output"
                "screen_ui_tree" -> "ulimit -f 2048; uiautomator dump --compressed $output >/dev/null"
                "screen_tap", "screen_tap_element" -> "input tap ${action.number("x")} ${action.number("y")}"
                "screen_long_press", "screen_long_press_element" -> "input swipe ${action.number("x")} ${action.number("y")} ${action.number("x")} ${action.number("y")} ${action.number("durationMs", 800)}"
                "screen_swipe" -> "input swipe ${action.number("x1")} ${action.number("y1")} ${action.number("x2")} ${action.number("y2")} ${action.number("durationMs", 400)}"
                "screen_scroll" -> {
                    val area = action.targetBounds ?: ScreenBounds(
                        (action.displayWidth * 0.08f).toInt(),
                        (action.displayHeight * 0.16f).toInt(),
                        (action.displayWidth * 0.92f).toInt(),
                        (action.displayHeight * 0.84f).toInt(),
                    )
                    val amount = action.optionalText("amount") ?: "page"
                    val swipe = computeScrollSwipe(area, action.text("direction"), amount)
                    val duration = if (amount == "small") 160 else 240
                    "input swipe ${swipe.x1} ${swipe.y1} ${swipe.x2} ${swipe.y2} $duration"
                }
                "screen_key" -> "input keyevent " + mapOf("back" to 4, "home" to 3, "recents" to 187, "enter" to 66).getValue(action.text("key"))
                "app_launch" -> {
                    val component = context.packageManager.getLaunchIntentForPackage(action.text("packageName"))?.component
                        ?: return@withContext unavailableScreenReply(context.getString(R.string.screen_app_missing))
                    "am start -W -n ${screenShellQuote(component.flattenToString())}"
                }
                "screen_input_text" -> {
                    // Payload is private UTF-8 data, never a shell/argv value or diagnostic string.
                    data.writeText(action.text("text"), Charsets.UTF_8)
                    val submitSuffix = if (action.boolean("submit", false)) " && input keyevent 66" else ""
                    "CLASSPATH=${screenShellQuote(context.applicationInfo.sourceDir)} app_process /system/bin " +
                        "io.github.bytejuno.thetacore.screen.ScreenClipboardMain $output && input keyevent 279$submitSuffix"
                }
                else -> return@withContext unavailableScreenReply("Unsupported root screen action")
            }
            val result = bridge.execute(command, 25_000)
            if (!result.commandStarted) {
                RootRuntime.markUnavailable()
                return@withContext unavailableScreenReply(context.getString(R.string.screen_permission_required))
            }
            if (action.name == "screen_input_text" && result.outcome == RootOutcome.COMPLETED && result.exitCode == 78)
                return@withContext unavailableScreenReply(context.getString(R.string.screen_focus_required))
            if (result.outcome != RootOutcome.COMPLETED || result.exitCode != 0) {
                // Reading may fall back only after the root worker has positively exited.
                if (!action.writes) return@withContext unavailableScreenReply(context.getString(readFailure))
                return@withContext ScreenReply(ToolResult(context.getString(R.string.screen_action_unknown),
                    isError = true, effect = ToolEffect.UNKNOWN))
            }
            val value = when (action.name) {
                "screen_capture" -> decodeCaptureWithPngFallback(data, output) { bytes ->
                    decodeScreenCapture(bytes, action.annotateNodes)
                }
                "screen_zoom" -> decodeCaptureWithPngFallback(data, output) { bytes ->
                    decodeAndCropScreenRegion(
                        bytes,
                        action.number("x1"), action.number("y1"), action.number("x2"), action.number("y2"),
                    )
                }
                "screen_ui_tree" -> ToolResult(
                    structured = parseScreenXmlWithNodes(
                        String(readBounded(data, 1024 * 1024), Charsets.UTF_8),
                        action.number("maxNodes", SCREEN_NODE_LIMIT),
                    ).json,
                    effect = ToolEffect.NONE,
                )
                "screen_input_text" -> ToolResult(
                    text = context.getString(R.string.screen_action_sent),
                    structured = buildJsonObject {
                        if (action.boolean("submit", false)) put("submitted", JsonPrimitive(true))
                    }.takeIf { it.isNotEmpty() },
                    effect = ToolEffect.APPLIED,
                )
                else -> ToolResult(context.getString(R.string.screen_action_sent), effect = ToolEffect.APPLIED)
            }
            ScreenReply(value)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            ScreenReply(ToolResult(context.getString(if (action.writes) R.string.screen_action_unknown else readFailure),
                isError = true, effect = if (action.writes) ToolEffect.UNKNOWN else ToolEffect.NONE), !action.writes)
        } finally {
            // RootBridge has already joined privileged process-group cleanup and readers.
            data.delete(); directory.delete()
        }
    }

    private suspend fun decodeCaptureWithPngFallback(
        data: File,
        quotedOutput: String,
        decode: (ByteArray) -> ToolResult,
    ): ToolResult {
        val raw = runCatching { readBounded(data, SCREEN_RAW_CAPTURE_BYTES) }.getOrNull()
        if (raw != null) {
            runCatching { decode(raw) }.getOrNull()?.let { return it }
        }
        // Fallback for exotic pixel formats (e.g. 10-bit HDR RGBA_1010102): ask screencap to encode PNG.
        data.delete()
        val pngResult = bridge.execute("ulimit -f 32768; screencap -p > $quotedOutput", 25_000)
        check(pngResult.outcome == RootOutcome.COMPLETED && pngResult.exitCode == 0)
        return decode(readBounded(data, 16 * 1024 * 1024))
    }
}

internal fun readBounded(file: File, limit: Int): ByteArray = file.inputStream().use {
    val bytes = it.readNBytes(limit + 1)
    require(bytes.size <= limit)
    bytes
}

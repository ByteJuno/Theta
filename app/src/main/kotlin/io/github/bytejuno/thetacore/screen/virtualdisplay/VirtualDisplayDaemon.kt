package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.annotation.SuppressLint
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.Keep
import io.github.bytejuno.thetacore.screen.encodeScreenCapture
import io.github.bytejuno.thetacore.sdk.ToolContent
import kotlinx.serialization.json.*
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** Supervised app_process only. No framework-private API is loaded in the host process. */
@Keep
internal object VirtualDisplayDaemon {
    @JvmStatic
    @SuppressLint("PrivateApi", "SoonBlockedPrivateApi")
    fun main(args: Array<String>) {
        if (args.isNotEmpty()) exitProcess(78)
        serve(System.`in`, System.out)
    }

    fun serve(input: java.io.InputStream, output: java.io.OutputStream) {
        val engine = DaemonDisplay()
        val lastCommand = java.util.concurrent.atomic.AtomicLong(SystemClock.elapsedRealtime())
        val finished = AtomicBoolean()
        val watchdog = thread(name = "theta-virtual-watchdog", isDaemon = true) {
            try {
                while (!finished.get()) {
                    Thread.sleep(1000)
                    if (SystemClock.elapsedRealtime() - lastCommand.get() >= 240_000) {
                        engine.close(); exitProcess(0)
                    }
                }
            } catch (_: InterruptedException) { }
        }
        Runtime.getRuntime().addShutdownHook(Thread { engine.close() })
        val incoming = java.util.concurrent.ArrayBlockingQueue<String>(1)
        thread(name = "theta-virtual-stdin", isDaemon = true) {
            try {
                while (!finished.get()) {
                    val line = VirtualDisplayProtocol.readLine(input, VirtualDisplayProtocol.COMMAND_BYTES) ?: break
                    check(incoming.offer(line))
                }
            } catch (_: Throwable) { }
            finally {
                // EOF must release even while an action or frame acquisition is blocked.
                if (!finished.get()) { engine.close(); exitProcess(0) }
            }
        }
        try {
            while (true) {
                val line = incoming.take()
                var started = false
                var close = false
                val response = try {
                    val command = VirtualDisplayProtocol.decode(line, engine.dimensions())
                    lastCommand.set(SystemClock.elapsedRealtime())
                    val data = when (command.operation) {
                        "create" -> engine.create(command.args)
                        "init_main" -> engine.initMain(command.args)
                        "close" -> { close = true; engine.close(); buildJsonObject {} }
                        else -> {
                            if (engine.isUnsupported(command.operation)) throw VirtualDisplayFailure("UNSUPPORTED_OPERATION")
                            started = command.writes
                            engine.execute(command)
                        }
                    }
                    buildJsonObject { put("ok", true); data.forEach { (k, v) -> put(k, v) } }
                } catch (error: Throwable) {
                    val failure = error as? VirtualDisplayFailure
                    val reportStarted = if (failure != null && !failure.mayHaveExecuted) false else started
                    buildJsonObject {
                        put("ok", false); put("started", reportStarted)
                        put("code", failure?.code ?: if (reportStarted) "ACTION_UNKNOWN" else "ROM_OR_PROTOCOL_REJECTED")
                    }
                }
                val bytes = (response.toString() + "\n").toByteArray()
                check(bytes.size <= VirtualDisplayProtocol.RESPONSE_BYTES)
                output.write(bytes); output.flush()
                if (close) break
            }
        } catch (_: Throwable) { /* EOF/protocol damage terminates this connection without diagnostics. */ }
        finally { finished.set(true); watchdog.interrupt(); engine.close() }
        exitProcess(0)
    }
}

@SuppressLint("PrivateApi", "SoonBlockedPrivateApi")
private class DaemonDisplay : AutoCloseable {
    @Volatile private var display: VirtualDisplay? = null
    @Volatile private var reader: ImageReader? = null
    private var mainDisplay = false
    private var size: VirtualDisplaySize? = null
    private var input: VirtualDisplayInput? = null
    private val closed = AtomicBoolean()
    private val frames = VirtualDisplayFrames()

    fun isUnsupported(operation: String) = mainDisplay && operation in setOf("capture", "move_to_main")

    fun initMain(args: JsonObject): JsonObject {
        check(display == null && !closed.get())
        val config = VirtualDisplaySize(
            args.getValue("width").jsonPrimitive.int,
            args.getValue("height").jsonPrimitive.int,
            args["dpi"]?.jsonPrimitive?.intOrNull ?: 420,
        )
        if (mainDisplay && input != null) {
            size = config
            return buildJsonObject { put("displayId", 0) }
        }
        if (android.os.Build.VERSION.SDK_INT !in 33..37) throw VirtualDisplayFailure("UNSUPPORTED_ANDROID")
        if (Looper.myLooper() == null) Looper.prepare()
        val uid = android.system.Os.getuid()
        check(uid in setOf(0, 2000))
        // Keep UID 0 on Display 0 so InputManager.injectInputEvent bypasses HyperOS/MIUI/ColorOS
        // shell-UID INJECT_EVENTS blocks (no USB debugging security toggle needed).
        // IClipboard requires UID 2000 (com.android.shell), so skip it when staying UID 0.
        val inputs = VirtualDisplayInput(requireClipboard = uid != 0)
        if (closed.get()) throw VirtualDisplayFailure("SESSION_STOPPED")
        size = config; input = inputs; mainDisplay = true
        return buildJsonObject { put("displayId", 0) }
    }

    fun create(args: JsonObject): JsonObject {
        check(display == null && !mainDisplay && !closed.get())
        val config = VirtualDisplaySize(args.getValue("width").jsonPrimitive.int,
            args.getValue("height").jsonPrimitive.int, args.getValue("dpi").jsonPrimitive.int)
        if (android.os.Build.VERSION.SDK_INT !in 33..37) throw VirtualDisplayFailure("UNSUPPORTED_ANDROID")
        if (Looper.myLooper() == null) Looper.prepare()
        check(android.system.Os.getuid() in setOf(0, 2000))
        // Package/UID ownership is checked by clipboard and display Binder services.
        if (android.system.Os.getuid() == 0) { android.system.Os.setgid(2000); android.system.Os.setuid(2000) }
        val activity = Class.forName("android.app.ActivityThread")
        val thread = activity.getDeclaredMethod("currentActivityThread").invoke(null)
            ?: activity.getDeclaredMethod("systemMain").invoke(null)
        val system = activity.getDeclaredMethod("getSystemContext").invoke(thread) as Context
        val context = object : ContextWrapper(system) {
            override fun getPackageName() = "com.android.shell"
            override fun getOpPackageName() = "com.android.shell"
        }
        val global = Class.forName("android.hardware.display.DisplayManagerGlobal")
        val configType = Class.forName("android.hardware.display.VirtualDisplayConfig")
        val builderType = Class.forName("android.hardware.display.VirtualDisplayConfig\$Builder")
        val expected = listOf(Context::class.java, android.media.projection.MediaProjection::class.java,
            configType, VirtualDisplay.Callback::class.java, java.util.concurrent.Executor::class.java) +
            if (android.os.Build.VERSION.SDK_INT == 33) listOf(Context::class.java) else emptyList()
        val create = global.methods.singleOrNull { it.name == "createVirtualDisplay" &&
            it.parameterTypes.toList() == expected && it.returnType == VirtualDisplay::class.java }
            ?: throw VirtualDisplayFailure("UNSUPPORTED_ROM_SIGNATURE")
        val inputs = VirtualDisplayInput() // Validate all injection/clipboard signatures before allocation.
        val imageReader = ImageReader.newInstance(config.width, config.height, PixelFormat.RGBA_8888, 2)
        reader = imageReader
        if (closed.get()) { imageReader.close(); throw VirtualDisplayFailure("SESSION_STOPPED") }
        val builder = builderType.getConstructor(String::class.java, Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).newInstance("Theta background", config.width, config.height, config.dpi)
        // PUBLIC | OWN_CONTENT_ONLY | SUPPORTS_TOUCH | DESTROY_CONTENT_ON_REMOVAL | TRUSTED.
        // Destroy tasks rather than migrating background content onto the physical display.
        builderType.getMethod("setSurface", android.view.Surface::class.java).invoke(builder, imageReader.surface)
        val created = createCompatibleVirtualDisplay { flags ->
            builderType.getMethod("setFlags", Int::class.javaPrimitiveType).invoke(builder, flags)
            val built = builderType.getMethod("build").invoke(builder)
            val params = mutableListOf<Any?>(context, null, built, null, null)
            if (expected.size == 6) params += null
            create.invoke(global.getMethod("getInstance").invoke(null), *params.toTypedArray()) as? VirtualDisplay
                ?: throw VirtualDisplayFailure("DISPLAY_CREATE_REJECTED")
        }
        display = created
        if (closed.get()) { created.release(); throw VirtualDisplayFailure("SESSION_STOPPED") }
        require(created.display.displayId > 0)
        size = config; input = inputs
        return buildJsonObject { put("displayId", created.display.displayId) }
    }
    fun execute(command: VirtualDisplayCommand): JsonObject {
        val id = if (mainDisplay) 0 else requireNotNull(display).display.displayId
        return when (command.operation) {
            "capture" -> {
                if (mainDisplay) throw VirtualDisplayFailure("UNSUPPORTED_OPERATION")
                capture(preview = "preview" in command.args)
            }
            "ping" -> buildJsonObject { put("displayId", id) }
            "move_to_main" -> {
                if (mainDisplay) throw VirtualDisplayFailure("UNSUPPORTED_OPERATION")
                val pkg = command.args["packageName"]?.jsonPrimitive?.contentOrNull?.trim()
                val res = moveVirtualTaskToMainDisplay(resolveActivityTaskManager(), id, pkg)
                buildJsonObject {
                    put("moved", res.ok)
                    put("code", res.code)
                    if (res.taskId > 0) put("taskId", res.taskId)
                }
            }
            else -> { requireNotNull(input).execute(command, id); buildJsonObject {} }
        }
    }
    fun dimensions() = size
    private fun capture(preview: Boolean): JsonObject {
        val source = requireNotNull(reader)
        return frames.capture(waitForFirst = !preview) {
            source.acquireLatestImage()?.use { frame ->
                val plane = frame.planes.single()
                require(plane.pixelStride == 4)
                val bitmap = copyVirtualDisplayFrame(plane.buffer, frame.width, frame.height, plane.rowStride, plane.pixelStride)
                try {
                    val result = encodeScreenCapture(bitmap)
                    CaptureFrame((result.content.single() as ToolContent.Media).bytes, frame.width, frame.height,
                        (result.structured as JsonObject)["protectedBlackScreen"]?.jsonPrimitive?.booleanOrNull == true)
                } finally { bitmap.recycle() }
            }
        }.let { frame ->
            buildJsonObject {
                put("jpeg", Base64.getEncoder().encodeToString(frame.jpeg))
                put("width", frame.width); put("height", frame.height)
                put("protectedDisplay", frame.isLikelyProtectedBlackFrame)
            }
        }
    }
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            frames.close()
            runCatching { display?.release() }
            runCatching { reader?.close() }
        }
    }
}

/** One bounded encoded frame per display; never retain an ImageReader slot or a Bitmap. */
internal class VirtualDisplayFrames(
    private val now: () -> Long = SystemClock::uptimeMillis,
    private val pause: () -> Unit = { Thread.sleep(16) },
) : AutoCloseable {
    private var latest: CaptureFrame? = null
    private var closed = false

    fun capture(waitForFirst: Boolean = true, acquire: () -> CaptureFrame?): CaptureFrame {
        val deadline = now() + 4000
        while (true) {
            synchronized(this) { if (closed) throw VirtualDisplayFailure("SESSION_STOPPED") }
            val fresh = acquire()
            synchronized(this) {
                // EOF can close the display while frame conversion is in progress.
                if (closed) throw VirtualDisplayFailure("SESSION_STOPPED")
                if (fresh != null) latest = fresh
                latest?.let { return it }
            }
            if (!waitForFirst || now() >= deadline) throw VirtualDisplayFailure("FRAME_UNAVAILABLE")
            pause()
        }
    }

    @Synchronized override fun close() { closed = true; latest = null }
}

/** ImageReader may omit padding after the final row. Pack valid RGBA rows into ARGB in one native upload. */
internal fun copyVirtualDisplayFrame(buffer: java.nio.ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): Bitmap {
    VirtualDisplaySize(width, height)
    require(pixelStride == 4 && rowStride >= width * 4 && rowStride <= (width + 4096) * 4)
    val source = buffer.duplicate()
    val start = source.position()
    val rowBytes = width * 4
    require((height - 1L) * rowStride + rowBytes.toLong() <= source.remaining())
    val pixels = IntArray(width * height)
    val rawRow = ByteArray(rowBytes)
    var dst = 0
    for (y in 0 until height) {
        source.position(start + y * rowStride)
        source.get(rawRow, 0, rowBytes)
        var i = 0
        while (i < rowBytes) {
            val r = rawRow[i].toInt() and 0xFF
            val g = rawRow[i + 1].toInt() and 0xFF
            val b = rawRow[i + 2].toInt() and 0xFF
            val a = rawRow[i + 3].toInt() and 0xFF
            pixels[dst++] = (a shl 24) or (r shl 16) or (g shl 8) or b
            i += 4
        }
    }
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    return try {
        bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
        bitmap
    } catch (error: Throwable) { bitmap.recycle(); throw error }
}

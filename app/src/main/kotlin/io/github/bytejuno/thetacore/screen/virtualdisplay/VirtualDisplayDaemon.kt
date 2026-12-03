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
        val engine = DaemonDisplay()
        val lastCommand = java.util.concurrent.atomic.AtomicLong(SystemClock.elapsedRealtime())
        val finished = AtomicBoolean()
        val watchdog = thread(name = "theta-virtual-watchdog", isDaemon = true) {
            try {
                while (!finished.get()) {
                    Thread.sleep(1000)
                    if (SystemClock.elapsedRealtime() - lastCommand.get() >= 90_000) {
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
                    val line = VirtualDisplayProtocol.readLine(System.`in`, VirtualDisplayProtocol.COMMAND_BYTES) ?: break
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
                        "close" -> { close = true; engine.close(); buildJsonObject {} }
                        else -> { started = command.writes; engine.execute(command) }
                    }
                    buildJsonObject { put("ok", true); data.forEach { (k, v) -> put(k, v) } }
                } catch (error: Throwable) {
                    buildJsonObject {
                        put("ok", false); put("started", started)
                        put("code", (error as? VirtualDisplayFailure)?.code ?: if (started) "ACTION_UNKNOWN" else "ROM_OR_PROTOCOL_REJECTED")
                    }
                }
                val bytes = (response.toString() + "\n").toByteArray()
                check(bytes.size <= VirtualDisplayProtocol.RESPONSE_BYTES)
                System.out.write(bytes); System.out.flush()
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
    private var size: VirtualDisplaySize? = null
    private var input: VirtualDisplayInput? = null
    private val closed = AtomicBoolean()

    fun create(args: JsonObject): JsonObject {
        check(display == null && !closed.get())
        val config = VirtualDisplaySize(args.getValue("width").jsonPrimitive.int,
            args.getValue("height").jsonPrimitive.int, args.getValue("dpi").jsonPrimitive.int)
        if (android.os.Build.VERSION.SDK_INT !in 33..36) throw VirtualDisplayFailure("UNSUPPORTED_ANDROID")
        if (Looper.myLooper() == null) Looper.prepareMainLooper()
        check(android.system.Os.getuid() == 0)
        // Package/UID ownership is checked by clipboard and display Binder services.
        android.system.Os.setgid(2000); android.system.Os.setuid(2000)
        val activity = Class.forName("android.app.ActivityThread")
        val thread = activity.getDeclaredMethod("systemMain").invoke(null)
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
        builderType.getMethod("setFlags", Int::class.javaPrimitiveType).invoke(builder, 1 or 8 or 64 or 256 or 1024)
        builderType.getMethod("setSurface", android.view.Surface::class.java).invoke(builder, imageReader.surface)
        val built = builderType.getMethod("build").invoke(builder)
        val params = mutableListOf<Any?>(context, null, built, null, null)
        if (expected.size == 6) params += null
        val created = create.invoke(global.getMethod("getInstance").invoke(null), *params.toTypedArray()) as? VirtualDisplay
            ?: throw VirtualDisplayFailure("DISPLAY_CREATE_REJECTED")
        display = created
        if (closed.get()) { created.release(); throw VirtualDisplayFailure("SESSION_STOPPED") }
        require(created.display.displayId > 0)
        size = config; input = inputs
        return buildJsonObject { put("displayId", created.display.displayId) }
    }
    fun execute(command: VirtualDisplayCommand): JsonObject {
        val id = requireNotNull(display).display.displayId
        return when (command.operation) {
            "capture" -> capture()
            "ping" -> buildJsonObject { put("displayId", id) }
            else -> { requireNotNull(input).execute(command, id); buildJsonObject {} }
        }
    }
    fun dimensions() = size
    private fun capture(): JsonObject {
        val source = requireNotNull(reader)
        val deadline = SystemClock.uptimeMillis() + 4000
        var image = source.acquireLatestImage()
        while (image == null && SystemClock.uptimeMillis() < deadline && !closed.get()) {
            Thread.sleep(16); image = source.acquireLatestImage()
        }
        val frame = image ?: throw VirtualDisplayFailure("FRAME_UNAVAILABLE")
        return frame.use {
            val plane = frame.planes.single()
            require(plane.pixelStride == 4)
            val bitmap = copyVirtualDisplayFrame(plane.buffer, frame.width, frame.height, plane.rowStride, plane.pixelStride)
            try {
                val result = encodeScreenCapture(bitmap)
                val jpeg = (result.content.single() as ToolContent.Media).bytes
                buildJsonObject {
                    put("jpeg", Base64.getEncoder().encodeToString(jpeg))
                    put("width", frame.width); put("height", frame.height)
                    put("protectedDisplay", (result.structured as JsonObject)["protectedBlackScreen"]?.jsonPrimitive?.booleanOrNull == true)
                }
            } finally { bitmap.recycle() }
        }
    }
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            runCatching { display?.release() }
            runCatching { reader?.close() }
        }
    }
}

/** ImageReader may omit padding after the final row. Copy only valid RGBA pixels. */
internal fun copyVirtualDisplayFrame(buffer: java.nio.ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int): Bitmap {
    VirtualDisplaySize(width, height)
    require(pixelStride == 4 && rowStride >= width * 4 && rowStride <= (width + 4096) * 4)
    val source = buffer.duplicate()
    val start = source.position()
    require((height - 1L) * rowStride + width * 4L <= source.remaining())
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val row = IntArray(width)
    try {
        for (y in 0 until height) {
            for (x in 0 until width) {
                val offset = start + y * rowStride + x * 4
                row[x] = ((source.get(offset + 3).toInt() and 255) shl 24) or
                    ((source.get(offset).toInt() and 255) shl 16) or
                    ((source.get(offset + 1).toInt() and 255) shl 8) or (source.get(offset + 2).toInt() and 255)
            }
            bitmap.setPixels(row, 0, width, 0, y, width, 1)
        }
        return bitmap
    } catch (error: Throwable) { bitmap.recycle(); throw error }
}

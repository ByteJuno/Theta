package io.github.bytejuno.thetacore.screen.virtualdisplay

import io.github.bytejuno.thetacore.screen.SCREEN_IMAGE_BYTES
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer

internal data class VirtualDisplaySize(val width: Int = 1080, val height: Int = 2400, val dpi: Int = 420) {
    init { require(width in 64..4096 && height in 64..4096 && width.toLong() * height <= 8_000_000 && dpi in 72..960) }
}

/** Intentionally not a data class: text and captured pixels must never appear in diagnostics. */
internal class CaptureFrame(val jpeg: ByteArray, val width: Int, val height: Int, val isLikelyProtectedBlackFrame: Boolean) {
    init { require(jpeg.isNotEmpty() && jpeg.size <= SCREEN_IMAGE_BYTES); VirtualDisplaySize(width, height) }
    override fun toString() = "CaptureFrame(redacted)"
}

internal class VirtualDisplayCommand(val operation: String, val args: JsonObject = buildJsonObject {}) {
    val writes get() = operation !in setOf("create", "init_main", "capture", "ping", "close")
    override fun toString() = "VirtualDisplayCommand($operation, redacted)"
}

internal object VirtualDisplayProtocol {
    const val COMMAND_BYTES = 96 * 1024
    const val RESPONSE_BYTES = 1100 * 1024
    fun readLine(input: InputStream, limit: Int): String? {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) { check(bytes.size() == 0) { "TRUNCATED_PROTOCOL" }; return null }
            if (b == 10) break
            require(bytes.size() < limit) { "PROTOCOL_LIMIT" }
            bytes.write(b)
        }
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
    }
    fun encode(command: VirtualDisplayCommand, size: VirtualDisplaySize? = null): String {
        validate(command, size)
        return buildJsonObject { put("op", command.operation); put("args", command.args) }.toString().also {
            require(it.toByteArray().size <= COMMAND_BYTES)
        }
    }
    fun decode(line: String, size: VirtualDisplaySize? = null): VirtualDisplayCommand {
        require(line.toByteArray().size <= COMMAND_BYTES)
        val value = Json.parseToJsonElement(line).jsonObject
        require(value.keys == setOf("op", "args"))
        return VirtualDisplayCommand(value.getValue("op").jsonPrimitive.content, value.getValue("args").jsonObject)
            .also { validate(it, size) }
    }
    fun validate(command: VirtualDisplayCommand, size: VirtualDisplaySize?) {
        val a = command.args
        fun fields(vararg names: String) { require(a.keys.all { it in names }) }
        fun integer(key: String, range: IntRange): Int {
            val p = a.getValue(key).jsonPrimitive
            require(!p.isString)
            return requireNotNull(p.intOrNull).also { require(it in range) }
        }
        fun coordinate(x: String, y: String) {
            val s = requireNotNull(size)
            integer(x, 0 until s.width); integer(y, 0 until s.height)
        }
        when (command.operation) {
            "create" -> { fields("width", "height", "dpi"); VirtualDisplaySize(integer("width", 64..4096), integer("height", 64..4096), integer("dpi", 72..960)) }
            "init_main" -> {
                fields("width", "height", "dpi")
                VirtualDisplaySize(
                    integer("width", 64..4096),
                    integer("height", 64..4096),
                    if ("dpi" in a) integer("dpi", 72..960) else 420,
                )
            }
            "capture" -> {
                fields("preview")
                if ("preview" in a) integer("preview", 1..1)
            }
            "ping", "close" -> fields()
            "tap", "long_press" -> { fields("x", "y", "durationMs"); coordinate("x", "y"); if ("durationMs" in a) integer("durationMs", 1..10_000) }
            "swipe" -> { fields("x1", "y1", "x2", "y2", "durationMs"); coordinate("x1", "y1"); coordinate("x2", "y2"); integer("durationMs", 1..10_000) }
            "key" -> { fields("keyCode"); require(integer("keyCode", 0..300) in setOf(3, 4, 66, 187, 279)) }
            "input_text" -> {
                fields("text", "submit", "mode")
                val text = a.getValue("text").jsonPrimitive
                require(text.isString && text.content.toByteArray().size <= 65536 && '\u0000' !in text.content)
                Charsets.UTF_8.newEncoder().encode(java.nio.CharBuffer.wrap(text.content))
                require(a.getValue("mode").jsonPrimitive.content in setOf("replace", "append"))
                require(a.getValue("submit").jsonPrimitive.booleanOrNull != null)
            }
            "launch_app" -> { fields("component"); require(Regex("[A-Za-z][A-Za-z0-9_.]*/[A-Za-z.][A-Za-z0-9_.$]*").matches(a.getValue("component").jsonPrimitive.content)) }
            "move_to_main" -> {
                fields("packageName")
                a["packageName"]?.let { value ->
                    val p = value.jsonPrimitive
                    require(p.isString && p.content.length in 0..255 && '\u0000' !in p.content)
                }
            }
            else -> error("UNSUPPORTED_OPERATION")
        }
    }
}

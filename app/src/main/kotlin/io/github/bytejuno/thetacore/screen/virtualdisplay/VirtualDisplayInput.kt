package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.annotation.SuppressLint
import android.content.ClipData
import android.os.IBinder
import android.os.PersistableBundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import kotlinx.serialization.json.*

/** Omit --display when targeting Display 0 so main-screen launches match plain am start across ROMs. */
internal fun buildAmStartCommand(component: String, displayId: Int): List<String> =
    if (displayId > 0) listOf("/system/bin/am", "start", "-W", "--display", displayId.toString(), "-n", component)
    else listOf("/system/bin/am", "start", "-W", "-n", component)

/** AOSP 14+ moved static getInstance()/injectInputEvent onto InputManagerGlobal; 13 uses InputManager. */
internal fun resolveInputManagerTarget(
    loader: (String) -> Class<*> = { Class.forName(it) },
): Pair<Class<*>, Any> {
    for (name in listOf("android.hardware.input.InputManagerGlobal", "android.hardware.input.InputManager")) {
        val cls = runCatching { loader(name) }.getOrNull() ?: continue
        val instance = runCatching { cls.getMethod("getInstance").invoke(null) }.getOrNull() ?: continue
        return cls to instance
    }
    throw VirtualDisplayFailure("UNSUPPORTED_INPUT_SIGNATURE")
}

@SuppressLint("PrivateApi", "SoonBlockedPrivateApi")
internal class VirtualDisplayInput {
    private val inputTarget = resolveInputManagerTarget()
    private val type = inputTarget.first
    private val manager = inputTarget.second
    private val inject = type.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
    private val display = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    private val clipboard = VirtualDisplayClipboard(Class.forName("android.content.IClipboard"),
        Class.forName("android.content.IClipboard\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null,
            Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "clipboard")))

    private fun send(event: InputEvent, displayId: Int) {
        display.invoke(event, displayId)
        check(inject.invoke(manager, event, 2) == true)
    }
    private fun key(code: Int, displayId: Int, meta: Int = 0) {
        val now = SystemClock.uptimeMillis()
        send(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta, -1, 0, 0, InputDevice.SOURCE_KEYBOARD), displayId)
        send(KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0, meta, -1, 0, 0, InputDevice.SOURCE_KEYBOARD), displayId)
    }
    private fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, duration: Int, displayId: Int) {
        val down = SystemClock.uptimeMillis()
        fun motion(action: Int, x: Float, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            try { event.source = InputDevice.SOURCE_TOUCHSCREEN; send(event, displayId) } finally { event.recycle() }
        }
        motion(MotionEvent.ACTION_DOWN, x1.toFloat(), y1.toFloat())
        try {
            while (true) {
                val fraction = ((SystemClock.uptimeMillis() - down).toFloat() / duration).coerceAtMost(1f)
                if (fraction >= 1) break
                motion(MotionEvent.ACTION_MOVE, x1 + (x2 - x1) * fraction, y1 + (y2 - y1) * fraction)
                Thread.sleep(16)
            }
        } finally { motion(MotionEvent.ACTION_UP, x2.toFloat(), y2.toFloat()) }
    }
    fun execute(command: VirtualDisplayCommand, displayId: Int) {
        val a = command.args
        fun n(key: String, default: Int = 0) = a[key]?.jsonPrimitive?.int ?: default
        when (command.operation) {
            "tap" -> swipe(n("x"), n("y"), n("x"), n("y"), 1, displayId)
            "long_press" -> swipe(n("x"), n("y"), n("x"), n("y"), n("durationMs", 800), displayId)
            "swipe" -> swipe(n("x1"), n("y1"), n("x2"), n("y2"), n("durationMs"), displayId)
            "key" -> key(n("keyCode"), displayId)
            "input_text" -> executeVirtualDisplayText(a, clipboard::writeAndRead) { code, meta -> key(code, displayId, meta) }
            "launch_app" -> {
                val process = ProcessBuilder(buildAmStartCommand(a.getValue("component").jsonPrimitive.content, displayId))
                    .redirectErrorStream(true).start()
                // No user text in argv; bounded/discarded command output. Supervisor owns the child.
                process.inputStream.use { val b = ByteArray(4096); while (it.read(b) >= 0) Unit }
                check(process.waitFor() == 0)
            }
            else -> throw VirtualDisplayFailure("UNSUPPORTED_OPERATION")
        }
    }
}

/** Shared with tests so empty input exercises the actual clipboard/key sequence. */
internal fun executeVirtualDisplayText(args: JsonObject, clipboard: (ClipData) -> ClipData?, key: (Int, Int) -> Unit) {
    val text = args.getValue("text").jsonPrimitive.content
    val replace = args.getValue("mode").jsonPrimitive.content == "replace"
    if (text.isNotEmpty()) {
        val clip = ClipData.newPlainText("Theta", text).apply {
            description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        }
        val actual = clipboard(clip)
        check(actual?.itemCount == 1 && actual.getItemAt(0).text?.toString() == text)
    }
    if (replace) key(KeyEvent.KEYCODE_A, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)
    // Android does not promise that pasting an empty ClipData deletes the selection.
    if (text.isNotEmpty()) key(KeyEvent.KEYCODE_PASTE, 0)
    else if (replace) key(KeyEvent.KEYCODE_DEL, 0)
    if (args.getValue("submit").jsonPrimitive.boolean) key(KeyEvent.KEYCODE_ENTER, 0)
}

/** AOSP 13 has no attribution tag; 14–16 add attribution and device ID. Reject unknown ABIs. */
internal class VirtualDisplayClipboard(api: Class<*>, private val service: Any?) {
    private val tails = listOf(
        listOf(String::class.java, Int::class.javaPrimitiveType),
        listOf(String::class.java, String::class.java, Int::class.javaPrimitiveType),
        listOf(String::class.java, String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType),
    )
    private val set = api.methods.singleOrNull { it.name == "setPrimaryClip" &&
        it.returnType == Void.TYPE && it.parameterTypes.firstOrNull() == ClipData::class.java &&
        it.parameterTypes.drop(1) in tails }
        ?: throw VirtualDisplayFailure("UNSUPPORTED_CLIPBOARD_SIGNATURE")
    private val get = api.methods.singleOrNull { it.name == "getPrimaryClip" &&
        it.returnType == ClipData::class.java && it.parameterTypes.toList() == set.parameterTypes.drop(1) }
        ?: throw VirtualDisplayFailure("UNSUPPORTED_CLIPBOARD_SIGNATURE")

    fun writeAndRead(clip: ClipData): ClipData? {
        val tail = when (get.parameterCount) {
            2 -> arrayOf<Any?>("com.android.shell", 0)
            3 -> arrayOf<Any?>("com.android.shell", null, 0)
            else -> arrayOf<Any?>("com.android.shell", null, 0, 0)
        }
        set.invoke(service, clip, *tail)
        return get.invoke(service, *tail) as? ClipData
    }
}

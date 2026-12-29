package io.github.bytejuno.thetacore.screen.virtualdisplay

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import io.github.bytejuno.thetacore.screen.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class VirtualDisplayAndroidTest {
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun imageReaderPaddingAndMissingFinalPaddingPreserveRgbaPixels() {
        val width = 64; val height = 64
        for (stride in listOf(width * 4, width * 4 + 32)) {
            val bytes = java.nio.ByteBuffer.allocate((height - 1) * stride + width * 4)
            for (y in 0 until height) for (x in 0 until width) {
                val offset = y * stride + x * 4
                bytes.put(offset, x.toByte()); bytes.put(offset + 1, y.toByte()); bytes.put(offset + 2, 127); bytes.put(offset + 3, 255.toByte())
            }
            val bitmap = copyVirtualDisplayFrame(bytes, width, height, stride, 4)
            try {
                assertEquals(android.graphics.Color.argb(255, 63, 63, 127), bitmap.getPixel(63, 63))
                assertEquals(android.graphics.Color.argb(255, 10, 20, 127), bitmap.getPixel(10, 20))
            } finally { bitmap.recycle() }
            bytes.limit(bytes.limit() - 1)
            assertThrows(IllegalArgumentException::class.java) { copyVirtualDisplayFrame(bytes, width, height, stride, 4) }
        }
    }

    @Test fun secondaryTreeExcludesMainAndOtherDisplaysAndPasswordText() = runBlocking {
        val controller = Robolectric.buildService(ThetaAccessibilityService::class.java).create()
        fun window(id: Int, name: String, password: Boolean): AccessibilityWindowInfo {
            val node = AccessibilityNodeInfo.obtain().apply {
                packageName = name; text = "private-$name"; isPassword = password
                className = "android.widget.EditText"; isVisibleToUser = true; isEditable = true
                setBoundsInScreen(Rect(10, 10, 200, 80))
            }
            return AccessibilityWindowInfo.obtain().also { shadowOf(it).setDisplayId(id); shadowOf(it).setRoot(node) }
        }
        try {
            val service = controller.get()
            shadowOf(service).setWindowsOnDisplay(0, listOf(window(0, "main.app", false)))
            shadowOf(service).setWindowsOnDisplay(7, listOf(window(7, "secondary.app", true), window(0, "wrong.app", false)))
            shadowOf(service).setWindowsOnDisplay(8, listOf(window(8, "other.app", false)))
            val tree = service.collectCompactTree(displayId = 7)!!
            assertEquals("secondary.app", tree.packageName)
            assertFalse(tree.json.toString().contains("private"))
            assertFalse(tree.json.toString().contains("main.app")); assertFalse(tree.json.toString().contains("wrong.app"))
            assertEquals(1, tree.kept.size)
            // Robolectric retains window instances instead of returning Binder copies. Clear
            // consumed fixture objects before the second independent service read.
            listOf(0, 7, 8).forEach { shadowOf(service).setWindowsOnDisplay(it, emptyList()) }
            assertNull(service.collectCompactTree(displayId = 12))
        } finally { controller.destroy() }
    }
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun capturedBlackFrameReportsProtectedDisplayAndPublishesBoundedPreview() = runBlocking {
        val bitmap = Bitmap.createBitmap(540, 1200, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.BLACK)
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 75, it) }.toByteArray()
        bitmap.recycle()
        val transport = object : VirtualDisplayTransport, VirtualDisplayConnection {
            override val ready = true
            override suspend fun open() = this
            override suspend fun exchange(command: VirtualDisplayCommand, size: VirtualDisplaySize?) = buildJsonObject {
                put("ok", true)
                if (command.operation == "create") put("displayId", 7) else {
                    put("jpeg", Base64.getEncoder().encodeToString(jpeg)); put("width", 1080); put("height", 2400); put("protectedDisplay", true)
                }
            }
            override fun requestStop() = Unit
            override suspend fun close() = Unit
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val session = VirtualDisplaySession(transport, scope = scope)
        var frame: CaptureFrame? = null
        session.onFrame = { frame = it }
        try {
            val route = VirtualDisplayRoute({ true }, session, { _, _ -> null }, { null })
            val result = route.execute(ScreenAction("screen_capture", buildJsonObject {}), null)!!
            assertTrue(result.structured!!.jsonObject.getValue("protectedDisplay").jsonPrimitive.boolean)
            assertTrue(result.text.contains("manually")); assertTrue(frame!!.isLikelyProtectedBlackFrame)
            assertTrue(frame!!.jpeg.size <= SCREEN_IMAGE_BYTES)
            assertTrue(result.structured!!.jsonObject.getValue("height").jsonPrimitive.int <= SCREEN_IMAGE_EDGE)
            val zoom = route.execute(ScreenAction("screen_zoom", buildJsonObject {
                put("x1", 0); put("y1", 0); put("x2", 539); put("y2", 1199); put("coordinateSpace", "screen")
            }), null)!!
            assertEquals("[0,0,539,1199]", zoom.structured!!.jsonObject.getValue("regionBounds").toString())
            assertEquals(599, zoom.structured!!.jsonObject.getValue("height").jsonPrimitive.int)
        } finally { session.stop(); scope.cancel() }
    }
}

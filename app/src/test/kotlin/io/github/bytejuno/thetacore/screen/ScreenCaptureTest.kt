package io.github.bytejuno.thetacore.screen

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.bytejuno.thetacore.sdk.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenCaptureTest {
    private fun rawScreencapFrame(width: Int, height: Int, headerBytes: Int, format: Int = 1, r: Int = 0x13, g: Int = 0x7c, b: Int = 0x9a): ByteArray {
        val out = java.nio.ByteBuffer.allocate(headerBytes + width * height * 4)
            .order(java.nio.ByteOrder.LITTLE_ENDIAN)
        out.putInt(width)
        out.putInt(height)
        out.putInt(format)
        if (headerBytes == 16) out.putInt(0)
        repeat(width * height) {
            out.put(r.toByte()); out.put(g.toByte()); out.put(b.toByte()); out.put(0xFF.toByte())
        }
        return out.array()
    }

    @Test fun rootCaptureDecodesRawRgbaFramesFastAndFallsBackToPngForExoticFormat() = kotlinx.coroutines.runBlocking {
        org.junit.Assume.assumeFalse("Native bitmap encoding requires Linux", System.getProperty("os.name").startsWith("Windows"))
        val context = org.robolectric.RuntimeEnvironment.getApplication() as android.content.Context
        // 1) Raw RGBA frames (16-byte API 31+ header & 12-byte legacy header) decode directly without `screencap -p`.
        for ((dims, headerBytes) in listOf((48 to 64) to 16, (1440 to 2400) to 12)) {
            val (width, height) = dims
            val raw = rawScreencapFrame(width, height, headerBytes)
            val commands = mutableListOf<String>()
            val backend = RootScreenBackend(context, io.github.bytejuno.thetacore.root.RootBridge(
                io.github.bytejuno.thetacore.root.RootBackend { command ->
                    commands += command
                    java.io.File(context.noBackupFilesDir, "screen-calls").listFiles()!!.single().resolve("data").writeBytes(raw)
                    object : io.github.bytejuno.thetacore.root.RootProcess {
                        override val exitCode = 0
                        override val rootConfirmed = true
                        override val commandStarted = true
                        override val actualExit = true
                        override val outcome = io.github.bytejuno.thetacore.root.RootOutcome.COMPLETED
                        override val outputTruncated = false
                        override fun requestStop() = Unit
                        override fun output() = "" to ""
                        override fun close() = Unit
                    }
                }), authorized = { true })
            val reply = backend.execute(ScreenAction("screen_capture", buildJsonObject {}))
            assertFalse(reply.unavailableBeforeStart); assertFalse(reply.result.isError)
            assertEquals(1, commands.size)
            assertTrue(commands.single().contains("screencap >"))
            assertFalse(commands.single().contains("screencap -p"))
            val media = reply.result.content.single() as ToolContent.Media
            assertTrue(media.bytes.size <= SCREEN_IMAGE_BYTES)
            val decoded = requireNotNull(BitmapFactory.decodeByteArray(media.bytes, 0, media.bytes.size))
            try {
                val expected = screenImageSize(width, height)
                assertEquals(expected.first, decoded.width); assertEquals(expected.second, decoded.height)
                assertEquals(width, reply.result.structured!!.jsonObject["originalWidth"]!!.jsonPrimitive.int)
                assertEquals(height, reply.result.structured!!.jsonObject["originalHeight"]!!.jsonPrimitive.int)
            } finally { decoded.recycle() }
            assertTrue(java.io.File(context.noBackupFilesDir, "screen-calls").listFiles()!!.isEmpty())
        }

        // 2) Exotic raw format falls back cleanly once to `screencap -p` PNG and downsamples large PNGs.
        val bitmap = Bitmap.createBitmap(3600, 4800, Bitmap.Config.ARGB_8888)
        val png = try {
            bitmap.eraseColor(0xff137c9a.toInt())
            java.io.ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        } finally { bitmap.recycle() }
        val fallbackCommands = mutableListOf<String>()
        val fallbackBackend = RootScreenBackend(context, io.github.bytejuno.thetacore.root.RootBridge(
            io.github.bytejuno.thetacore.root.RootBackend { command ->
                fallbackCommands += command
                val target = java.io.File(context.noBackupFilesDir, "screen-calls").listFiles()!!.single().resolve("data")
                if (command.contains("screencap -p")) target.writeBytes(png)
                else target.writeBytes(rawScreencapFrame(32, 32, 16, format = 99)) // Unsupported pixel format
                object : io.github.bytejuno.thetacore.root.RootProcess {
                    override val exitCode = 0
                    override val rootConfirmed = true
                    override val commandStarted = true
                    override val actualExit = true
                    override val outcome = io.github.bytejuno.thetacore.root.RootOutcome.COMPLETED
                    override val outputTruncated = false
                    override fun requestStop() = Unit
                    override fun output() = "" to ""
                    override fun close() = Unit
                }
            }), authorized = { true })
        val fallbackReply = fallbackBackend.execute(ScreenAction("screen_capture", buildJsonObject {}))
        assertFalse(fallbackReply.result.isError)
        assertEquals(2, fallbackCommands.size)
        assertTrue(fallbackCommands[1].contains("screencap -p"))
        val media = fallbackReply.result.content.single() as ToolContent.Media
        val decoded = requireNotNull(BitmapFactory.decodeByteArray(media.bytes, 0, media.bytes.size))
        try {
            val expected = screenImageSize(3600, 4800)
            assertEquals(expected.first, decoded.width); assertEquals(expected.second, decoded.height)
            assertEquals(3600, fallbackReply.result.structured!!.jsonObject["originalWidth"]!!.jsonPrimitive.int)
            assertEquals(4800, fallbackReply.result.structured!!.jsonObject["originalHeight"]!!.jsonPrimitive.int)
        } finally { decoded.recycle() }
    }

    @Test fun captureScalesAndReturnsRealEncodedBoundedImageWithOriginalCoordinates() {
        org.junit.Assume.assumeFalse("Robolectric native graphics is unavailable on Windows; Linux reviewer runs this test",
            System.getProperty("os.name").orEmpty().startsWith("Windows"))
        val bitmap = Bitmap.createBitmap(2400, 3600, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(0xff137c9a.toInt())
            val result = encodeScreenCapture(bitmap)
            val media = result.content.single() as ToolContent.Media
            assertEquals(ToolEffect.NONE, result.effect); assertEquals("image/jpeg", media.mimeType)
            assertTrue(media.bytes.size <= SCREEN_IMAGE_BYTES)
            val decoded = BitmapFactory.decodeByteArray(media.bytes, 0, media.bytes.size)
            try {
                assertEquals(SCREEN_IMAGE_EDGE, decoded.height); assertTrue(decoded.width <= SCREEN_IMAGE_EDGE)
                assertEquals(3600, result.structured!!.jsonObject["originalHeight"]!!.jsonPrimitive.int)
            } finally { decoded.recycle() }
        } finally { bitmap.recycle() }
        assertThrows(IllegalArgumentException::class.java) { decodeScreenCapture(byteArrayOf(1, 2, 3)) }
    }

    @Test fun flagSecureDetectorFlagsBlackContentWithStatusBarWithoutFalsePositivesOnDarkMode() {
        val w = 734
        val h = 1600
        // Simulated FLAG_SECURE blackout: white status bar (top 5%) & gesture bar (bottom 3%), pure black middle.
        assertTrue(isLikelyFlagSecureBlack(w, h) { _, y ->
            if (y < 80 || y > 1550) 0xffffffff.toInt() else 0xff000000.toInt()
        })
        // Dark-mode app: #141414 background (RGB 20,20,20) with white text bands -> must NOT flag as FLAG_SECURE.
        assertFalse(isLikelyFlagSecureBlack(w, h) { _, y ->
            if (y % 40 < 4) 0xffeeeeee.toInt() else 0xff141414.toInt()
        })
        // Pure OLED black background with bright white text lines (~5% bright pixels) -> must NOT flag as FLAG_SECURE.
        assertFalse(isLikelyFlagSecureBlack(w, h) { _, y ->
            if (y % 20 == 0) 0xffffffff.toInt() else 0xff000000.toInt()
        })
        // Normal colorful screen -> must NOT flag.
        assertFalse(isLikelyFlagSecureBlack(w, h) { _, _ -> 0xfff5f5f5.toInt() })
    }
}

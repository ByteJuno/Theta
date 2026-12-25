package io.github.bytejuno.thetacore.plugin

import android.app.Application
import android.graphics.Bitmap
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.market.MarketPluginType
import io.github.bytejuno.thetacore.ui.plugins.PluginIconSpec
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PluginIconTest {
    @get:Rule val temp = TemporaryFolder()

    private fun image(size: Int, format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG): ByteArray {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).compress(format, 100, out)
        return out.toByteArray()
    }

    @Test fun dedicatedAndCategoryFallbacks() {
        val types = MarketPluginType.entries.map { PluginIconSpec("test.demo", it).fallback }
        assertEquals(4, types.toSet().size)
        val hapi = PluginIconSpec("io.github.bytejuno.theta.plugin.hapi", MarketPluginType.CODE)
        assertEquals(R.drawable.ic_theta_hapi, hapi.fallback)
        assertFalse(hapi.fallback in types)
    }

    @Test fun boundsAndFormats() {
        assertNull(decodePluginIcon(byteArrayOf(1, 2)))
        assertNull(decodePluginIcon(image(513)))
        assertNull(decodePluginIcon(image(32, Bitmap.CompressFormat.JPEG)))
        assertEquals(128, decodePluginIcon(image(512))!!.width)
        assertEquals(32, decodePluginIcon(image(32, Bitmap.CompressFormat.WEBP_LOSSLESS))!!.width)
    }

    @Test fun fixedPathsAndInvalidPreviewFallback() {
        val root = temp.root
        val dir = temp.newFolder("plugins", "test.id", "1")
        for (apk in listOf(true, false)) {
            val file = dir.resolve(if (apk) "plugin.apk" else "plugin.zip")
            ZipOutputStream(file.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry("icon.png"))
                zip.write(image(32))
                zip.putNextEntry(ZipEntry("assets/icon.png"))
                zip.write(ByteArray(65537))
                zip.putNextEntry(ZipEntry("assets/icon.webp"))
                zip.write(image(48, Bitmap.CompressFormat.WEBP_LOSSLESS))
            }
            assertEquals(if (apk) 48 else 32, loadPluginIcon(root, "test.id", 1, apk, null)!!.width)
            assertNull(loadPluginIcon(root, "test.id", 2, apk, null))
        }
        val encoded = Base64.getEncoder().encodeToString(image(64))
        assertEquals(64, loadPluginIcon(root, "test.id", null, false, encoded)!!.width)
        assertNull(loadPluginIcon(root, "test.id", null, false, "!!"))
        assertNull(loadPluginIcon(root, "test.id", null, false, "A".repeat(16385)))
    }
}

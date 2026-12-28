package io.github.bytejuno.thetacore.plugin

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.Composable
import androidx.test.core.app.ApplicationProvider
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.market.MarketPluginType
import io.github.bytejuno.thetacore.sdk.SettingsPage
import io.github.bytejuno.thetacore.settings.collectHostPluginSettingsPages
import io.github.bytejuno.thetacore.ui.plugins.PluginIconSpec
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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

    private fun image(
        size: Int,
        format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
        color: Int = Color.TRANSPARENT,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }.compress(format, 100, out)
        return out.toByteArray()
    }

    @Test fun dedicatedAndCategoryFallbacks() {
        val types = MarketPluginType.entries.map { PluginIconSpec("test.demo", it).fallback }
        assertEquals(4, types.toSet().size)
        val dedicated = mapOf(
            "io.github.bytejuno.theta.plugin.coloros" to R.drawable.ic_theta_coloros,
            "io.github.bytejuno.theta.plugin.coloroswakeup" to R.drawable.ic_theta_wakeup,
            "io.github.bytejuno.theta.plugin.hapi" to R.drawable.ic_theta_hapi,
            "io.github.bytejuno.theta.plugin.magpie" to R.drawable.ic_theta_magpie,
            "io.github.bytejuno.theta.plugin.pcbridge" to R.drawable.ic_theta_pcbridge,
            "io.github.bytejuno.themes.official" to R.drawable.ic_theta_themes,
        )
        dedicated.forEach { (id, expected) ->
            val fallback = PluginIconSpec(id, MarketPluginType.CODE).fallback
            assertEquals("Unexpected fallback for $id", expected, fallback)
            assertFalse("Dedicated icon for $id must not reuse generic category icon", fallback in types)
        }
    }

    @Test fun boundsAndFormats() {
        assertNull(decodePluginIcon(byteArrayOf(1, 2)))
        assertNull(decodePluginIcon(image(513)))
        assertNull(decodePluginIcon(image(32, Bitmap.CompressFormat.JPEG)))
        assertEquals(128, decodePluginIcon(image(512))!!.width)
        assertEquals(32, decodePluginIcon(image(32, Bitmap.CompressFormat.WEBP_LOSSLESS))!!.width)
    }

    @Test fun fixedPathsArchivePrecedenceAndPreviewFallback() {
        val root = temp.root
        val dir = temp.newFolder("plugins", "test.id", "1")
        val preview64 = Base64.getEncoder().encodeToString(image(64))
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
            val expected = if (apk) 48 else 32
            assertEquals(expected, loadPluginIcon(root, "test.id", 1, apk, null)!!.width)
            // Bundled archive icon takes precedence over market preview.
            assertEquals(expected, loadPluginIcon(root, "test.id", 1, apk, preview64)!!.width)
            // Missing archive falls back to market preview.
            assertNull(loadPluginIcon(root, "test.id", 2, apk, null))
            assertEquals(64, loadPluginIcon(root, "test.id", 2, apk, preview64)!!.width)
        }
        // Archive present without icon entry falls back to preview.
        val noIconDir = temp.newFolder("plugins", "test.noicon", "1")
        val noIconApk = noIconDir.resolve("plugin.apk")
        ZipOutputStream(noIconApk.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("assets/theta-plugin.json"))
            zip.write("{}".toByteArray())
        }
        assertNull(loadPluginIcon(root, "test.noicon", 1, true, null))
        assertEquals(64, loadPluginIcon(root, "test.noicon", 1, true, preview64)!!.width)
        assertNull(loadPluginIcon(root, "test.id", null, false, "!!"))
        assertNull(loadPluginIcon(root, "test.id", null, false, "A".repeat(16385)))
    }

    @Test fun darkMonochromeDetection() {
        val blackOnTransparent = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            setPixel(8, 8, Color.BLACK)
        }
        assertTrue(isDarkMonochromeIcon(blackOnTransparent))

        val coralOnTransparent = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            setPixel(8, 8, Color.rgb(0xF2, 0x55, 0x62))
        }
        assertFalse(isDarkMonochromeIcon(coralOnTransparent))

        val whiteDiscWithBlackText = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.TRANSPARENT)
            setPixel(7, 7, Color.WHITE)
            setPixel(8, 8, Color.BLACK)
        }
        assertFalse(isDarkMonochromeIcon(whiteDiscWithBlackText))
    }

    @Test fun hostSettingsPagesCarryMarketIconPreview() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val scope = CoroutineScope(SupervisorJob())
        try {
            val dataDir = temp.newFolder("plugin-data")
            val pluginId = "io.github.bytejuno.theta.plugin.magpie"
            val context = HostPluginContext(
                pluginId,
                app,
                dataDir,
                scope,
                PluginExecutionBudget(),
                PluginSettingsStorage(dataDir, androidPluginSettingsCipher(pluginId)),
                onFault = {},
            )
            context.register(object : SettingsPage {
                override val id = "settings"
                override val title = "Magpie"
                @Composable override fun Content() = Unit
            })
            context.activateExtensions()
            val managed = ManagedPlugin(
                PluginManifest(pluginId, "Magpie 网关", "0.2.1", 3, 2, "test.Entry"),
                PluginState(),
            ).apply {
                runtime = PluginRuntime(context, 3).apply { active = true }
            }
            val items = collectHostPluginSettingsPages(
                plugins = listOf(managed),
                inSafeMode = false,
                marketIcons = mapOf(pluginId to "ZmFrZQ=="),
            )
            assertEquals(1, items.size)
            assertEquals("ZmFrZQ==", items[0].iconSpec?.preview)
            assertEquals(R.drawable.ic_theta_magpie, items[0].iconSpec?.fallback)
        } finally {
            scope.cancel()
        }
    }
}

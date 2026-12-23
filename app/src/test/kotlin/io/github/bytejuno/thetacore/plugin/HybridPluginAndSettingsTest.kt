package io.github.bytejuno.thetacore.plugin

import android.app.Application
import androidx.compose.runtime.Composable
import io.github.bytejuno.thetacore.sdk.SettingsPage
import io.github.bytejuno.thetacore.settings.collectHostPluginSettingsPages
import io.github.bytejuno.thetacore.settings.filterHostPluginSettingsPages
import io.github.bytejuno.thetacore.workspace.WorkspaceFileOperations
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class HybridPluginAndSettingsTest {

    private fun createApk(target: File, withHook: Boolean) {
        ZipOutputStream(FileOutputStream(target)).use { zip ->
            zip.putNextEntry(ZipEntry("assets/theta-plugin.json"))
            zip.write(
                """{"schema":1,"id":"local.theta.power","name":"Theta Power","version":"2.0.2","versionCode":4,"apiLevel":2,"entry":"local.theta.power.Entry"}"""
                    .toByteArray(),
            )
            zip.closeEntry()
            if (withHook) {
                zip.putNextEntry(ZipEntry("assets/theta-hook.json"))
                zip.write(
                    """{"schema":1,"id":"local.theta.power","version":4,"target":"system","entry":"local.theta.power.HookEntry"}"""
                        .toByteArray(),
                )
                zip.closeEntry()
            }
        }
    }

    @Test
    fun readEmbeddedHookDetectsHybridApkAndReturnsNullForPureCodeApk() {
        val dir = Files.createTempDirectory("hybrid-apk-test").toFile()
        try {
            val hybrid = File(dir, "hybrid.apk")
            val pure = File(dir, "pure.apk")
            createApk(hybrid, withHook = true)
            createApk(pure, withHook = false)

            val descriptor = readEmbeddedHook(hybrid)
            assertNotNull(descriptor)
            assertEquals("local.theta.power", descriptor!!.id)
            assertEquals(4L, descriptor.version)
            assertEquals("system", descriptor.target)
            assertEquals("local.theta.power.HookEntry", descriptor.entry)

            assertNull(readEmbeddedHook(pure))
            assertNull(readEmbeddedHook(File(dir, "missing.apk")))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun hostSettingsPageFilteringAndSafeModeRespectSettingsPageFlags() {
        val shownPage = object : SettingsPage {
            override val id = "power"
            override val title = "电源键唤醒"
            override val summary = "配置长按电源键唤出 Theta"
            override val showInHostSettings = true
            @Composable override fun Content() = Unit
        }
        val hiddenPage = object : SettingsPage {
            override val id = "hidden"
            override val title = "隐藏页面"
            override val showInHostSettings = false
            @Composable override fun Content() = Unit
        }
        val items = listOf(
            io.github.bytejuno.thetacore.settings.HostPluginSettingsItem("local.theta.power", "Theta Power", shownPage),
            io.github.bytejuno.thetacore.settings.HostPluginSettingsItem("local.theta.power", "Theta Power", hiddenPage),
        )
        assertEquals(2, filterHostPluginSettingsPages(items, "").size)
        assertEquals(listOf(items[0]), filterHostPluginSettingsPages(items, "电源键"))
        assertEquals(listOf(items[0]), filterHostPluginSettingsPages(items, "长按"))
        assertTrue(filterHostPluginSettingsPages(items, "不存在").isEmpty())

        // Safe mode always returns empty list even if plugins are present.
        assertTrue(collectHostPluginSettingsPages(emptyList(), inSafeMode = false).isEmpty())
        assertTrue(collectHostPluginSettingsPages(emptyList(), inSafeMode = true).isEmpty())
    }

    @Test
    fun workspacePermissionDeniedHintOnlyTriggersForWorkspaceEacces() {
        val dir = Files.createTempDirectory("ws-hint-test").toFile()
        try {
            val ops = WorkspaceFileOperations({ dir })
            val method = WorkspaceFileOperations::class.java.getDeclaredMethod(
                "withRootOwnershipHint",
                File::class.java,
                IOException::class.java,
            )
            method.isAccessible = true
            val inside = File(dir, "powerapk/Power.java")
            val wrapped = method.invoke(ops, inside, IOException("open failed: EACCES (Permission denied)")) as IOException
            assertTrue(wrapped.message!!.contains("chown"))
            assertTrue(wrapped.message!!.contains("Root"))

            val unrelated = method.invoke(ops, inside, IOException("No space left on device")) as IOException
            assertEquals("No space left on device", unrelated.message)
        } finally {
            dir.deleteRecursively()
        }
    }
}

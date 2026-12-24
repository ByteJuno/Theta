package io.github.bytejuno.thetacore.plugin

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class SmartPluginImportTest {
    private fun writeZip(entries: Map<String, String>): File {
        val file = File.createTempFile("smart-import-", ".zip")
        file.deleteOnExit()
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return file
    }

    @Test fun detectsCodeHybridHookDataScriptZipAndLocalScripts() {
        val dex = writeZip(mapOf("assets/theta-plugin.json" to """{"entry":"a.Plugin"}"""))
        assertEquals(DetectedPluginKind.CODE, detectPluginKind(dex, "plugin.apk"))

        val hybrid = writeZip(
            mapOf(
                "assets/theta-plugin.json" to """{"entry":"a.SettingsPlugin"}""",
                "assets/theta-hook.json" to """{"entry":"a.WakeupHook"}""",
            ),
        )
        assertEquals(DetectedPluginKind.CODE, detectPluginKind(hybrid, "hybrid.apk"))

        val sameEntryHook = writeZip(
            mapOf(
                "assets/theta-plugin.json" to """{"entry":"a.SameHook"}""",
                "assets/theta-hook.json" to """{"entry":"a.SameHook"}""",
            ),
        )
        assertEquals(DetectedPluginKind.HOOK_ONLY, detectPluginKind(sameEntryHook, "fixture.apk"))

        val hookOnly = writeZip(mapOf("assets/theta-hook.json" to """{"entry":"a.OnlyHook"}"""))
        assertEquals(DetectedPluginKind.HOOK_ONLY, detectPluginKind(hookOnly, "hook.apk"))

        val dataZip = writeZip(mapOf("theta-plugin.json" to """{"type":"data"}"""))
        assertEquals(DetectedPluginKind.DATA, detectPluginKind(dataZip, "theme.zip"))

        val scriptZip = writeZip(mapOf("theta-plugin.json" to """{"type":"script"}"""))
        assertEquals(DetectedPluginKind.SCRIPT_ZIP, detectPluginKind(scriptZip, "tool.zip"))

        val pyFile = File.createTempFile("hello", ".py").apply {
            deleteOnExit()
            writeText("print('hi')\n")
        }
        assertEquals(DetectedPluginKind.SCRIPT_FILE, detectPluginKind(pyFile, "fetch-weather.py"))

        val junk = File.createTempFile("junk", ".bin").apply {
            deleteOnExit()
            writeText("not a plugin")
        }
        assertThrows(PluginPackageException::class.java) { detectPluginKind(junk, "junk.bin") }

        assertEquals("fetch_weather", sanitizeScriptToolName("fetch weather.py"))
        assertEquals("s_123-tool", sanitizeScriptToolName("123-tool.sh"))
    }
}

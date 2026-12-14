package io.github.bytejuno.thetacore.workspace

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceBrowserTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun importsAreNonDestructiveAndNestedExportIsByteExact() = runBlocking {
        val root = temp.newFolder()
        val browser = WorkspaceBrowser(root)
        browser.createFolder("", "笔记")
        browser.copyIn("", "a.txt", "first".byteInputStream())
        val payload = ByteArray(163840) { it.toByte() }
        browser.copyIn("笔记", "demo.bin", payload.inputStream())
        assertEquals("a (1).txt", browser.copyIn("", "a.txt", "second".byteInputStream()))
        assertEquals("first", browser.preview("a.txt").text)
        assertEquals("second", browser.preview("a (1).txt").text)
        assertEquals("笔记", browser.entries("").first().name)
        val file = browser.entries("笔记").single()
        assertEquals(payload.size.toLong(), file.size)
        assertNull(browser.preview(file.path).text)
        val saved = ByteArrayOutputStream()
        browser.copyOut(file.path) { saved }
        assertArrayEquals(payload, saved.toByteArray())
    }

    @Test fun previewHandlesPartialMultibyteCharactersAndInvalidInput() {
        val root = temp.newFolder()
        val browser = WorkspaceBrowser(root)
        val prefix = "a".repeat(FILE_PREVIEW_BYTES - 1)
        root.resolve("preview").writeText(prefix + "字")
        assertEquals(FilePreview(prefix, true), browser.preview("preview"))
        root.resolve("preview").writeBytes(byteArrayOf(-1))
        assertNull(browser.preview("preview").text)
        root.resolve("preview").writeText("")
        assertEquals("", browser.preview("preview").text)
    }

    @Test fun rejectsInvalidNamesAndCleansUpInterruptedImports() = runBlocking {
        val root = temp.newFolder()
        val browser = WorkspaceBrowser(root)
        for (name in listOf("", "..", "../other", "sub/file", "sub\\file", "/outside", "a\nb")) {
            assertTrue(runCatching { browser.copyIn("", name, byteArrayOf().inputStream()) }.isFailure)
            assertThrows(IllegalArgumentException::class.java) { browser.createFolder("", name) }
        }
        val broken = object : InputStream() { override fun read(): Int = throw IOException() }
        assertTrue(runCatching { browser.copyIn("", "unfinished", broken) }.isFailure)
        assertTrue(browser.entries("").isEmpty())
        assertThrows(IllegalArgumentException::class.java) { browser.preview("../outside") }
        Unit
    }

    @Test fun linkOutsideWorkspaceIsNotListedOrFollowed() = runBlocking {
        val root = temp.newFolder()
        val outside = temp.newFolder()
        outside.resolve("note").writeText("outside")
        val linked = runCatching { Files.createSymbolicLink(root.resolve("link").toPath(), outside.toPath()) }
        org.junit.Assume.assumeTrue(linked.isSuccess)
        val browser = WorkspaceBrowser(root)
        assertTrue(browser.entries("").isEmpty())
        assertThrows(IllegalArgumentException::class.java) { browser.preview("link/note") }
        assertTrue(runCatching { browser.copyIn("link", "new", "data".byteInputStream()) }.isFailure)
        assertFalse(outside.resolve("new").exists())
    }
}

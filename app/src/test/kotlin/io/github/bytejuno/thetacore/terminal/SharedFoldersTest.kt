package io.github.bytejuno.thetacore.terminal

import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.sdk.terminalExecRequest
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharedFoldersTest {
    @get:Rule val temp = TemporaryFolder()
    private val workspace by lazy { temp.newFolder("Workspace").canonicalFile }
    private val storage by lazy { temp.newFolder("Storage").canonicalFile }
    private val file get() = temp.root.resolve("folders.json")
    private val store get() = SharedFolders(file, { workspace }, { listOf(storage) })
    private val linux get() = terminalExecRequest("pwd") { mode = TerminalMode.LINUX }

    @Test fun directorySurvivesRenameDisableAndRemoveAndOldEditorsCannotOverwrite() {
        val dir = storage.resolve("notes and docs").apply { mkdir() }
        val original = SharedFolder("笔记", dir.path)
        val renamed = original.copy(name = "read.me-1", enabled = false)
        val draft = dir.resolve("draft").apply { writeText("original") }
        store.update(null, original)
        assertEquals("notes_and_docs", suggestedFolderName(dir.path))
        assertEquals(listOf(original), store.read())
        store.update(original, renamed)
        assertEquals(FolderIssue.CHANGED, assertThrows(FolderException::class.java) { store.update(original, null) }.issue)
        assertEquals(renamed, store.read().single())
        assertTrue(store.prepare(linux, null, null).mounts.isEmpty())
        assertThrows(FolderException::class.java) { store.prepare(linux, dir, renamed) }
        assertEquals(dir.path, store.prepare(terminalExecRequest("pwd"), dir, renamed).workingDirectory)
        store.update(renamed, null)
        assertTrue(store.read().isEmpty())
        assertEquals("original", draft.readText())
    }

    @Test fun invalidAliasesReservedRootsDuplicateLocationsAndTraversalAreRejected() {
        val good = SharedFolder("Notes", storage.resolve("notes").apply { mkdir() }.path)
        for (name in listOf("", "..", ".", "../../a", "a/b", "a:b", "a'", "a ", "x".repeat(49))) {
            assertEquals(FolderIssue.NAME, assertThrows(FolderException::class.java) {
                store.update(null, good.copy(name = name))
            }.issue)
        }
        for (root in listOf(storage, workspace, temp.root, temp.newFolder("private"),
            storage.resolve("Android/data/test").apply { mkdirs() }, storage.resolve("notes/../notes"))) {
            assertFalse(store.available(good.copy(path = root.path)))
        }
        store.update(null, good)
        for (other in listOf(good.copy(name = "other"), SharedFolder("notes", workspace.resolve("other").apply { mkdir() }.path))) {
            assertEquals(FolderIssue.DUPLICATE, assertThrows(FolderException::class.java) { store.update(null, other) }.issue)
        }
        assertEquals(listOf(good), store.read())
    }

    @Test fun rerunPinsTheOriginalMountSetAndRejectsLostOrRedirectedSources() {
        val parent = storage.resolve("Project").apply { mkdir() }
        val nested = parent.resolve("docs").apply { mkdir() }
        val first = SharedFolder("A", parent.path)
        val second = SharedFolder("B", nested.path)
        store.update(null, first)
        val started = store.prepare(linux, nested, null)
        store.update(null, second)
        assertEquals("/shared/A/docs", sharedLinuxDirectory(nested, store.prepare(linux, nested, null, started.mounts).mounts))
        assertEquals("/shared/B", sharedLinuxDirectory(nested, store.prepare(linux, nested, null).mounts))
        assertNull(sharedLinuxDirectory(storage.resolve("ProjectX"), started.mounts))
        assertTrue(nested.delete())
        assertEquals(setOf(second), store.snapshot().missing)
        assertThrows(FolderException::class.java) { store.prepare(linux, null, null) }
        store.update(second, second.copy(enabled = false))
        assertTrue(!nested.exists())
        store.update(first, null)
        assertThrows(FolderException::class.java) { store.prepare(linux, null, null, started.mounts) }
        assertThrows(FolderException::class.java) { store.prepare(terminalExecRequest("pwd"), parent, first) }
    }

    @Test fun replacedLinkIsNeverUsedOrRemoved() {
        val dir = storage.resolve("directory").apply { mkdir() }
        val folder = SharedFolder("data", dir.path)
        store.update(null, folder)
        assertTrue(dir.delete())
        val target = temp.newFolder("private")
        assumeTrue(runCatching { Files.createSymbolicLink(dir.toPath(), target.toPath()) }.isSuccess)
        assertThrows(FolderException::class.java) { store.prepare(linux, dir, folder) }
        assertThrows(FolderException::class.java) { store.prepare(terminalExecRequest("pwd"), dir, folder) }
        store.update(folder, null)
        assertTrue(Files.isSymbolicLink(dir.toPath()))
        assertTrue(target.isDirectory)
        val child = target.resolve("files").apply { mkdir() }
        assertTrue(child.isDirectory)
        assertFalse(store.available(folder.copy(path = dir.resolve("files").path)))
    }

    @Test fun corruptConfigIsPreservedAndDoesNotBlockOrdinaryLocalShell() {
        file.writeText("incomplete")
        assertThrows(Exception::class.java) { store.update(null, SharedFolder("test", workspace.path)) }
        assertEquals("incomplete", file.readText())
        assertTrue(store.prepare(terminalExecRequest("pwd"), null, null).mounts.isEmpty())
    }
}

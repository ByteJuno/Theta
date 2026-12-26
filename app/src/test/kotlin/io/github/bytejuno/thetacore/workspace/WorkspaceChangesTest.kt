package io.github.bytejuno.thetacore.workspace

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceChangesTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun recordsOnlySuccessfulChangesAndUsesSnapshotsNotCurrentContent() = runBlocking {
        val root = temp.newFolder().canonicalFile
        val ops = WorkspaceFileOperations({ root })
        ops.writeFile("./test", "a\nb\n")
        ops.writeFile("test", "c\n", append = true)
        ops.writeFile("test", "a\nchanged\nc\n")
        ops.writeFile("test", "a\nchanged\nc\n")
        assertTrue(runCatching { ops.editFile("test", "missing", "x") }.isFailure)
        root.resolve("test").writeText("external")
        val entries = ops.changes.history.value
        assertEquals(listOf(FileAction.WRITE, FileAction.APPEND, FileAction.CREATE), entries.map { it.action })
        assertEquals(listOf(DiffRow(2, null, "b"), DiffRow(null, 2, "changed")), entries[0].diff()!!.rows)
        assertEquals(listOf(DiffRow(null, 3, "c")), entries[1].diff()!!.rows)
        assertEquals(2, entries[2].diff()!!.added)
        assertEquals("external", root.resolve("test").readText())
        assertTrue(WorkspaceFileOperations({ root }).changes.history.value.isEmpty())
    }

    @Test fun skipsOutOfScopeAndLinkedFilesWithoutChangingBridgeBehavior() = runBlocking {
        val root = temp.newFolder("project").canonicalFile
        val outside = temp.newFolder("project-other").canonicalFile
        val ops = WorkspaceFileOperations({ root })
        Files.createSymbolicLink(root.resolve("alias").toPath(), outside.toPath())
        ops.writeFile("alias/file", "one")
        ops.writeFile("../project-other/file", "two")
        ops.writeFile(outside.resolve("file").path, "three")
        assertEquals("three", outside.resolve("file").readText())
        assertTrue(ops.changes.history.value.isEmpty())
        ops.writeFile(root.resolve("local").path, "")
        assertEquals(FileAction.CREATE, ops.changes.history.value.single().action)
    }

    @Test fun absoluteWritesDoNotCreateUnusedSharedRoot() = runBlocking {
        val unused = temp.root.resolve("unused")
        val manager = WorkspaceManager(unused, FileWorkspaceConfigStore(temp.root.resolve("config.json")))
        manager.operations.writeFile(temp.root.resolve("external").absolutePath, "external")
        assertFalse(unused.exists())
        assertTrue(manager.operations.changes.history.value.isEmpty())
    }

    @Test fun boundsHistoryAndOmitsBothSidesWhenEitherSideIsUnsafe() = runBlocking {
        val root = temp.newFolder().canonicalFile
        val ops = WorkspaceFileOperations({ root })
        repeat(CHANGE_HISTORY_LIMIT + 1) { ops.writeFile("$it.txt", "$it") }
        val history = ops.changes.history
        assertEquals(CHANGE_HISTORY_LIMIT, history.value.size)
        assertEquals("1.txt", history.value.last().path)
        root.resolve("invalid").writeBytes(byteArrayOf(-1))
        ops.writeFile("invalid", "safe")
        ops.writeFile("binary", "\u0000")
        ops.writeFile("large", "文".repeat(CHANGE_BYTES / 3 + 1))
        val entries = history.value.take(3)
        assertEquals(listOf(PreviewIssue.LARGE, PreviewIssue.BINARY, PreviewIssue.BINARY), entries.map { it.issue })
        assertTrue(entries.all { it.diff() == null })
    }

    @Test fun comparesSeparatedEditsRepeatedLinesAndFinalNewline() {
        val result = lineDiff("first\na\na\nb\nz\n", "new\na\nb\nz")!!
        assertEquals(2, result.added)
        assertEquals(3, result.removed)
        assertEquals(listOf(1, 2, 5), result.rows.mapNotNull { it.old })
        assertEquals(listOf(1, 4), result.rows.mapNotNull { it.new })
        assertTrue(result.rows.last().text.endsWith("⟨EOF⟩"))
        assertFalse(result.truncated)
        assertEquals("a␍", lineDiff("a\r\n", "a\n")!!.rows.first().text)
    }

    @Test fun boundsWorkAndDisplayWithoutLosingCounts() {
        assertNull(lineDiff("x\n".repeat(501), "y\n".repeat(501)))
        assertNull(lineDiff("", "\n".repeat(2001)))
        val prefix = "same\n".repeat(1800)
        val result = lineDiff(prefix, prefix + "new\n".repeat(200))!!
        assertEquals(1801, result.rows.first().new)
        assertEquals(200, result.added)
        assertEquals(160, result.rows.size)
        assertTrue(result.truncated)
        assertTrue(lineDiff("", "x".repeat(319) + "😀\n")!!.rows.single().text.endsWith("x…"))
    }
}

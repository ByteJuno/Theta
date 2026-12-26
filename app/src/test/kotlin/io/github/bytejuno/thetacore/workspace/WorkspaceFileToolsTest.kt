package io.github.bytejuno.thetacore.workspace

import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolRisk
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceFileToolsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testEnv = ToolEnv(
        runId = "run-1",
        sessionId = "session-1",
        callId = "call-1",
        unattended = false,
        onProgress = { _, _ -> },
        onApproval = { _, _ -> true },
    )

    @Test fun concurrentProjectsResolveEveryRelativeToolAgainstItsOwnFolder() = runBlocking {
        val base = tempFolder.newFolder("shared").canonicalFile
        val first = tempFolder.newFolder("first").canonicalFile
        val second = tempFolder.newFolder("second").canonicalFile
        val manager = WorkspaceManager(base, FileWorkspaceConfigStore(tempFolder.root.resolve("config.json")))
        val tools = workspaceBuiltInTools(manager.operations).associateBy { it.id }
        val other = ToolEnv("run-2", "session-2", "call-2", false, { _, _ -> })
        suspend fun exercise(env: ToolEnv, folder: File, value: String) {
            manager.projects.bind(env.sessionId, env.runId, folder.path)
            val path = "src/README.md"
            val file = buildJsonObject { put("path", path) }
            val write = tools.getValue("fs_write").call(buildJsonObject {
                put("path", path)
                put("content", value)
            }, env)
            assertFalse(write.text, write.isError)
            assertTrue(value in tools.getValue("fs_read").call(file, env).text)
            val edit = tools.getValue("fs_edit").call(buildJsonObject {
                put("path", path)
                put("oldText", value)
                put("newText", value.uppercase())
            }, env)
            assertFalse(edit.text, edit.isError)
            assertEquals(value.uppercase(), File(folder, path).readText())
            val list = tools.getValue("fs_list").call(buildJsonObject { put("recursive", true) }, env)
            assertTrue("README.md" in list.text)
            for ((id, pattern) in listOf("fs_glob" to "**/*.md", "fs_grep" to value.uppercase())) {
                val result = tools.getValue(id).call(buildJsonObject { put("pattern", pattern) }, env)
                assertEquals(1, result.structured?.jsonObject?.get("matches")?.jsonArray?.size)
            }
        }
        val a = async(Dispatchers.IO) { exercise(testEnv, first, "alpha") }
        val b = async(Dispatchers.IO) { exercise(other, second, "bravo") }
        a.await()
        b.await()
        val history = manager.operations.changes.history.value
        assertEquals(4, history.size)
        for ((folder, value) in listOf(first to "alpha", second to "bravo")) {
            val records = history.filter { it.root == folder }
            assertEquals(listOf(FileAction.EDIT, FileAction.CREATE), records.map { it.action })
            assertEquals("src/README.md", records.first().path)
            assertEquals(listOf(value, value.uppercase()), records.first().diff()!!.rows.map { it.text.substringBefore(' ') })
        }
        assertEquals(base, manager.operations.rootDir)
        val unattended = ToolEnv(testEnv.runId, testEnv.sessionId, "silent", true, { _, _ -> })
        assertEquals(base, manager.operations.forRun(unattended).rootDir)
        val mixed = ToolEnv(other.runId, testEnv.sessionId, "mixed", false, { _, _ -> })
        assertEquals(base, manager.operations.forRun(mixed).rootDir)
        manager.projects.release(testEnv.sessionId, testEnv.runId)
        assertEquals(base, manager.operations.forRun(testEnv).rootDir)
        assertEquals(second, manager.operations.forRun(other).rootDir)
        assertTrue(second.renameTo(tempFolder.root.resolve("moved")))
        val result = tools.getValue("fs_write").call(buildJsonObject {
            put("path", "lost.txt")
            put("content", "wrong folder")
        }, other)
        assertTrue(result.isError)
        assertFalse(second.exists())
        assertFalse(base.resolve("lost.txt").exists())
    }

    @Test
    fun readWriteEditListGlobGrepAndDirectAbsolutePathWork() = runBlocking {
        val workspaceDir = tempFolder.newFolder("workspace")
        val externalDir = tempFolder.newFolder("external")
        val ops = WorkspaceFileOperations(rootDirProvider = { workspaceDir })
        val tools = workspaceBuiltInTools(ops).associateBy { it.id }

        // Write a multi-line file in workspace
        val writeRes = tools.getValue("fs_write").call(
            buildJsonObject {
                put("path", "src/notes.txt")
                put("content", "alpha\nbeta\ngamma\ndelta\n")
            },
            testEnv,
        )
        assertFalse(writeRes.isError)
        assertTrue(File(workspaceDir, "src/notes.txt").isFile)

        // Append
        val appendRes = tools.getValue("fs_write").call(
            buildJsonObject {
                put("path", "src/notes.txt")
                put("content", "beta again\n")
                put("append", true)
            },
            testEnv,
        )
        assertFalse(appendRes.isError)

        // Paginated read
        val readRes = tools.getValue("fs_read").call(
            buildJsonObject {
                put("path", "src/notes.txt")
                put("offset", 2)
                put("limit", 2)
            },
            testEnv,
        )
        assertFalse(readRes.isError)
        assertEquals(2, readRes.structured?.jsonObject?.get("startLine")?.jsonPrimitive?.int)
        assertEquals(3, readRes.structured?.jsonObject?.get("endLine")?.jsonPrimitive?.int)
        assertTrue(readRes.text.contains("2: beta"))
        assertTrue(readRes.text.contains("3: gamma"))

        // Out-of-bounds offset fails clearly
        val oobRes = tools.getValue("fs_read").call(
            buildJsonObject {
                put("path", "src/notes.txt")
                put("offset", 99)
            },
            testEnv,
        )
        assertTrue(oobRes.isError)

        // Ambiguous edit without replaceAll fails
        val ambiguousEdit = tools.getValue("fs_edit").call(
            buildJsonObject {
                put("path", "src/notes.txt")
                put("oldText", "beta")
                put("newText", "BETA")
            },
            testEnv,
        )
        assertTrue(ambiguousEdit.isError)

        // Exact single replacement succeeds
        val exactEdit = tools.getValue("fs_edit").call(
            buildJsonObject {
                put("path", "src/notes.txt")
                put("oldText", "gamma")
                put("newText", "GAMMA")
            },
            testEnv,
        )
        assertFalse(exactEdit.isError)
        assertEquals(1, exactEdit.structured?.jsonObject?.get("replacements")?.jsonPrimitive?.int)

        // ReplaceAll succeeds
        val replaceAll = tools.getValue("fs_edit").call(
            buildJsonObject {
                put("path", "src/notes.txt")
                put("oldText", "beta")
                put("newText", "BETA")
                put("replaceAll", true)
            },
            testEnv,
        )
        assertFalse(replaceAll.isError)
        assertEquals(2, replaceAll.structured?.jsonObject?.get("replacements")?.jsonPrimitive?.int)

        // Binary file rejection on read and skipped in grep
        val binFile = File(workspaceDir, "src/blob.bin")
        binFile.writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x01, 0x02))
        val binRead = tools.getValue("fs_read").call(
            buildJsonObject { put("path", "src/blob.bin") },
            testEnv,
        )
        assertTrue(binRead.isError)

        // List recursive
        val listRes = tools.getValue("fs_list").call(
            buildJsonObject { put("recursive", true) },
            testEnv,
        )
        assertFalse(listRes.isError)
        assertTrue(listRes.text.contains("notes.txt"))

        // Glob
        val globRes = tools.getValue("fs_glob").call(
            buildJsonObject { put("pattern", "**/*.txt") },
            testEnv,
        )
        assertFalse(globRes.isError)
        assertEquals(1, globRes.structured?.jsonObject?.get("matches")?.jsonArray?.size)

        // Grep skips binary and finds edited text
        val grepRes = tools.getValue("fs_grep").call(
            buildJsonObject { put("pattern", "GAMMA") },
            testEnv,
        )
        assertFalse(grepRes.isError)
        assertEquals(1, grepRes.structured?.jsonObject?.get("matches")?.jsonArray?.size)
        assertTrue((grepRes.structured?.jsonObject?.get("skippedBinaryFiles")?.jsonPrimitive?.int ?: 0) >= 1)

        // Direct absolute path outside workspace works without artificial sandbox lock
        val externalFile = File(externalDir, "outside.txt")
        val extWrite = tools.getValue("fs_write").call(
            buildJsonObject {
                put("path", externalFile.absolutePath)
                put("content", "direct-access-ok")
            },
            testEnv,
        )
        assertFalse(extWrite.isError)
        assertEquals("direct-access-ok", externalFile.readText())
    }

    @Test
    fun workspaceManagerPersistsCustomRootAndResets() {
        val defaultDir = tempFolder.newFolder("default-ws")
        val customDir = tempFolder.newFolder("custom-ws")
        val configFile = File(tempFolder.root, "workspace-config.json")
        val manager = WorkspaceManager(defaultDir, FileWorkspaceConfigStore(configFile))

        assertEquals(defaultDir.absolutePath, manager.rootDir.absolutePath)
        manager.setCustomRoot(customDir.absolutePath)
        assertEquals(customDir.absolutePath, manager.rootDir.absolutePath)

        val reloaded = WorkspaceManager(defaultDir, FileWorkspaceConfigStore(configFile))
        assertEquals(customDir.absolutePath, reloaded.rootDir.absolutePath)

        reloaded.resetToDefault()
        assertEquals(defaultDir.absolutePath, reloaded.rootDir.absolutePath)
    }
}

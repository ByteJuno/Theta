package io.github.bytejuno.thetacore.terminal

import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.terminalExecRequest
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TerminalAndLinuxEnvTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testEnv = ToolEnv(
        runId = "run-term",
        sessionId = "session-term",
        callId = "call-term",
        unattended = false,
        onProgress = { _, _ -> },
        onApproval = { _, _ -> true },
    )

    private class FakeManagedProcess(
        private val initialStdout: String = "",
        private val initialStderr: String = "",
        private var finishCode: Int? = 0,
        private val stayAliveUntilStopped: Boolean = false,
    ) : ManagedTerminalProcess {
        private val alive = AtomicBoolean(stayAliveUntilStopped)
        val stopRequested = AtomicBoolean(false)
        val closed = AtomicBoolean(false)
        private val combined = StringBuilder(initialStdout + initialStderr)

        override val isAlive: Boolean get() = alive.get()
        override val exitCode: Int? get() = if (alive.get()) null else finishCode
        override val outputTruncated: Boolean = false

        override fun readStdout(): String = initialStdout
        override fun readStderr(): String = initialStderr
        override fun readCombinedOutput(): String = synchronized(combined) { combined.toString() }

        override fun writeStdin(data: ByteArray) {
            synchronized(combined) { combined.append("STDIN:").append(String(data, Charsets.UTF_8)) }
        }

        override fun requestStop() {
            stopRequested.set(true)
            alive.set(false)
            if (finishCode == null) finishCode = 137
        }

        override fun close() {
            requestStop()
            closed.set(true)
        }
    }

    @Test
    fun foregroundExecCollectsOutputAndCleansUpOnTimeoutAndCancel() = runBlocking {
        val workDir = tempFolder.newFolder("ws")
        val linuxMgr = LinuxEnvironmentManager(tempFolder.newFolder("linux"))
        val createdProcesses = mutableListOf<FakeManagedProcess>()
        val backend = LocalShellBackend { spec ->
            val proc = when {
                spec.command.contains("hang") -> FakeManagedProcess(
                    initialStdout = "partial",
                    finishCode = null,
                    stayAliveUntilStopped = true,
                )
                else -> FakeManagedProcess(
                    initialStdout = "hello-out\n",
                    initialStderr = "warn-err\n",
                    finishCode = 0,
                    stayAliveUntilStopped = false,
                )
            }
            createdProcesses += proc
            proc
        }
        val executor = HostTerminalExecutor(
            defaultWorkingDirProvider = { workDir },
            localBackend = backend,
            linuxManager = linuxMgr,
        )

        // Normal foreground execution
        val okRes = executor.exec("echo hi")
        assertTrue(okRes.isSuccess)
        assertEquals(0, okRes.exitCode)
        assertEquals("hello-out\n", okRes.stdout)
        assertEquals("warn-err\n", okRes.stderr)

        // Timeout cleans up process group
        val timeoutRes = executor.exec(terminalExecRequest("hang-forever") { timeoutMs = 150L })
        assertTrue(timeoutRes.timedOut)
        assertFalse(timeoutRes.isSuccess)
        val timedOutProc = createdProcesses.last()
        assertTrue(timedOutProc.stopRequested.get())
        assertTrue(timedOutProc.closed.get())
        assertFalse(timedOutProc.isAlive)

        // Cancellation cleans up process group
        var caughtCancel = false
        val job = launch {
            try {
                executor.exec(terminalExecRequest("hang-cancel") { timeoutMs = 10_000L })
            } catch (e: CancellationException) {
                caughtCancel = true
                throw e
            }
        }
        delay(80)
        job.cancel()
        job.join()
        assertTrue(caughtCancel)
        val cancelledProc = createdProcesses.last()
        assertTrue(cancelledProc.stopRequested.get())
        assertTrue(cancelledProc.closed.get())
        assertFalse(cancelledProc.isAlive)
    }

    @Test
    fun backgroundSessionsAndRecoverySuspensionWorkEndToEnd() = runBlocking {
        val workDir = tempFolder.newFolder("ws-bg")
        val linuxMgr = LinuxEnvironmentManager(tempFolder.newFolder("linux-bg"))
        val activeProcesses = mutableListOf<FakeManagedProcess>()
        val executor = HostTerminalExecutor(
            defaultWorkingDirProvider = { workDir },
            localBackend = LocalShellBackend {
                FakeManagedProcess(initialStdout = "boot\n", finishCode = null, stayAliveUntilStopped = true)
                    .also { activeProcesses += it }
            },
            linuxManager = linuxMgr,
        )
        val tools = terminalBuiltInTools(executor).associateBy { it.id }

        // Start session via tool
        val startRes = tools.getValue("terminal_bg_manage").call(
            buildJsonObject {
                put("action", "start")
                put("command", "sh")
                put("label", "worker")
            },
            testEnv,
        )
        assertFalse(startRes.isError)
        val sessionId = startRes.structured!!.jsonObject.getValue("sessionId").jsonPrimitive.content

        // Write input and read incremental output
        val writeRes = tools.getValue("terminal_bg_manage").call(
            buildJsonObject {
                put("action", "write")
                put("sessionId", sessionId)
                put("input", "pwd")
            },
            testEnv,
        )
        assertFalse(writeRes.isError)

        val readRes = tools.getValue("terminal_bg_manage").call(
            buildJsonObject {
                put("action", "read")
                put("sessionId", sessionId)
                put("offset", 0)
            },
            testEnv,
        )
        assertFalse(readRes.isError)
        assertTrue(readRes.text.contains("boot"))
        assertTrue(readRes.text.contains("STDIN:pwd"))

        // Entering crash recovery immediately terminates all background sessions and blocks new ones
        executor.setRecoverySuspended(true)
        assertEquals(0, executor.activeSessionCount.value)
        assertTrue(activeProcesses.all { it.closed.get() && !it.isAlive })

        val blockedStart = tools.getValue("terminal_bg_manage").call(
            buildJsonObject {
                put("action", "start")
                put("command", "sh")
            },
            testEnv,
        )
        assertTrue(blockedStart.isError)

        // Leaving recovery mode restores normal operation
        executor.setRecoverySuspended(false)
        val resumedStart = tools.getValue("terminal_bg_manage").call(
            buildJsonObject {
                put("action", "start")
                put("command", "sh")
            },
            testEnv,
        )
        assertFalse(resumedStart.isError)
        assertEquals(1, executor.stopAllSessions())
    }

    @Test
    fun linuxEnvironmentManagerExtractsTarGzVerifiesSha256AndRejectsTraversal() = runBlocking {
        val linuxDir = tempFolder.newFolder("linux-install")
        val archiveFile = File(tempFolder.root, "mini-rootfs.tar.gz")
        createSampleTarGz(
            archiveFile,
            mapOf(
                "usr/bin/python3" to "#!/bin/sh\necho py\n",
                "usr/bin/node" to "#!/bin/sh\necho node\n",
                "bin/sh" to "#!/bin/sh\n",
            ),
        )
        val expectedSha = LinuxEnvironmentManager.sha256Hex(archiveFile)
        val downloads = AtomicInteger(0)
        val manager = LinuxEnvironmentManager(
            baseDir = linuxDir,
            downloader = ArchiveDownloader { _, dest ->
                downloads.incrementAndGet()
                archiveFile.copyTo(dest, overwrite = true)
            },
        )

        assertFalse(manager.info().installed)
        val state = manager.installFromUrl("alpine-minirootfs", "https://example.invalid/rootfs.tar.gz", expectedSha)
        assertEquals(1, downloads.get())
        assertTrue(state.installed)
        assertEquals("alpine-minirootfs", state.profileId)
        assertTrue("python3" in state.availableTools)
        assertTrue("node" in state.availableTools)
        assertTrue(manager.findToolBinary("python3")?.isFile == true)

        val envOverrides = manager.buildEnvironmentOverrides("/system/bin")
        assertTrue(envOverrides.getValue("PATH").contains("usr${File.separator}bin"))

        // Remove cleans up rootfs completely
        val removed = manager.remove()
        assertFalse(removed.installed)
        assertFalse(manager.rootfsDirectory.exists())

        // Path traversal archive is rejected
        val evilArchive = File(tempFolder.root, "evil.tar.gz")
        createSampleTarGz(evilArchive, mapOf("../escape.txt" to "bad"))
        val evilManager = LinuxEnvironmentManager(
            baseDir = tempFolder.newFolder("linux-evil"),
            downloader = ArchiveDownloader { _, dest -> evilArchive.copyTo(dest, overwrite = true) },
        )
        var traversalBlocked = false
        try {
            evilManager.installFromUrl("evil", "https://example.invalid/evil.tar.gz")
        } catch (_: Exception) {
            traversalBlocked = true
        }
        assertTrue(traversalBlocked)
        assertFalse(evilManager.info().installed)
    }

    @Test
    fun realLocalProcessExecutesAndCollectsStdout() = runBlocking {
        val workDir = tempFolder.newFolder("real-ws")
        val scratchDir = tempFolder.newFolder("real-scratch")
        val linuxMgr = LinuxEnvironmentManager(tempFolder.newFolder("real-linux"))
        val executor = HostTerminalExecutor(
            defaultWorkingDirProvider = { workDir },
            localBackend = PosixProcessGroupBackend(scratchDir),
            linuxManager = linuxMgr,
        )
        val res = executor.exec("echo THETA_TERM_OK", mode = TerminalMode.SHELL, timeoutMs = 10_000L)
        assertTrue("Expected exit 0, got exit=${res.exitCode} err=${res.error} stderr=${res.stderr}", res.isSuccess)
        assertTrue("Unexpected stdout: ${res.stdout}", res.stdout.contains("THETA_TERM_OK"))
    }

    private fun createSampleTarGz(dest: File, files: Map<String, String>) {
        val tarBytes = ByteArrayOutputStream()
        for ((name, content) in files) {
            val data = content.toByteArray(Charsets.UTF_8)
            val header = ByteArray(512)
            val nameBytes = name.toByteArray(Charsets.UTF_8)
            System.arraycopy(nameBytes, 0, header, 0, minOf(nameBytes.size, 100))
            writeOctal(header, 100, 8, 0b111_101_101L) // 0755
            writeOctal(header, 108, 8, 0L)
            writeOctal(header, 116, 8, 0L)
            writeOctal(header, 124, 12, data.size.toLong())
            writeOctal(header, 136, 12, 0L)
            for (i in 148 until 156) header[i] = ' '.code.toByte()
            header[156] = '0'.code.toByte()
            val magic = "ustar\u000000".toByteArray(Charsets.US_ASCII)
            System.arraycopy(magic, 0, header, 257, magic.size)
            var sum = 0
            for (b in header) sum += (b.toInt() and 0xFF)
            writeOctal(header, 148, 7, sum.toLong())
            header[155] = ' '.code.toByte()
            tarBytes.write(header)
            tarBytes.write(data)
            val rem = data.size % 512
            if (rem != 0) tarBytes.write(ByteArray(512 - rem))
        }
        tarBytes.write(ByteArray(1024))
        FileOutputStream(dest).use { fos ->
            GZIPOutputStream(fos).use { gz ->
                gz.write(tarBytes.toByteArray())
            }
        }
    }

    private fun writeOctal(buf: ByteArray, offset: Int, length: Int, value: Long) {
        val str = value.toString(8).padStart(length - 1, '0')
        val bytes = str.toByteArray(Charsets.US_ASCII)
        System.arraycopy(bytes, 0, buf, offset, minOf(bytes.size, length - 1))
        buf[offset + length - 1] = 0
    }
}

package io.github.bytejuno.thetacore.terminal

import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.sdk.ToolEffect
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.terminalExecRequest
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Paths
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import io.github.bytejuno.thetacore.agent.transport.SharedHttpClient
import io.github.bytejuno.thetacore.root.RootBackend
import io.github.bytejuno.thetacore.root.RootBridge
import io.github.bytejuno.thetacore.root.RootProcess
import io.github.bytejuno.thetacore.root.RootOutcome
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertThrows
import org.junit.Assert.assertNotEquals
import org.junit.Assume.assumeTrue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.boolean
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
        override val pty: PtySession? = null,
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

    @Test fun interactiveSessionsArePrivateButHostCleanupIncludesThem() = runBlocking {
        val root = tempFolder.newFolder("pty").canonicalFile
        val manual = FakeManagedProcess(pty = PtySession({ true }, { _, _ -> }), stayAliveUntilStopped = true)
        val pipe = FakeManagedProcess(stayAliveUntilStopped = true)
        val executor = HostTerminalExecutor({ root }, LocalShellBackend { pipe },
            LinuxEnvironmentManager(tempFolder.newFolder("linux-pty")), ptyBackend = LocalShellBackend { manual })
        val request = terminalExecRequest(CONSOLE_SHELL_COMMAND)
        val shell = ManualTerminalRequest(request, emptyList())
        val id = executor.openQuickShell(shell, "private").sessionId
        val tool = executor.startSession(request, "agent").sessionId
        assertEquals(2, executor.consoleSessions().size)
        assertEquals(listOf(tool), executor.listSessions().map { it.sessionId })
        assertEquals(null, executor.readSessionTail(id))
        assertEquals(null, executor.sessionBackend(id))
        assertTrue(runCatching { executor.readSessionOutput(id) }.isFailure)
        assertTrue(runCatching { executor.writeSessionInput(id, "exit", true) }.isFailure)
        assertFalse(executor.stopSession(id))
        assertEquals(1, executor.stopAllSessions())
        assertTrue(manual.isAlive)
        assertFalse(pipe.isAlive)
        assertEquals(id, executor.openQuickShell(shell, "private").sessionId)
        executor.setRecoverySuspended(true)
        assertFalse(manual.isAlive)
        assertTrue(executor.consoleSessions().isEmpty())
        assertTrue(runCatching { executor.openQuickShell(shell, "private") }.isFailure)
    }

    @Test fun ptyJournalPreservesSplitUtf8AndBinaryAcrossWrapAndCoalescesSignals() {
        val journal = PtyOutput(8)
        var wakeups = 0
        journal.connect { wakeups++ }
        journal.append(byteArrayOf(0, -1, 27, 91, 65, 13), 6)
        val utf8 = "界".toByteArray()
        journal.append(utf8, 1)
        assertEquals(1, wakeups)
        val first = journal.read(0)
        assertTrue(first.data.contentEquals(byteArrayOf(0, -1, 27, 91, 65, 13, utf8[0])))
        journal.append(utf8.copyOfRange(1, 3), 2)
        val second = journal.read(first.next)
        assertEquals("界", (first.data.takeLast(1).toByteArray() + second.data).decodeToString())
        assertEquals(2, wakeups)
        assertFalse(second.overrun)
        val replay = journal.read(0)
        assertTrue(replay.overrun)
        assertEquals(8, replay.data.size)
        assertEquals(9L, replay.next)
        journal.foreground(true)
        assertFalse(journal.awaitSpace(1))
        journal.acknowledge(second.next)
        assertTrue(journal.awaitSpace(8))
        journal.finish()
        assertTrue(journal.finished)
    }

    @Test fun consoleKeepsRollingAfterToolPrefixIsFullAndSkipsSplitUtf8Characters() {
        val buffer = CombinedOutputBuffer(maxBytes = 16, tailBytes = 8)
        fun append(text: String) = text.toByteArray().let { buffer.append(it, it.size) }
        append("12345678")
        assertEquals(ConsoleTail("12345678", false), buffer.tail())
        append("汉字")
        assertEquals(ConsoleTail("78汉字", true), buffer.tail())
        append("abc")
        assertEquals(ConsoleTail("字abc", true), buffer.tail())
        append("an oversized write ending in 🌱done")
        assertEquals(ConsoleTail("🌱done", true), buffer.tail())
        append("!")
        assertEquals(ConsoleTail("done!", true), buffer.tail())
        assertTrue(buffer.truncated)
        assertEquals("12345678汉字ab", buffer.text())
    }

    @Test fun realShortcutShellKeepsDirectoryBetweenLines() = runBlocking {
        assumeTrue(File("/bin/sh").canExecute() && File("/usr/bin/setsid").canExecute())
        val root = tempFolder.newFolder("workspace").canonicalFile
        val child = File(root, "notes").apply { mkdir() }
        val executor = HostTerminalExecutor({ root }, PosixProcessGroupBackend(tempFolder.newFolder("scratch")),
            LinuxEnvironmentManager(tempFolder.newFolder("linux")))
        val request = ManualTerminalRequest(terminalExecRequest(CONSOLE_SHELL_COMMAND), emptyList())
        val id = executor.openQuickShell(request, "shell").sessionId
        try {
            executor.writeSessionInput(id, "cd notes", true)
            executor.writeSessionInput(id, "pwd", true)
            kotlinx.coroutines.withTimeout(5000) {
                while (!executor.readSessionOutput(id).output.contains(child.path)) delay(20)
            }
            assertEquals(id, executor.openQuickShell(request, "shell").sessionId)
        } finally { executor.stopSession(id) }
    }

    @Test fun shortcutResumesOnlyItsOwnRunningShellInTheSameDirectory() = runBlocking {
        val root = tempFolder.newFolder("shell").canonicalFile
        val executor = HostTerminalExecutor({ root }, LocalShellBackend { FakeManagedProcess(stayAliveUntilStopped = true) },
            LinuxEnvironmentManager(tempFolder.newFolder("env-shell")))
        val request = ManualTerminalRequest(terminalExecRequest("sh"), emptyList())
        try {
            val unrelated = executor.startSession(request, "shell")
            val shell = executor.openQuickShell(request, "shell")
            assertNotEquals(unrelated.sessionId, shell.sessionId)
            assertEquals(shell.sessionId, executor.openQuickShell(request, "shell").sessionId)
            val project = ManualTerminalRequest(request.inProject(tempFolder.newFolder("project")), emptyList())
            assertNotEquals(shell.sessionId, executor.openQuickShell(project, "shell").sessionId)
            executor.stopSession(shell.sessionId)
            assertNotEquals(shell.sessionId, executor.openQuickShell(request, "shell").sessionId)
        } finally { executor.stopAllSessions() }
    }

    @Test fun rawKeysAndLineEndingsReachManagedProcessIntact() = runBlocking {
        val process = FakeManagedProcess(stayAliveUntilStopped = true)
        val writes = mutableListOf<List<Byte>>()
        val recorder = object : ManagedTerminalProcess by process {
            override fun writeStdin(data: ByteArray) { writes.add(data.toList()) }
        }
        val root = tempFolder.newFolder("raw-keys")
        val executor = HostTerminalExecutor({ root }, LocalShellBackend { recorder },
            LinuxEnvironmentManager(tempFolder.newFolder("env-keys")))
        val id = executor.startSession(terminalExecRequest("cat")).sessionId
        try {
            ConsoleKey.entries.forEach { executor.writeSessionInput(id, it.sequence, false) }
            executor.writeSessionInput(id, "你好", true)
            executor.writeSessionInput(id, "", true)
            val expected = listOf(listOf(27), listOf(9), listOf(27, 91, 68), listOf(27, 91, 65),
                listOf(27, 91, 66), listOf(27, 91, 67), listOf(228, 189, 160, 229, 165, 189, 10), listOf(10))
            assertEquals(expected, writes.map { line -> line.map { it.toInt() and 255 } })
        } finally { executor.stopSession(id) }
        Unit
    }

    @Test fun projectFolderAppliesToForegroundAndBackgroundSessions() = runBlocking {
        val workspace = tempFolder.newFolder("workspace").canonicalFile
        val folder = File(workspace, "project one").apply { mkdir() }
        val nested = File(folder, "sub").apply { mkdir() }
        val projects = io.github.bytejuno.thetacore.workspace.ProjectDirectories()
        projects.bind(testEnv.sessionId, testEnv.runId, folder.path)
        val workingDirs = mutableListOf<File>()
        val executor = HostTerminalExecutor({ workspace }, LocalShellBackend { spec ->
            workingDirs.add(spec.workingDirectory)
            FakeManagedProcess()
        }, LinuxEnvironmentManager(tempFolder.newFolder("linux")))
        val tools = terminalBuiltInTools(executor, projects = projects).associateBy { it.id }
        val exec = tools.getValue("terminal_exec")
        val command = buildJsonObject { put("command", "pwd") }
        assertFalse(exec.call(command, testEnv).isError)
        val background = tools.getValue("terminal_bg_manage").call(buildJsonObject {
            put("action", "start")
            put("command", "pwd")
            put("workingDirectory", "sub")
        }, testEnv)
        assertFalse(background.text, background.isError)
        assertFalse(exec.call(buildJsonObject {
            put("command", "pwd")
            put("workingDirectory", workspace.path)
        }, testEnv).isError)
        projects.release(testEnv.sessionId, testEnv.runId)
        assertFalse(exec.call(command, testEnv).isError)
        assertEquals(listOf(folder, nested, workspace, workspace), workingDirs)
        executor.stopAllSessions()
        Unit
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

        val envOverrides = manager.buildEnvironmentOverrides()
        assertEquals("/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", envOverrides.getValue("PATH"))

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
        val diagnostic = executor.exec("echo DIAGNOSTIC >&2", mode = TerminalMode.SHELL, timeoutMs = 10_000L)
        assertTrue(diagnostic.isSuccess)
        assertEquals("DIAGNOSTIC", diagnostic.stderr.trim())
    }

    @Test
    fun tarPreservesLinksExtensionsPermissionsAndInitializesNetwork() = runBlocking {
        requireSymlinks()
        for (gzip in listOf(false, true)) {
            val longName = "usr/share/" + "long-directory/".repeat(10) + "file"
            val longLink = "../" + "long-target/".repeat(10) + "binary"
            val archive = File(tempFolder.root, "links-$gzip.tar")
            createTar(archive, listOf(
                TarEntry("./", '5'),
                TarEntry("bin/busybox", content = "busybox"),
                TarEntry("bin/sh", '2', link = "/bin/busybox"),
                TarEntry("bin/ash", '2', link = "busybox"),
                TarEntry("bin/busybox-hard", '1', link = "bin/busybox"),
                TarEntry("bin/forward", '1', link = "bin/later"),
                TarEntry("bin/later", content = "later"),
                TarEntry("././@LongLink", 'L', content = longName + "\u0000"),
                TarEntry("short", content = "long name"),
                TarEntry("././@LongLink", 'K', content = longLink + "\u0000"),
                TarEntry("bin/long-link", '2', link = "short"),
                TarEntry("pax", 'x', content = pax("path", "bin/pax-sh") + pax("linkpath", "/bin/busybox")),
                TarEntry("ignored", '2', link = "ignored"),
                TarEntry("global", 'g', content = pax("linkpath", "busybox")),
                TarEntry("bin/global-sh", '2'),
                TarEntry("etc/resolv.conf", '2', link = "/run/missing-resolv.conf"),
            ), gzip)
            val manager = LinuxEnvironmentManager(tempFolder.newFolder("links-$gzip"))
            val state = manager.installFromUrl("test", archive.toURI().toString())
            val root = manager.rootfsDirectory.toPath()
            assertTrue(state.availableTools.containsAll(listOf("sh", "ash", "busybox")))
            assertTrue(Files.isSymbolicLink(manager.findToolBinary("sh")!!.toPath()))
            assertEquals("/bin/busybox", Files.readSymbolicLink(root.resolve("bin/sh")).toString().replace('\\', '/'))
            assertEquals("busybox", Files.readSymbolicLink(root.resolve("bin/ash")).toString())
            assertEquals(longLink, Files.readSymbolicLink(root.resolve("bin/long-link")).toString().replace('\\', '/'))
            assertEquals("/bin/busybox", Files.readSymbolicLink(root.resolve("bin/pax-sh")).toString().replace('\\', '/'))
            assertEquals("busybox", Files.readSymbolicLink(root.resolve("bin/global-sh")).toString())
            assertTrue(Files.isSameFile(root.resolve("bin/busybox"), root.resolve("bin/busybox-hard")))
            assertTrue(Files.isSameFile(root.resolve("bin/forward"), root.resolve("bin/later")))
            assertEquals("long name", root.resolve(longName).toFile().readText())
            assertTrue(root.resolve("bin/busybox").toFile().canExecute())
            assertEquals("nameserver 8.8.8.8\nnameserver 1.1.1.1\n", root.resolve("etc/resolv.conf").toFile().readText())
            listOf("proc", "sys", "dev", "dev/pts", "tmp", "workspace", "root").forEach { assertTrue(Files.isDirectory(root.resolve(it))) }
            manager.remove()
            assertFalse(Files.exists(root, NOFOLLOW_LINKS))
        }
    }

    @Test
    fun tarRevalidatesNestedDirectoriesAndHardLinksUsingArchiveSeparators() {
        val archive = File(tempFolder.root, "nested-paths.tar")
        createTar(archive, listOf(
            TarEntry("usr/share/data", '5'),
            TarEntry("usr/share/data/original", content = "payload"),
            TarEntry("usr/share/data/hard-link", '1', link = "usr/share/data/original"),
        ), false)
        val root = tempFolder.newFolder("nested-paths").toPath()
        LinuxEnvironmentManager.extractTarArchive(archive, root.toFile())
        assertEquals("payload", root.resolve("usr/share/data/hard-link").toFile().readText())
        assertTrue(Files.isSameFile(root.resolve("usr/share/data/original"), root.resolve("usr/share/data/hard-link")))
    }

    @Test
    fun tarHardLinksFallBackToRegularFileCopyWhenHardLinkIsDenied() {
        val archive = File(tempFolder.root, "android-hardlink-fallback.tar")
        createTar(archive, listOf(
            TarEntry("usr/bin/perl", content = "perl-binary"),
            TarEntry("usr/bin/perl5.38.2", '1', link = "usr/bin/perl"),
            TarEntry("usr/bin/perl-alias", '1', link = "usr/bin/perl5.38.2"),
        ), false)
        val root = tempFolder.newFolder("android-hardlink-fallback").toPath()
        var linkAttempts = 0
        LinuxEnvironmentManager.extractTarArchive(archive, root.toFile()) { dst, src ->
            linkAttempts++
            throw java.nio.file.AccessDeniedException(dst.toString(), src.toString(), null)
        }
        assertEquals(2, linkAttempts)
        assertEquals("perl-binary", root.resolve("usr/bin/perl5.38.2").toFile().readText())
        assertEquals("perl-binary", root.resolve("usr/bin/perl-alias").toFile().readText())
        assertTrue(root.resolve("usr/bin/perl5.38.2").toFile().canExecute())
        assertTrue(root.resolve("usr/bin/perl-alias").toFile().canExecute())
    }

    @Test
    fun tarRejectsTraversalLinkEscapesAndMalformedPayloads() {
        val cases = listOf(
            listOf(TarEntry("../escape", content = "bad")),
            listOf(TarEntry("bin\\raw-backslash", content = "bad")),
            listOf(TarEntry("/absolute", content = "bad")),
            listOf(TarEntry("hard", '1', link = "../outside")),
            listOf(TarEntry("pax", 'x', content = pax("path", "../pax-escape")), TarEntry("short")),
            listOf(TarEntry("long", 'L', content = "../long-escape\u0000"), TarEntry("short")),
            listOf(TarEntry("missing", '1', link = "absent")),
        )
        cases.forEachIndexed { i, entries ->
            val archive = File(tempFolder.root, "evil-$i.tar")
            createTar(archive, entries, false)
            assertThrows(IOException::class.java) {
                LinuxEnvironmentManager.extractTarArchive(archive, tempFolder.newFolder("evil-$i"))
            }
        }
        val truncated = File(tempFolder.root, "truncated.tar")
        createTar(truncated, listOf(TarEntry("large", content = "abc")), false)
        truncated.writeBytes(truncated.readBytes().copyOf(513))
        assertThrows(IOException::class.java) {
            LinuxEnvironmentManager.extractTarArchive(truncated, tempFolder.newFolder("truncated"))
        }
    }

    @Test
    fun tarRejectsSymlinkParentsAndLeafWritesWithoutTouchingHost() {
        requireSymlinks()
        val outside = tempFolder.newFolder("outside")
        File(outside, "sentinel").writeText("keep")
        listOf(
            listOf(TarEntry("escape", '2', link = outside.absolutePath), TarEntry("escape/sentinel", content = "bad")),
            listOf(TarEntry("escape", '2', link = File(outside, "sentinel").absolutePath), TarEntry("escape", content = "bad")),
            listOf(TarEntry("escape", '2', link = outside.absolutePath), TarEntry("hard", '1', link = "escape/sentinel")),
            listOf(TarEntry("escape", '2', link = "../../outside"), TarEntry("escape/new", content = "bad")),
        ).forEachIndexed { i, entries ->
            val archive = File(tempFolder.root, "link-evil-$i.tar")
            createTar(archive, entries, false)
            assertThrows(IOException::class.java) {
                LinuxEnvironmentManager.extractTarArchive(archive, tempFolder.newFolder("link-evil-$i"))
            }
            assertEquals("keep", File(outside, "sentinel").readText())
        }
    }

    private fun distributionArchive(name: String, tool: String = "sh"): String {
        val archive = tempFolder.newFile("$name.tar")
        createTar(archive, listOf(TarEntry("bin/$tool", content = name), TarEntry("etc/issue", content = name)), false)
        return archive.toURI().toString()
    }

    @Test fun distributionsCoexistAcrossRestartsAndBrowsingDoesNotSwitchTerminal(): Unit = runBlocking {
        val base = tempFolder.newFolder("multi")
        val manager = LinuxEnvironmentManager(base)
        val roots = DEFAULT_LINUX_PROFILES.map { profile ->
            manager.installFromUrl(profile.id, distributionArchive(profile.id)).active!!
        }
        assertEquals(3, roots.map { it.location }.distinct().size)
        val restored = LinuxEnvironmentManager(base)
        assertEquals(roots.last(), restored.state.value.active)
        assertEquals(roots, restored.state.value.installations)
        roots.forEach { item ->
            assertEquals(item.profileId, restored.browse(listOf("etc", "issue"), installation = item).text)
            assertEquals(roots.last().profileId, restored.findToolBinary("sh")!!.readText())
        }
        restored.activate(roots.first())
        assertEquals(roots.first(), LinuxEnvironmentManager(base).state.value.active)
        assertEquals(roots.first().profileId, restored.findToolBinary("sh")!!.readText())
        restored.remove(roots.first())
        assertFalse(restored.info().installed)
        assertFalse(LinuxEnvironmentManager(base).info().installed)
        assertEquals(roots.drop(1), restored.state.value.installations)
        assertEquals(roots[1].profileId, restored.browse(listOf("etc", "issue"), installation = roots[1]).text)
        restored.activate(roots[1])
        assertEquals(roots[1].profileId, restored.info().profile)
    }

    @Test fun distributionsPreserveLegacyPathAndRefuseStaleActions(): Unit = runBlocking {
        val legacy = installedManager("legacy-distro")
        val original = legacy.rootfsDirectory
        val profile = DEFAULT_LINUX_PROFILES.first()
        File(original.parentFile, "metadata.json").writeText(buildJsonObject {
            put("profileId", profile.id)
            put("archiveUrl", profile.defaultArchiveUrl)
        }.toString())
        val old = legacy.refresh().active!!
        assertEquals(LinuxLocation.ALPINE, old.distribution)
        val debian = legacy.installFromUrl("debian-trixie", distributionArchive("debian")).active!!
        assertEquals("shell", File(original, "bin/sh").readText())
        assertThrows(IllegalStateException::class.java) { runBlocking { legacy.remove(old) } }
        assertThrows(IllegalStateException::class.java) { legacy.acquireContainer(old).close() }
        legacy.acquireContainer(debian).use {
            assertThrows(IllegalStateException::class.java) { runBlocking { legacy.activate(old) } }
            assertThrows(IllegalStateException::class.java) { runBlocking { legacy.browse(emptyList(), installation = old) } }
        }
        legacy.setRecoverySuspended(true)
        assertThrows(IllegalStateException::class.java) { runBlocking { legacy.activate(old) } }
        legacy.setRecoverySuspended(false)
        legacy.activate(old)
        assertEquals(original, legacy.rootfsDirectory)
        assertEquals("shell", legacy.findToolBinary("sh")!!.readText())
        val reviewed = legacy.state.value.installations
        val update = distributionArchive("alpine-update")
        legacy.installFromUrl(profile.id, update, expectedInstallations = reviewed)
        assertEquals(2, legacy.state.value.installations.size)
        assertEquals(original, legacy.rootfsDirectory)
        assertEquals("alpine-update", legacy.findToolBinary("sh")!!.readText())
        assertEquals(LinuxLocation.ALPINE, legacy.state.value.active!!.distribution)
        assertThrows(IllegalStateException::class.java) { runBlocking { legacy.activate(old) } }
        assertThrows(IllegalStateException::class.java) {
            runBlocking { legacy.installFromUrl(profile.id, update, expectedInstallations = reviewed) }
        }
        assertEquals("debian", legacy.browse(listOf("etc", "issue"), installation = debian).text)
    }

    @Test fun distributionsKeepCustomArchivesSeparateAndUseOnlyFixedDirectories(): Unit = runBlocking {
        val base = tempFolder.newFolder("multi-custom")
        val env = LinuxEnvironmentManager(base)
        val unknown = env.installFromUrl("../../foreign", distributionArchive("custom")).active!!
        assertEquals(LinuxLocation.CUSTOM, unknown.location)
        assertEquals(File(base, "env-custom/rootfs"), env.rootfsDirectory)
        val alpine = env.installFromUrl("alpine-minirootfs", distributionArchive("alpine")).active!!
        val marker = linuxMountMarker(File(unknown.location.parent(base), "rootfs"))
        marker.createNewFile()
        assertThrows(LinuxMountsActive::class.java) { runBlocking { env.browse(emptyList(), installation = unknown) } }
        assertEquals("alpine", env.browse(listOf("etc", "issue"), installation = alpine).text)
        assertTrue(marker.delete())
        env.installFromUrl("custom", distributionArchive("custom2"))
        assertEquals(2, env.state.value.installations.size)
        assertEquals("custom2", env.browse(listOf("etc", "issue")).text)
        assertEquals("alpine", env.browse(listOf("etc", "issue"), installation = alpine).text)
        assertThrows(IllegalStateException::class.java) {
            runBlocking { env.browse(emptyList(), installation = unknown) }
        }
    }

    @Test fun distributionsRefuseSymlinkedStorage(): Unit = runBlocking {
        requireSymlinks()
        val base = tempFolder.newFolder("multi-link")
        val outside = tempFolder.newFolder("outside-multi")
        File(outside, "rootfs").mkdirs()
        File(outside, "rootfs/keep").writeText("keep")
        Files.createSymbolicLink(File(base, "env-alpine").toPath(), outside.toPath())
        val env = LinuxEnvironmentManager(base)
        assertTrue(env.state.value.installations.isEmpty())
        assertThrows(IllegalStateException::class.java) {
            runBlocking { env.installFromUrl("alpine-minirootfs", distributionArchive("unsafe")) }
        }
        assertEquals("keep", File(outside, "rootfs/keep").readText())
        assertFalse(File(outside, "metadata.json").exists())
    }

    @Test fun distributionsResolveMirrorsByPinnedDigestAndOtherImagesAsCustom() {
        DEFAULT_LINUX_PROFILES.forEach {
            assertEquals(it.id, linuxArchiveProfile(it.defaultArchiveUrl, null))
            assertEquals(it.id, linuxArchiveProfile("https://test.invalid", it.defaultSha256!!.uppercase()))
        }
        assertEquals("custom", linuxArchiveProfile("https://test.invalid", null))
    }

    @Test
    fun removeAndReplacementUnmountFirstAndRefuseFailuresOrActiveContainers() = runBlocking {
        val archive = File(tempFolder.root, "remove.tar")
        createTar(archive, listOf(TarEntry("bin/sh", content = "shell")), false)
        var failUnmount = false
        var called = 0
        val manager = LinuxEnvironmentManager(tempFolder.newFolder("remove"), unmountRootfs = { root ->
            called++
            assertTrue(File(root, "bin/sh").isFile)
            if (failUnmount) throw IOException("mount remains")
        })
        manager.installFromUrl("test", archive.toURI().toString())
        val lease = manager.acquireContainer()
        assertThrows(IllegalStateException::class.java) { runBlocking { manager.remove() } }
        lease.close()
        failUnmount = true
        assertThrows(IOException::class.java) { runBlocking { manager.remove() } }
        assertTrue(manager.rootfsDirectory.exists())
        assertThrows(IOException::class.java) { runBlocking { manager.installFromUrl("replace", archive.toURI().toString()) } }
        assertEquals("shell", File(manager.rootfsDirectory, "bin/sh").readText())
        failUnmount = false
        manager.remove()
        assertEquals(3, called)
        assertFalse(manager.rootfsDirectory.exists())
    }

    @Test
    fun removeDeletesReadOnlyDirectoriesContainingFiles() = runBlocking {
        val manager = installedManager("readonly-remove")
        val parent = File(manager.rootfsDirectory, "go/pkg/mod/example").toPath()
        val nested = parent.resolve("nested")
        Files.createDirectories(nested)
        Files.write(parent.resolve("go.mod"), "module example".toByteArray())
        Files.write(nested.resolve("source.go"), "package example".toByteArray())
        assumeTrue("0555 directory permissions require a POSIX filesystem",
            Files.getFileAttributeView(parent, PosixFileAttributeView::class.java, NOFOLLOW_LINKS) != null)
        val readOnly = PosixFilePermissions.fromString("r-xr-xr-x")
        val writable = PosixFilePermissions.fromString("rwxr-xr-x")
        val directories = listOf(parent, nested)
        try {
            directories.forEach { path ->
                val permissions = Files.getFileAttributeView(path, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)!!
                permissions.setPermissions(readOnly)
                assertEquals(readOnly, permissions.readAttributes().permissions())
            }
            assertFalse(manager.remove().installed)
            assertFalse(Files.exists(manager.rootfsDirectory.toPath(), NOFOLLOW_LINKS))
        } finally {
            // Restore failed fixtures so JUnit can clean them up as an ordinary user too.
            directories.filter { Files.isDirectory(it, NOFOLLOW_LINKS) }.forEach { path ->
                val permissions = Files.getFileAttributeView(path, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
                if (permissions != null) permissions.setPermissions(writable) else path.toFile().setWritable(true, true)
            }
        }
    }

    @Test
    fun safeDeleteDoesNotFollowLinksToHostDirectories() = runBlocking {
        requireSymlinks()
        val outside = tempFolder.newFolder("host-workspace")
        File(outside, "keep").writeText("host data")
        val manager = installedManager("safe-remove")
        Files.createSymbolicLink(File(manager.rootfsDirectory, "workspace").toPath(), outside.toPath())
        Files.createSymbolicLink(File(manager.rootfsDirectory, "dangling").toPath(), Paths.get("/nonexistent/theta"))
        val permissions = Files.getFileAttributeView(outside.toPath(), PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
        val before = permissions?.readAttributes()?.permissions()
        val readOnly = PosixFilePermissions.fromString("r-xr-xr-x")
        try {
            permissions?.setPermissions(readOnly)
            manager.remove()
            assertEquals("host data", File(outside, "keep").readText())
            if (permissions != null) assertEquals(readOnly, permissions.readAttributes().permissions())
        } finally {
            if (before != null) permissions?.setPermissions(before)
        }
    }

    @Test
    fun downloaderUsesSharedClientSettingsAndRejectsHttpErrors() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("rootfs bytes").build())
            server.enqueue(MockResponse.Builder().code(503).body("unavailable").build())
            var intercepted = 0
            val client = SharedHttpClient.instance.newBuilder().addInterceptor { chain ->
                intercepted++
                chain.proceed(chain.request())
            }.build()
            val downloader = HttpArchiveDownloader(client)
            val dest = File(tempFolder.root, "http.tar")
            downloader.download(server.url("/rootfs").toString(), dest)
            assertEquals("rootfs bytes", dest.readText())
            val error = assertThrows(IOException::class.java) {
                runBlocking { downloader.download(server.url("/error").toString(), dest) }
            }
            assertTrue(error.message!!.contains("HTTP 503"))
            assertEquals(2, intercepted)
            assertEquals("/rootfs", server.takeRequest().url.encodedPath)
        }
        assertTrue(DEFAULT_LINUX_PROFILES.all { !it.defaultArchiveUrl.contains("archive/refs/heads") &&
            it.defaultArchiveUrl.endsWith(if (it.id == "debian-trixie") ".tar.xz" else ".tar.gz") })
        assertEquals("debian-toolchain", DEFAULT_LINUX_PROFILES[1].id)
        val trixie = DEFAULT_LINUX_PROFILES.single { it.id == "debian-trixie" }
        assertEquals("debian-trixie-aarch64", trixie.archiveDirectory)
        assertTrue(trixie.defaultArchiveUrl.endsWith("/v4.29.0/debian-trixie-aarch64-pd-v4.29.0.tar.xz"))
        assertEquals(
            "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz",
            DEFAULT_LINUX_PROFILES.single { it.id == "debian-toolchain" }.defaultArchiveUrl,
        )
    }

    @Test
    fun prootIsDownloadedOnlyOnDemandAndVerifiedBeforeReplacement() = runBlocking {
        val binary = File(tempFolder.root, "external-proot").apply { writeText("#!/bin/sh\n") }
        val manager = LinuxEnvironmentManager(tempFolder.newFolder("proot-install"))
        manager.installProot(binary.toURI().toString(), LinuxEnvironmentManager.sha256Hex(binary))
        val installed = manager.findProotBinary()!!
        assertTrue(installed.canExecute())
        assertThrows(IllegalStateException::class.java) {
            runBlocking { manager.installProot(binary.toURI().toString(), "0".repeat(64)) }
        }
        assertEquals(binary.readText(), installed.readText())
        binary.setExecutable(true)
        val tools = terminalBuiltInTools(HostTerminalExecutor({ tempFolder.root }, LocalShellBackend {
            FakeManagedProcess()
        }, manager), manager).associateBy { it.id }
        val configured = tools.getValue("terminal_bg_manage").call(buildJsonObject {
            put("action", "proot_configure")
            put("path", binary.absolutePath)
        }, testEnv)
        assertFalse(configured.isError)
        assertEquals(binary.canonicalPath, LinuxEnvironmentManager(File(tempFolder.root, "proot-install")).findProotBinary()!!.canonicalPath)
    }

    @Test
    fun linuxStatusReportsBuiltInProfilesAndHostRecommendationHints() = runBlocking {
        val manager = LinuxEnvironmentManager(tempFolder.newFolder("linux-status-hints"))
        val executor = HostTerminalExecutor({ tempFolder.root }, LocalShellBackend { FakeManagedProcess() }, manager)
        val rootTools = terminalBuiltInTools(executor, manager) {
            LinuxHostEnvironment(
                supportedAbis = listOf("arm64-v8a", "armeabi-v7a"),
                rootReady = false,
                rootPreviouslyConfirmed = true,
            )
        }.associateBy { it.id }

        val status = rootTools.getValue("terminal_bg_manage").call(buildJsonObject {
            put("action", "linux_status")
        }, testEnv)
        assertFalse(status.isError)
        val obj = status.structured!!.jsonObject
        assertEquals(false, obj["installed"]!!.jsonPrimitive.boolean)
        assertEquals("auto", obj["runtimeMode"]!!.jsonPrimitive.content)
        assertEquals("root_chroot", obj["recommendedMode"]!!.jsonPrimitive.content)
        assertEquals(false, obj["rootReady"]!!.jsonPrimitive.boolean)
        assertEquals(true, obj["rootPreviouslyConfirmed"]!!.jsonPrimitive.boolean)
        assertEquals(true, obj["arm64Supported"]!!.jsonPrimitive.boolean)
        assertEquals(false, obj["prootAvailable"]!!.jsonPrimitive.boolean)
        val profiles = obj["availableProfiles"]!!.jsonArray
        assertEquals(DEFAULT_LINUX_PROFILES.size, profiles.size)
        assertEquals("alpine-minirootfs", profiles[0].jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals("debian-toolchain", profiles[1].jsonObject["id"]!!.jsonPrimitive.content)
        assertTrue(status.text.contains("alpine-minirootfs"))
        assertTrue(status.text.contains("debian-toolchain"))
        assertTrue(status.text.contains("recommendedMode=root_chroot"))

        val noRootTools = terminalBuiltInTools(executor, manager) {
            LinuxHostEnvironment(supportedAbis = listOf("arm64-v8a"))
        }.associateBy { it.id }
        val noRootStatus = noRootTools.getValue("terminal_bg_manage").call(buildJsonObject {
            put("action", "linux_status")
        }, testEnv)
        assertEquals("no_root_proot", noRootStatus.structured!!.jsonObject["recommendedMode"]!!.jsonPrimitive.content)
    }

    @Test
    fun linuxRootAndProotCommandsShareForegroundAndBackgroundContainerPath() = runBlocking {
        for (root in listOf(true, false)) {
            val workspace = tempFolder.newFolder("workspace-$root")
            val child = File(workspace, "project 'one").apply { mkdirs() }
            val proot = File(tempFolder.root, "proot-$root").apply { writeText("runtime"); setExecutable(true) }
            val manager = installedManager("container-$root", proot)
            val specs = mutableListOf<TerminalStartSpec>()
            val executor = HostTerminalExecutor({ workspace }, LocalShellBackend { spec ->
                specs += spec
                FakeManagedProcess(stayAliveUntilStopped = spec.interactive)
            }, manager, rootBridgeProvider = { fakeRootBridge(root) })
            val request = terminalExecRequest("printf '%s' \"${'$'}HOME\"") {
                mode = TerminalMode.LINUX
                workingDirectory = child.absolutePath
                environment = mapOf("CUSTOM" to "a 'quoted' value")
            }
            assertTrue(executor.exec(request).isSuccess)
            val session = executor.startSession(request, "container")
            assertEquals(specs[0].command, specs[1].command)
            val spec = specs.first()
            assertEquals(root, spec.privileged)
            assertFalse(spec.environment.containsKey("PATH"))
            assertTrue(spec.command.contains(shellSingleQuote("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")))
            assertTrue(spec.command.contains("/workspace/project"))
            assertTrue(spec.command.contains("/usr/bin/env -i"))
            if (root) {
                assertTrue(spec.command.contains("exec chroot"))
                assertTrue(spec.command.contains("/proc/mounts"))
                assertEquals(5, Regex("if ! is_mounted").findAll(spec.command).count())
                assertTrue(spec.command.contains("mount --bind ${shellSingleQuote(workspace.absolutePath)}"))
            } else {
                assertTrue(spec.command.contains("-r ${shellSingleQuote(manager.rootfsDirectory.absolutePath)} -0"))
                assertTrue(spec.command.contains("-w ${shellSingleQuote("/workspace/project 'one")}"))
                assertTrue(spec.command.contains("-b ${shellSingleQuote(workspace.absolutePath + ":/workspace")}"))
                assertEquals("1", spec.environment["PROOT_NO_SECCOMP"])
                assertTrue(File(spec.environment.getValue("PROOT_TMP_DIR")).isDirectory)
            }
            assertThrows(IllegalStateException::class.java) { runBlocking { manager.remove() } }
            assertTrue(executor.stopSession(session.sessionId))
            val outside = executor.exec(terminalExecRequest("pwd") { mode = TerminalMode.LINUX; workingDirectory = tempFolder.root.absolutePath })
            assertTrue(outside.isSuccess)
            assertFalse(specs.last().command.contains("/workspace/.."))
            val launches = specs.size
            val unmapped = terminalExecRequest("pwd") { mode = TerminalMode.LINUX }.inProject(tempFolder.root.canonicalFile)
            assertFalse(executor.exec(unmapped).isSuccess)
            assertThrows(IllegalArgumentException::class.java) { runBlocking { executor.startSession(unmapped) } }
            assertEquals(launches, specs.size)
            manager.remove()
        }
    }

    @Test
    fun missingContainerRuntimeReturnsActionableErrorAndNeverLaunchesHostElf(): Unit = runBlocking {
        val manager = installedManager("no-runtime")
        val executor = HostTerminalExecutor({ tempFolder.root }, LocalShellBackend { error("Must not launch") }, manager,
            rootBridgeProvider = { fakeRootBridge(false) })
        val result = executor.exec(terminalExecRequest("python3") { mode = TerminalMode.LINUX })
        assertFalse(result.isSuccess)
        assertTrue(result.error!!.contains("Root"))
        assertTrue(result.error!!.contains("proot"))
        assertTrue(result.error!!.contains("Android 10+ W^X"))
        assertThrows(IllegalStateException::class.java) {
            runBlocking { executor.startSession(terminalExecRequest("sh") { mode = TerminalMode.LINUX }, null) }
        }
    }

    @Test
    fun linuxTimeoutCancellationAndRecoveryStopManagedContainerProcesses() = runBlocking {
        for (root in listOf(true, false)) {
            val proot = File(tempFolder.root, "cancel-proot-$root").apply { writeText("runtime"); setExecutable(true) }
            val manager = installedManager("cancel-$root", proot)
            val processes = java.util.concurrent.CopyOnWriteArrayList<FakeManagedProcess>()
            val executor = HostTerminalExecutor({ tempFolder.root }, LocalShellBackend {
                FakeManagedProcess(stayAliveUntilStopped = true).also { processes += it }
            }, manager, rootBridgeProvider = { fakeRootBridge(root) })
            assertTrue(executor.exec(terminalExecRequest("hang") { mode = TerminalMode.LINUX; timeoutMs = 100 }).timedOut)
            val job = launch { executor.exec(terminalExecRequest("hang") { mode = TerminalMode.LINUX }) }
            while (processes.size < 2) delay(10)
            job.cancel(); job.join()
            executor.startSession(terminalExecRequest("hang") { mode = TerminalMode.LINUX }, null)
            executor.setRecoverySuspended(true)
            assertTrue(processes.all { it.stopRequested.get() && !it.isAlive })
            assertFalse(executor.exec(terminalExecRequest("true") { mode = TerminalMode.LINUX }).isSuccess)
        }
    }

    @Test
    fun unmountScriptChecksEveryMountInReverseOrderAndRejectsRemainingDescendants() {
        val root = File(tempFolder.root, "root fs")
        val script = buildLinuxUnmountScript(root)
        val positions = listOf("workspace", "dev/pts", "dev", "sys", "proc").map {
            script.indexOf("umount -l ${shellSingleQuote(File(root, it).absolutePath)}")
        }
        assertTrue(positions.all { it >= 0 })
        assertEquals(positions.sorted(), positions)
        assertTrue(script.contains("/proc/mounts"))
        assertTrue(script.contains("rootfs", ignoreCase = true))
        assertTrue(script.contains("exit 125"))
    }

    @Test
    fun runtimeModeDefaultsPersistsAndRefreshesAcrossManagers() = runBlocking {
        val base = File(tempFolder.root, "mode-settings")
        val manager = LinuxEnvironmentManager(base, configuredProot = { null })
        assertEquals(LinuxRuntimeMode.AUTO, LinuxEnvironmentState().runtimeMode)
        assertEquals(LinuxRuntimeMode.AUTO, manager.state.value.runtimeMode)
        assertFalse(File(base, "runtime-mode").exists())
        val observer = LinuxEnvironmentManager(base, configuredProot = { null })
        for (mode in listOf(LinuxRuntimeMode.ROOT_CHROOT, LinuxRuntimeMode.NO_ROOT_PROOT, LinuxRuntimeMode.AUTO)) {
            assertEquals(mode, manager.setRuntimeMode(mode).runtimeMode)
            assertEquals(mode.name, File(base, "runtime-mode").readText())
            assertEquals(mode, manager.state.value.runtimeMode)
            assertEquals(mode, observer.refresh().runtimeMode)
            assertEquals(mode, LinuxEnvironmentManager(base, configuredProot = { null }).state.value.runtimeMode)
        }
    }

    @Test
    fun runtimeModeTrimsValidNamesAndDefaultsInvalidOrMissingFilesToAuto() {
        val base = tempFolder.newFolder("mode-invalid")
        val file = File(base, "runtime-mode")
        val manager = LinuxEnvironmentManager(base, configuredProot = { null })
        for (mode in LinuxRuntimeMode.entries) {
            file.writeText(" \n${mode.name}\t ")
            assertEquals(mode, manager.refresh().runtimeMode)
            assertEquals(mode, LinuxEnvironmentManager(base, configuredProot = { null }).state.value.runtimeMode)
        }
        for (invalid in listOf("", " \n", "root_chroot", "UNKNOWN", "ROOT_CHROOT\nNO_ROOT_PROOT")) {
            file.writeText(invalid)
            assertEquals(LinuxRuntimeMode.AUTO, manager.refresh().runtimeMode)
            assertEquals(LinuxRuntimeMode.AUTO, LinuxEnvironmentManager(base, configuredProot = { null }).state.value.runtimeMode)
        }
        Files.delete(file.toPath())
        assertEquals(LinuxRuntimeMode.AUTO, manager.refresh().runtimeMode)
    }

    @Test
    fun prootConfigurationCanBeReplacedAndClearedWithoutDeletingBinaries() = runBlocking {
        val base = tempFolder.newFolder("mode-proot-settings")
        val manager = LinuxEnvironmentManager(base, configuredProot = { null })
        val first = File(tempFolder.root, "first-proot").apply { writeText("first"); setExecutable(true) }
        val second = File(tempFolder.root, "second-proot").apply { writeText("second"); setExecutable(true) }
        val config = File(base, "proot-path")
        manager.setRuntimeMode(LinuxRuntimeMode.NO_ROOT_PROOT)
        manager.configureProot(first.absolutePath)
        val overwritten = manager.configureProot(" ${second.absolutePath} ")
        assertEquals(second.canonicalPath, overwritten.prootPath)
        assertEquals(second.canonicalPath, overwritten.configuredProotPath)
        assertEquals(second.canonicalPath, config.readText())
        assertEquals(second.canonicalPath, LinuxEnvironmentManager(base, configuredProot = { null }).state.value.prootPath)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { manager.configureProot(File(tempFolder.root, "missing-proot").absolutePath) }
        }
        assertEquals(second.canonicalPath, config.readText())
        // Clearing an invalid/stale configuration must remain possible too.
        config.writeText(File(tempFolder.root, "missing-proot").absolutePath)
        assertTrue(manager.refresh().configuredProotPath != null)
        val cleared = manager.clearProotConfiguration()
        assertEquals(null, cleared.configuredProotPath)
        assertFalse(Files.exists(config.toPath(), NOFOLLOW_LINKS))
        assertEquals(LinuxRuntimeMode.NO_ROOT_PROOT, cleared.runtimeMode)
        assertEquals(manager.findProotBinary()?.absolutePath, cleared.prootPath)
        assertEquals("first", first.readText())
        assertEquals("second", second.readText())
        assertEquals(cleared, manager.clearProotConfiguration())
    }

    @Test
    fun prootConfigurationReplacementAndClearDoNotFollowSymlinks() = runBlocking {
        requireSymlinks()
        val base = tempFolder.newFolder("mode-proot-symlink")
        val binary = File(tempFolder.root, "linked-proot").apply { writeText("binary"); setExecutable(true) }
        val outside = File(tempFolder.root, "keep-config").apply { writeText(binary.canonicalPath) }
        val config = File(base, "proot-path").toPath()
        Files.createSymbolicLink(config, outside.toPath())
        val manager = LinuxEnvironmentManager(base, configuredProot = { null })
        manager.configureProot(binary.absolutePath)
        assertFalse(Files.isSymbolicLink(config))
        assertEquals(binary.canonicalPath, outside.readText())
        Files.delete(config)
        Files.createSymbolicLink(config, outside.toPath())
        manager.clearProotConfiguration()
        assertFalse(Files.exists(config, NOFOLLOW_LINKS))
        assertEquals(binary.canonicalPath, outside.readText())
        assertEquals("binary", binary.readText())
        Files.createSymbolicLink(config, File(tempFolder.root, "missing-config").toPath())
        manager.clearProotConfiguration()
        assertFalse(Files.exists(config, NOFOLLOW_LINKS))
    }

    @Test
    fun explicitRootModeRefusesProotFallbackForEveryUnavailableRootResult() = runBlocking {
        val proot = File(tempFolder.root, "fallback-proot").apply { writeText("runtime"); setExecutable(true) }
        val manager = installedManager("explicit-root-denied", proot)
        manager.setRuntimeMode(LinuxRuntimeMode.ROOT_CHROOT)
        val providers: List<() -> RootBridge?> = listOf(
            { null },
            { fakeRootBridge(false) },
            { modeTestRootBridge(RootOutcome.COMPLETED, 0, "2000\n") },
            { modeTestRootBridge(RootOutcome.COMPLETED, 1, "0\n") },
            { modeTestRootBridge(RootOutcome.TIMED_OUT, 0, "0\n") },
            { throw IllegalStateException("probe failed") },
        )
        val expected = "Root chroot mode is selected, but Root access (uid=0) is unavailable. Grant Root permission or switch to Non-Root (proot) mode in Settings."
        providers.forEach { provider ->
            var launches = 0
            val executor = HostTerminalExecutor({ tempFolder.root }, LocalShellBackend {
                launches++
                FakeManagedProcess()
            }, manager, rootBridgeProvider = provider)
            val request = terminalExecRequest("uname -a && id") { mode = TerminalMode.LINUX }
            val result = executor.exec(request)
            assertFalse(result.isSuccess)
            assertEquals(expected, result.error)
            val error = assertThrows(IllegalStateException::class.java) {
                runBlocking { executor.startSession(request, null) }
            }
            assertEquals(expected, error.message)
            assertEquals(0, launches)
        }
        // Neither failed foreground execution nor failed session creation leaks a container lease.
        manager.remove()
        assertFalse(manager.state.value.installed)
    }

    @Test
    fun explicitRootModeUsesChrootForForegroundAndBackgroundWhenUidIsZero() = runBlocking {
        val proot = File(tempFolder.root, "unused-proot").apply { writeText("runtime"); setExecutable(true) }
        val manager = installedManager("explicit-root-ready", proot)
        val specs = mutableListOf<TerminalStartSpec>()
        var probes = 0
        val executor = HostTerminalExecutor({ tempFolder.root }, LocalShellBackend { spec ->
            specs += spec
            FakeManagedProcess(stayAliveUntilStopped = spec.interactive)
        }, manager, rootBridgeProvider = {
            probes++
            modeTestRootBridge(RootOutcome.COMPLETED, 0, " \n0\n ")
        })
        // A selection persisted by another manager must be refreshed before launching.
        LinuxEnvironmentManager(manager.rootfsDirectory.parentFile!!).setRuntimeMode(LinuxRuntimeMode.ROOT_CHROOT)
        val request = terminalExecRequest("uname -a && id") { mode = TerminalMode.LINUX }
        assertTrue(executor.exec(request).isSuccess)
        val session = executor.startSession(request, "root")
        assertEquals(2, probes)
        assertEquals(2, specs.size)
        assertEquals(specs[0].command, specs[1].command)
        assertTrue(specs.all { it.privileged && it.command.contains("exec chroot") })
        assertTrue(specs.none { it.command.contains(shellSingleQuote(proot.absolutePath)) })
        assertTrue(executor.stopSession(session.sessionId))
    }

    @Test
    fun explicitNonRootModeNeverRequestsAvailableRootAndUsesProotInBothPaths() = runBlocking {
        val proot = File(tempFolder.root, "chosen-proot").apply { writeText("runtime"); setExecutable(true) }
        val manager = installedManager("explicit-proot-ready", proot)
        manager.setRuntimeMode(LinuxRuntimeMode.NO_ROOT_PROOT)
        var providerCalls = 0
        val specs = mutableListOf<TerminalStartSpec>()
        val executor = HostTerminalExecutor({ tempFolder.root }, LocalShellBackend { spec ->
            specs += spec
            FakeManagedProcess(stayAliveUntilStopped = spec.interactive)
        }, manager, rootBridgeProvider = { providerCalls++; fakeRootBridge(true) })
        val request = terminalExecRequest("uname -a && id") { mode = TerminalMode.LINUX }
        assertTrue(executor.exec(request).isSuccess)
        val session = executor.startSession(request, "proot")
        assertEquals(0, providerCalls)
        assertEquals(2, specs.size)
        assertEquals(specs[0].command, specs[1].command)
        assertTrue(specs.all { !it.privileged && it.command.startsWith("exec ${shellSingleQuote(proot.absolutePath)} -r ") })
        assertTrue(specs.none { it.command.contains("exec chroot") || it.command.contains("mount --bind") })
        assertTrue(specs.all { it.environment["PROOT_NO_SECCOMP"] == "1" })
        assertTrue(executor.stopSession(session.sessionId))
    }

    @Test
    fun explicitNonRootModeReportsMissingProotWithoutConsultingRoot(): Unit = runBlocking {
        val manager = installedManager("explicit-proot-missing")
        assumeTrue("This case requires no host proot on PATH", manager.findProotBinary() == null)
        manager.setRuntimeMode(LinuxRuntimeMode.NO_ROOT_PROOT)
        var providerCalls = 0
        var launches = 0
        val executor = HostTerminalExecutor({ tempFolder.root }, LocalShellBackend {
            launches++
            FakeManagedProcess()
        }, manager, rootBridgeProvider = { providerCalls++; fakeRootBridge(true) })
        val expected = "Non-Root (proot) mode is selected, but no executable proot binary is configured. Configure a host proot path or install proot on demand in Settings (Android 10+ W^X may require an executable external binary path)."
        val request = terminalExecRequest("uname -a && id") { mode = TerminalMode.LINUX }
        val result = executor.exec(request)
        assertFalse(result.isSuccess)
        assertEquals(expected, result.error)
        val error = assertThrows(IllegalStateException::class.java) {
            runBlocking { executor.startSession(request, null) }
        }
        assertEquals(expected, error.message)
        assertEquals(0, providerCalls)
        assertEquals(0, launches)
        manager.remove()
    }

    @Test
    fun explicitRootModePropagatesProbeCancellationWithoutLaunching() = runBlocking {
        val manager = installedManager("explicit-root-cancel")
        manager.setRuntimeMode(LinuxRuntimeMode.ROOT_CHROOT)
        val executor = HostTerminalExecutor({ tempFolder.root }, LocalShellBackend { error("Must not launch") }, manager,
            rootBridgeProvider = { throw CancellationException("cancel probe") })
        assertThrows(CancellationException::class.java) {
            runBlocking { executor.exec(terminalExecRequest("true") { mode = TerminalMode.LINUX }) }
        }
        manager.remove()
        assertFalse(manager.state.value.installed)
    }

    private fun modeTestRootBridge(resultOutcome: RootOutcome, resultExitCode: Int, stdout: String) = RootBridge(RootBackend { command ->
        assertEquals("id -u", command)
        object : RootProcess {
            override val rootConfirmed = stdout.trim() == "0"
            override val commandStarted = true
            override val actualExit = true
            override val outcome = resultOutcome
            override val exitCode = resultExitCode
            override val outputTruncated = false
            override fun requestStop() = Unit
            override fun output() = stdout to ""
            override fun close() = Unit
        }
    })

    @Test fun manualLinuxSharesArePerLaunchAndNeverInheritedByRegularRequests() = runBlocking {
        val workspace = tempFolder.newFolder("home").canonicalFile
        val storage = tempFolder.newFolder("public").canonicalFile
        val folder = SharedFolder("手稿", storage.resolve("Writer's docs").apply { mkdir() }.path)
        val store = SharedFolders(tempFolder.root.resolve("manual.json"), { workspace }, { listOf(storage) })
        store.update(null, folder)
        for (root in listOf(false, true)) {
            val binary = tempFolder.newFile("runner-$root").apply { setExecutable(true) }
            val manager = installedManager("private-$root", binary)
            val specs = mutableListOf<TerminalStartSpec>()
            val executor = HostTerminalExecutor({ workspace }, LocalShellBackend { spec ->
                specs += spec
                FakeManagedProcess(stayAliveUntilStopped = spec.interactive)
            }, manager, rootBridgeProvider = { fakeRootBridge(root) })
            val basic = terminalExecRequest("pwd") { mode = TerminalMode.LINUX }
            val manual = store.prepare(basic, folder.directory, folder)
            val id = executor.startSession(manual).sessionId
            assertTrue(executor.exec(manual).isSuccess)
            assertTrue(executor.exec(basic).isSuccess)
            assertEquals(specs.first().command, specs[1].command)
            assertFalse(specs.last().command.contains("/shared/"))
            assertFalse(specs.last().command.contains("Writer"))
            val script = specs.first().command
            assertTrue(script.contains(folder.target))
            if (root) {
                assertTrue(script.startsWith("exec unshare -m sh -c "))
                assertTrue(script.indexOf("mount --make-rprivate /") in 1 until script.indexOf("mount --bind"))
                assertFalse(script.contains("rootfs-mounts-active"))
            } else {
                assertTrue(script.contains(shellSingleQuote(folder.path + ":" + folder.target + "!")))
            }
            assertTrue(executor.stopSession(id))
        }
    }

    /** Optional integration fixture uses the same host start specs as Android, with a temporary BusyBox filesystem. */
    @Test fun isolatedLinuxProcessesReadAndWriteThroughTwoAliases() = runBlocking {
        val executable = System.getenv("THETA_TEST_PROOT")
        assumeTrue("Requires a Linux PRoot and BusyBox fixture", !executable.isNullOrEmpty())
        val workspace = tempFolder.newFolder("manual workspace").canonicalFile
        val storage = tempFolder.newFolder("public").canonicalFile
        val one = SharedFolder("notes", storage.resolve("Editor's notes").apply { mkdir() }.path)
        val two = SharedFolder("参考", storage.resolve("Sources").apply { mkdir() }.path)
        two.directory.resolve("sample").writeText("read through mount")
        val store = SharedFolders(tempFolder.root.resolve("manual.json"), { workspace }, { listOf(storage) })
        store.update(null, one)
        store.update(null, two)
        for (root in listOf(false, true)) {
            val manager = installedManager("shell-$root", File(requireNotNull(executable)))
            val base = manager.rootfsDirectory
            listOf("bin/sh", "bin/cat", "usr/bin/env").forEach { path ->
                val target = base.resolve(path)
                target.parentFile.mkdirs()
                File("/usr/bin/busybox").copyTo(target, overwrite = true).setExecutable(true)
            }
            var spec: TerminalStartSpec? = null
            val executor = HostTerminalExecutor({ workspace }, LocalShellBackend { launch ->
                spec = launch
                FakeManagedProcess(stayAliveUntilStopped = false)
            }, manager, rootBridgeProvider = { fakeRootBridge(root) })
            val request = terminalExecRequest("pwd && cat /shared/参考/sample > result") { mode = TerminalMode.LINUX }
            assertTrue(executor.exec(store.prepare(request, one.directory, one)).isSuccess)
            val launch = requireNotNull(spec)
            assertEquals(root, launch.privileged)
            // Unprivileged Linux user namespaces permit only recursive copies of these system mounts.
            // Start from an already-mounted container. The application still owns all workspace and share mounts.
            val prefix = if (root) listOf("unshare", "-Ur", "-m", "sh", "-ec", buildString {
                append("mount --make-rprivate /\n")
                for (name in listOf("proc", "sys", "dev")) {
                    val target = shellSingleQuote(base.resolve(name).absolutePath)
                    append("mkdir -p $target\nmount --rbind /$name $target\n")
                }
                append("exec \"\$@\"")
            }, "fixture") else emptyList()
            val builder = ProcessBuilder(prefix + listOf("sh", "-c", launch.command)).directory(launch.workingDirectory)
            builder.environment().putAll(launch.environment)
            val process = builder.redirectErrorStream(true).start()
            assertTrue(process.waitFor(15, java.util.concurrent.TimeUnit.SECONDS))
            val output = process.inputStream.bufferedReader().readText()
            assertEquals(output, 0, process.exitValue())
            assertTrue(output, output.lines().contains(one.target))
            val file = one.directory.resolve("result")
            assertEquals("read through mount", file.readText())
            assertTrue(file.delete())
            assertFalse(base.resolve("shared/notes/result").exists())
            assertFalse(linuxMountMarker(base).exists())
            LinuxEnvironmentManager.assertNoRootfsMounts(base)
        }
    }

    @Test fun terminalToolRejectsBeforeRootProbeAndRecordsResolvedRoute() = runBlocking<Unit> {
        val proot = File(tempFolder.root, "plan-proot").apply { writeText("runtime"); setExecutable(true) }
        val manager = installedManager("plan-linux", proot)
        var probes = 0
        var rootAvailable = true
        val starts = mutableListOf<TerminalStartSpec>()
        val executor = HostTerminalExecutor({ tempFolder.root }, LocalShellBackend { spec ->
            starts += spec
            FakeManagedProcess(stayAliveUntilStopped = spec.interactive)
        }, manager, rootBridgeProvider = { probes++; fakeRootBridge(rootAvailable) })
        val tools = terminalBuiltInTools(executor, manager).associateBy { it.id }
        val exec = tools.getValue("terminal_exec")
        val bg = tools.getValue("terminal_bg_manage")
        val risks = mutableListOf<ToolRisk>()
        val deny = ToolEnv("run", "session", "call", false, onProgress = { _, _ -> },
            onApproval = { _, risk -> risks += risk; false })
        fun command(mode: String) = buildJsonObject { put("mode", mode); put("command", "true") }
        val start = buildJsonObject { put("action", "start"); put("command", "true"); put("mode", "linux") }
        for (mode in listOf("root", "shizuku", "linux")) {
            val rejected = exec.call(command(mode), deny)
            assertTrue(rejected.isError)
            assertEquals(ToolEffect.NONE, rejected.effect)
        }
        assertTrue(bg.call(start, deny).isError)
        assertEquals(listOf(ToolRisk.ROOT, ToolRisk.DEVICE_CONTROL, ToolRisk.ROOT, ToolRisk.ROOT), risks)
        assertEquals(0, probes)
        assertTrue(starts.isEmpty())
        fun backend(result: io.github.bytejuno.thetacore.sdk.ToolResult) =
            result.structured!!.jsonObject.getValue("backend").jsonPrimitive.content
        assertEquals("android_shell", backend(exec.call(command("shell"), deny)))
        assertEquals("root_chroot", backend(exec.call(command("linux"), testEnv)))
        assertTrue(starts.last().privileged)
        rootAvailable = false
        assertEquals("proot", backend(exec.call(command("linux"), testEnv)))
        assertFalse(starts.last().privileged)
        assertEquals(2, probes)
        manager.setRuntimeMode(LinuxRuntimeMode.NO_ROOT_PROOT)
        assertEquals("proot", backend(exec.call(command("linux"), deny)))
        assertEquals(2, probes)
        manager.setRuntimeMode(LinuxRuntimeMode.ROOT_CHROOT)
        rootAvailable = true
        val session = bg.call(start, testEnv)
        assertEquals("root_chroot", backend(session))
        val id = session.structured!!.jsonObject.getValue("sessionId").jsonPrimitive.content
        try {
            val write = buildJsonObject { put("action", "write"); put("sessionId", id); put("input", "pwd") }
            risks.clear()
            assertTrue(bg.call(write, deny).isError)
            assertEquals(listOf(ToolRisk.ROOT), risks)
            assertFalse(executor.readSessionOutput(id, 0, 100).output.contains("pwd"))
        } finally { executor.stopSession(id) }
        executor.setRecoverySuspended(true)
        val previousStarts = starts.size
        for (mode in listOf("shell", "root", "shizuku", "linux")) {
            assertTrue(exec.call(command(mode), testEnv).isError)
        }
        assertEquals(previousStarts, starts.size)
        assertEquals(3, probes)
    }

    private fun installedManager(name: String, proot: File? = null): LinuxEnvironmentManager {
        val base = tempFolder.newFolder(name)
        File(base, "rootfs/bin").mkdirs()
        File(base, "rootfs/bin/sh").writeText("shell")
        return LinuxEnvironmentManager(base, configuredProot = { proot })
    }

    private fun fakeRootBridge(available: Boolean) = RootBridge(RootBackend {
        object : RootProcess {
            override val rootConfirmed = available
            override val commandStarted = available
            override val actualExit = true
            override val outcome = if (available) RootOutcome.COMPLETED else RootOutcome.DENIED
            override val exitCode = if (available) 0 else null
            override val outputTruncated = false
            override fun requestStop() = Unit
            override fun output() = (if (available) "0\n" else "") to ""
            override fun close() = Unit
        }
    })

    private fun requireSymlinks() {
        val test = File(tempFolder.root, "symlink-check").toPath()
        try {
            Files.createSymbolicLink(test, Paths.get("missing"))
            Files.delete(test)
        } catch (error: java.nio.file.FileSystemException) {
            if (!System.getProperty("os.name").startsWith("Windows")) throw error
            assumeTrue("Windows account lacks symlink privileges: ${error.message}", false)
        }
    }

    private fun pax(key: String, value: String): String {
        val body = "$key=$value\n"
        var length = body.toByteArray().size + 2
        while (true) {
            val record = "$length $body"
            val actual = record.toByteArray().size
            if (actual == length) return record
            length = actual
        }
    }

    private fun xzArchive(name: String, entries: List<TarEntry>): File {
        val tar = tempFolder.newFile("$name.tar")
        createTar(tar, entries, false)
        val xz = tempFolder.newFile("$name.bin")
        org.tukaani.xz.XZOutputStream(xz.outputStream(), org.tukaani.xz.LZMA2Options(1)).use {
            it.write(tar.readBytes())
        }
        return xz
    }

    @Test fun xzDebianExtractsInsideOnlyTheExpectedDirectory() {
        val dir = "debian-trixie-aarch64"
        val archive = xzArchive("trixie", listOf(
            TarEntry("$dir/", type = '5'),
            TarEntry("$dir/usr/bin/apt-get", content = "apt"),
            TarEntry("$dir/etc/issue", content = "Debian"),
        ))
        val root = tempFolder.newFolder("trixie-root")
        LinuxEnvironmentManager.extractTarArchive(archive, root, dir)
        assertEquals("apt", root.resolve("usr/bin/apt-get").readText())
        assertEquals("Debian", root.resolve("etc/issue").readText())
        assertFalse(root.resolve(dir).exists())
        val original = tempFolder.newFolder("custom-root")
        LinuxEnvironmentManager.extractTarArchive(archive, original)
        assertTrue(original.resolve("$dir/etc/issue").isFile)
    }

    @Test fun xzRejectsUnexpectedDirectoryTraversalAndInvalidTrailer() {
        val dir = "debian-trixie-aarch64"
        val invalid = listOf(TarEntry("other/etc/issue"), TarEntry("$dir/../etc/issue"),
            TarEntry("$dir//absolute"), TarEntry("$dir/bin/tool", type = '1', link = "other/tool"))
        invalid.forEachIndexed { i, entry ->
            val archive = xzArchive("invalid-$i", listOf(entry))
            assertThrows(IOException::class.java) {
                LinuxEnvironmentManager.extractTarArchive(archive, tempFolder.newFolder("rejected-$i"), dir)
            }
        }
        val archive = xzArchive("bad-footer", listOf(TarEntry("$dir/etc/issue", content = "Debian")))
        archive.writeBytes(archive.readBytes().dropLast(5).toByteArray())
        assertThrows(IOException::class.java) {
            LinuxEnvironmentManager.extractTarArchive(archive, tempFolder.newFolder("invalid-trailer"), dir)
        }
    }

    @Test fun xzFailureLeavesInstalledEnvironmentIntact() {
        val file = xzArchive("bad-xz", listOf(TarEntry("etc/issue", content = "replacement")))
        file.writeBytes(file.readBytes().dropLast(2).toByteArray())
        val base = tempFolder.newFolder("previous")
        val previous = base.resolve("rootfs/etc").apply { mkdirs() }.resolve("issue").apply { writeText("old") }
        val manager = LinuxEnvironmentManager(base, ArchiveDownloader { _, dest -> file.copyTo(dest, overwrite = true) })
        assertThrows(IOException::class.java) { runBlocking { manager.installFromUrl("custom", "https://example.org/bad") } }
        assertEquals("old", previous.readText())
        assertFalse(manager.state.value.installing)
    }

    private data class TarEntry(val name: String, val type: Char = '0', val link: String = "", val content: String = "")

    private fun createSampleTarGz(dest: File, files: Map<String, String>) =
        createTar(dest, files.map { (name, content) -> TarEntry(name, content = content) }, true)

    private fun createTar(dest: File, entries: List<TarEntry>, gzip: Boolean) {
        val tarBytes = ByteArrayOutputStream()
        for (entry in entries) {
            val data = entry.content.toByteArray(Charsets.UTF_8)
            val header = ByteArray(512)
            fun text(offset: Int, max: Int, value: String) {
                val bytes = value.toByteArray(Charsets.UTF_8)
                System.arraycopy(bytes, 0, header, offset, minOf(bytes.size, max))
            }
            text(0, 100, entry.name)
            writeOctal(header, 100, 8, 493L)
            writeOctal(header, 124, 12, data.size.toLong())
            for (i in 148 until 156) header[i] = ' '.code.toByte()
            header[156] = entry.type.code.toByte()
            text(157, 100, entry.link)
            text(257, 8, "ustar\u000000")
            writeOctal(header, 148, 7, header.sumOf { it.toInt() and 255 }.toLong())
            header[155] = ' '.code.toByte()
            tarBytes.write(header)
            tarBytes.write(data)
            if (data.size % 512 != 0) tarBytes.write(ByteArray(512 - data.size % 512))
        }
        tarBytes.write(ByteArray(1024))
        FileOutputStream(dest).use { output ->
            if (gzip) GZIPOutputStream(output).use { it.write(tarBytes.toByteArray()) } else output.write(tarBytes.toByteArray())
        }
    }

    private fun writeOctal(buf: ByteArray, offset: Int, length: Int, value: Long) {
        val str = value.toString(8).padStart(length - 1, '0')
        val bytes = str.toByteArray(Charsets.US_ASCII)
        System.arraycopy(bytes, 0, buf, offset, minOf(bytes.size, length - 1))
        buf[offset + length - 1] = 0
    }
}

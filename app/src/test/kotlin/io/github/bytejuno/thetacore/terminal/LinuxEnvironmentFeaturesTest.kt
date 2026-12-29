package io.github.bytejuno.thetacore.terminal

import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LinuxEnvironmentFeaturesTest {
    @get:Rule val temp = TemporaryFolder()

    private fun makeManager(unmount: suspend (File) -> Unit = {}): LinuxEnvironmentManager {
        temp.newFolder("rootfs", "etc").resolve("issue").writeText("Theta 测试\n")
        return LinuxEnvironmentManager(temp.root, ArchiveDownloader { _, file -> file.writeText("wrong") }, unmount)
    }

    @Test fun allPresetsHaveDistinctPinnedChecksums() {
        assertEquals(3, DEFAULT_LINUX_PROFILES.map { it.defaultSha256 }.distinct().size)
        DEFAULT_LINUX_PROFILES.forEach { assertTrue(isValidProotSha256(it.defaultSha256.orEmpty())) }
    }

    @Test fun checksumFailurePreservesPreviousRootAndRejectsOverrides() {
        val manager = makeManager()
        for (profile in DEFAULT_LINUX_PROFILES) {
            assertThrows(IOException::class.java) {
                runBlocking { manager.installFromUrl("custom", " " + profile.defaultArchiveUrl) }
            }
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { manager.installFromUrl(profile.id, profile.defaultArchiveUrl, "1".repeat(64)) }
            }
            assertFalse(manager.state.value.installing)
            assertEquals("Theta 测试\n", File(manager.rootfsDirectory, "etc/issue").readText())
        }
    }

    @Test fun malformedCustomDigestIsRejectedBeforeDownload() {
        val manager = LinuxEnvironmentManager(temp.root, ArchiveDownloader { _, _ -> fail() })
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { manager.installFromUrl("custom", "https://example.invalid/root.tar", "bad") }
        }
    }

    @Test fun readsSmallTextPagesAndEmptyFiles() = runBlocking {
        val manager = makeManager()
        repeat(26) { manager.rootfsDirectory.resolve("file" + it).createNewFile() }
        val first = manager.browse(emptyList())
        val second = manager.browse(emptyList(), 1)
        assertEquals("etc", first.entries.first().name)
        assertTrue(first.more)
        assertFalse(second.more)
        assertEquals(27, (first.entries + second.entries).toSet().size)
        assertEquals("", manager.browse(listOf("file0")).text)
        assertEquals("Theta 测试\n", manager.browse(listOf("etc", "issue")).text)
    }

    @Test fun invalidSegmentsAndPageAreRejected() {
        val manager = makeManager()
        for (bad in listOf("..", ".", "", "../other", "etc/issue", "etc\\issue", "C:", "\u202etest", "\n")) {
            assertThrows(IllegalArgumentException::class.java) { runBlocking { manager.browse(listOf(bad)) } }
        }
        assertThrows(IllegalArgumentException::class.java) { runBlocking { manager.browse(emptyList(), -1) } }
    }

    @Test fun rejectsBinaryOversizeAndMalformedUtf8() {
        val manager = makeManager()
        for (bytes in listOf(byteArrayOf(0), byteArrayOf(0xc3.toByte()), ByteArray(32769) { 65 })) {
            manager.rootfsDirectory.resolve("test").writeBytes(bytes)
            assertThrows(Exception::class.java) { runBlocking { manager.browse(listOf("test")) } }
        }
        manager.rootfsDirectory.resolve("test").writeText("a".repeat(32768))
        assertEquals(32768, runBlocking { manager.browse(listOf("test")) }.text?.length)
    }

    @Test fun linksAreHiddenAndCannotBeOpened() {
        val manager = makeManager()
        val outside = temp.newFolder("outside")
        outside.resolve("file").writeText("outside")
        val root = manager.rootfsDirectory.toPath()
        assumeTrue(runCatching { Files.createSymbolicLink(root.resolve("link"), outside.toPath()) }.isSuccess)
        Files.createSymbolicLink(root.resolve("leaf"), outside.resolve("file").toPath())
        assertEquals(listOf("etc"), runBlocking { manager.browse(emptyList()) }.entries.map { it.name })
        for (path in listOf(listOf("leaf"), listOf("link", "file"), listOf("link"))) {
            assertThrows(IllegalStateException::class.java) { runBlocking { manager.browse(path) } }
        }
    }

    @Test fun runningAndRecoveryStatesBlockReadsAndUnmounts() {
        val manager = makeManager { fail() }
        fun blocked() {
            assertThrows(IllegalStateException::class.java) { runBlocking { manager.browse(emptyList()) } }
            assertThrows(IllegalStateException::class.java) { runBlocking { manager.releaseMounts() } }
        }
        manager.acquireContainer().use { blocked() }
        assertTrue(runBlocking { manager.browse(emptyList()) }.entries.isNotEmpty())
        manager.setRecoverySuspended(true)
        blocked()
    }

    @Test fun staleMountMarkerRequiresExplicitRelease() {
        var calls = 0
        val manager = makeManager { root ->
            calls++
            assertTrue(linuxMountMarker(root).delete())
        }
        linuxMountMarker(manager.rootfsDirectory).createNewFile()
        assertThrows(LinuxMountsActive::class.java) { runBlocking { manager.browse(emptyList()) } }
        assertEquals(0, calls)
        runBlocking { manager.releaseMounts(); manager.releaseMounts() }
        assertEquals(1, calls)
        assertEquals("etc", runBlocking { manager.browse(emptyList()) }.entries.single().name)
    }

    @Test fun failedUnmountDoesNotEnableBrowsing() {
        val manager = makeManager()
        linuxMountMarker(manager.rootfsDirectory).createNewFile()
        assertThrows(IllegalStateException::class.java) { runBlocking { manager.releaseMounts() } }
        assertThrows(LinuxMountsActive::class.java) { runBlocking { manager.browse(emptyList()) } }
    }

    @Test fun packageActionsOnlyTargetKnownManagersAndCheckEveryTool() {
        for (profile in LinuxPackage.entries) {
            assertNull(profile.command(emptySet()))
            assertNull(profile.command(setOf("apk", "apt-get")))
            val apk = profile.command(setOf("apk"))!!
            val apt = profile.command(setOf("apt-get"))!!
            assertTrue(apk.contains("apk add --no-cache "))
            assertTrue(apt.contains("apt-get update && "))
            for (tool in profile.tools) {
                assertTrue(apk.contains("command -v " + tool))
                assertTrue(apt.contains("command -v " + tool))
            }
            assertTrue(profile.missing(profile.tools.toSet()).isEmpty())
        }
    }

    @Test fun existingUvIsKeptAndNoSshServiceIsStarted() {
        assertFalse(LinuxPackage.PYTHON.command(setOf("apk", "uv"))!!.contains("pip install"))
        assertTrue(LinuxPackage.PYTHON.command(setOf("apt-get"))!!.contains("venv /opt/theta-uv"))
        assertEquals(listOf("uv"), LinuxPackage.PYTHON.missing(setOf("python3")))
        assertFalse(LinuxPackage.SSH.command(setOf("apt-get"))!!.contains("server"))
        assertFalse(LinuxPackage.SSH.command(setOf("apk"))!!.contains("server"))
    }

    @Test fun sshServerUsesPackageManagerAndRepresentsInstalledToolsSeparately() {
        val apk = LinuxPackage.SSH_SERVER.command(setOf("apk"))!!
        val apt = LinuxPackage.SSH_SERVER.command(setOf("apt-get"))!!
        assertTrue(apk.contains("apk add --no-cache openssh-server openssh-sftp-server && ssh-keygen -A"))
        assertTrue(apt.contains("ln -T --"))
        assertTrue(apt.contains("exit 101"))
        assertTrue(apt.contains("SYSTEMD_OFFLINE=1 DEBIAN_FRONTEND=noninteractive apt-get install -y openssh-server"))
        assertTrue(apt.indexOf("ln -T --") < apt.indexOf("apt-get install"))
        for (command in listOf(apt, apk)) {
            assertFalse(command.contains("systemctl start"))
            assertFalse(command.contains("rc-service"))
        }
        val manager = makeManager()
        val bin = temp.newFolder("rootfs", "usr", "sbin")
        val clientBin = temp.newFolder("rootfs", "bin")
        clientBin.resolve("ssh").createNewFile()
        clientBin.resolve("ssh-keygen").createNewFile()
        assertEquals(listOf("sshd"), LinuxPackage.SSH_SERVER.missing(manager.refresh().availableTools))
        bin.resolve("sshd").createNewFile()
        assertTrue(LinuxPackage.SSH_SERVER.missing(manager.refresh().availableTools).isEmpty())
    }
}

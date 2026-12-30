package io.github.bytejuno.thetacore.terminal

import io.github.bytejuno.thetacore.agent.transport.SharedHttpClient
import io.github.bytejuno.thetacore.sdk.LinuxEnvironmentInfo
import io.github.bytejuno.thetacore.sdk.linuxEnvironmentInfo
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import org.tukaani.xz.XZInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Preset catalog for on-demand Linux rootfs / toolchain downloads (never bundled in APK). */
internal data class LinuxEnvironmentProfile(
    val id: String,
    val displayName: String,
    val defaultArchiveUrl: String,
    val defaultSha256: String? = null,
    val licenseNotice: String,
    val archiveDirectory: String? = null,
)

internal val DEFAULT_LINUX_PROFILES: List<LinuxEnvironmentProfile> = listOf(
    LinuxEnvironmentProfile(
        id = "alpine-minirootfs",
        displayName = "Alpine Linux Mini Rootfs",
        defaultArchiveUrl = "https://dl-cdn.alpinelinux.org/alpine/v3.21/releases/aarch64/alpine-minirootfs-3.21.3-aarch64.tar.gz",
        defaultSha256 = "ead8a4b37867bd19e7417dd078748e2312c0aea364403d96758d63ea8ff261ea",
        licenseNotice = "Alpine Linux (MIT / GPLv2+ packages); downloaded on demand as independent runtime files.",
    ),
    LinuxEnvironmentProfile(
        id = "debian-toolchain",
        displayName = "Ubuntu Base Userland Toolchain",
        defaultArchiveUrl = "https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz",
        defaultSha256 = "a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2",
        licenseNotice = "Ubuntu userland packages (GPL / MIT and other licenses); downloaded on demand as independent runtime files.",
    ),
    LinuxEnvironmentProfile(
        id = "debian-trixie",
        displayName = "Debian 13 Trixie · ARM64",
        defaultArchiveUrl = "https://github.com/termux/proot-distro/releases/download/v4.29.0/debian-trixie-aarch64-pd-v4.29.0.tar.xz",
        defaultSha256 = "3834a11cbc6496935760bdc20cca7e2c25724d0cd8f5e4926da8fd5ca1857918",
        licenseNotice = "Debian packages (GPL, MIT and other licenses), distributed by Termux proot-distro.",
        archiveDirectory = "debian-trixie-aarch64",
    ),
)

internal fun linuxArchiveProfile(url: String, checksum: String?): String =
    DEFAULT_LINUX_PROFILES.firstOrNull {
        it.defaultArchiveUrl == url.trim() || it.defaultSha256?.equals(checksum, ignoreCase = true) == true
    }?.id ?: "custom"

// Only fixed directory names reach the filesystem. Keep the original root in place, including
// its existing mounts and metadata. An unrecognized archive always uses the custom location.
internal enum class LinuxLocation(val profile: String?, private val directory: String) {
    LEGACY(null, ""),
    ALPINE("alpine-minirootfs", "env-alpine"),
    UBUNTU("debian-toolchain", "env-ubuntu"),
    DEBIAN("debian-trixie", "env-debian"),
    CUSTOM(null, "env-custom");

    fun parent(base: File): File = if (this == LEGACY) base else File(base, directory)

    companion object {
        fun forProfile(id: String): LinuxLocation = entries.firstOrNull { it.profile == id } ?: CUSTOM
    }
}

internal data class LinuxInstallation(
    val location: LinuxLocation,
    val profileId: String,
    val archiveUrl: String?,
    val installedAt: Long?,
    val distribution: LinuxLocation = location,
)

internal enum class LinuxRuntimeMode { AUTO, ROOT_CHROOT, NO_ROOT_PROOT }

internal fun isValidProotSha256(value: String): Boolean = value.matches(Regex("[0-9a-fA-F]{64}"))

internal data class LinuxEnvironmentState(
    val installed: Boolean = false,
    val installations: List<LinuxInstallation> = emptyList(),
    val selected: LinuxLocation = LinuxLocation.LEGACY,
    val profileId: String? = null,
    val rootfsPath: String? = null,
    val archiveUrl: String? = null,
    val availableTools: Set<String> = emptySet(),
    val installing: Boolean = false,
    val progressMessage: String? = null,
    val lastError: String? = null,
    val recoverySuspended: Boolean = false,
    val prootPath: String? = null,
    val runtimeMode: LinuxRuntimeMode = LinuxRuntimeMode.AUTO,
    val configuredProotPath: String? = null,
) {
    val active: LinuxInstallation? get() = installations.firstOrNull { it.location == selected }

    fun replacementFor(profile: String): LinuxInstallation? =
        installations.singleOrNull { it.distribution == LinuxLocation.forProfile(profile) }

    fun toSdkInfo(): LinuxEnvironmentInfo = linuxEnvironmentInfo(
        installed = installed,
        profile = profileId,
        rootfsPath = rootfsPath,
        availableTools = availableTools,
        recoverySuspended = recoverySuspended,
    )
}

internal fun interface ArchiveDownloader {
    suspend fun download(url: String, destination: File)
}

internal class HttpArchiveDownloader(client: OkHttpClient = SharedHttpClient.instance) : ArchiveDownloader {
    // Keep the shared connection pool, dispatcher, proxy and interceptors; archives may redirect.
    private val client = client.newBuilder().followRedirects(true).followSslRedirects(true)
        .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build()
    override suspend fun download(url: String, destination: File): Unit = withContext(Dispatchers.IO) {
        val parsed = URL(url)
        val scheme = parsed.protocol.lowercase()
        require(scheme == "https" || scheme == "http" || scheme == "file") {
            "Unsupported archive URL scheme: $scheme"
        }
        destination.parentFile?.mkdirs()
        if (scheme == "file") {
            File(parsed.toURI()).inputStream().use { input ->
                FileOutputStream(destination).use { output -> input.copyTo(output) }
            }
            return@withContext
        }
        coroutineScope<Unit> {
            val call = client.newCall(Request.Builder().url(url).header("User-Agent", "Theta-LinuxEnv/1.0").build())
            val cancellation = launch(start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) throw IOException("Download failed with HTTP ${response.code} for $url")
                    response.body.byteStream().use { input ->
                        FileOutputStream(destination).use { output -> input.copyTo(output) }
                    }
                }
            } finally {
                cancellation.cancel()
            }
        }
    }
}

/**
 * Manages on-demand download, extraction, inspection, and removal of a local Linux rootfs / toolchain.
 * Large rootfs archives are never bundled in the initial APK; they are fetched on demand into `files/linux-env/`.
 */
internal class LinuxEnvironmentManager(
    private val baseDir: File,
    private val downloader: ArchiveDownloader = HttpArchiveDownloader(),
    private val unmountRootfs: suspend (File) -> Unit = { assertNoRootfsMounts(it) },
    private val configuredProot: () -> File? = { System.getenv("THETA_PROOT_PATH")?.let(::File) },
) {
    private val mutex = Mutex()
    private val rootfsDir: File get() = File(state.value.selected.parent(baseDir), "rootfs")
    private val runtimeDir = File(baseDir, "runtime")
    private val usageLock = Any()
    private var activeContainers = 0
    private var replacingRootfs = false

    fun acquireContainer(expected: LinuxInstallation? = null): AutoCloseable = synchronized(usageLock) {
        check(expected == null || expected == state.value.active) { "Linux selection changed. Review again." }
        check(!replacingRootfs) { "Linux rootfs is being removed or replaced" }
        activeContainers++
        val released = java.util.concurrent.atomic.AtomicBoolean()
        AutoCloseable { synchronized(usageLock) { if (released.compareAndSet(false, true)) activeContainers-- } }
    }

    private suspend fun <T> mutateRootfs(block: suspend () -> T): T {
        synchronized(usageLock) {
            check(activeContainers == 0) { "Stop active Linux commands and sessions before removing or replacing rootfs" }
            replacingRootfs = true
        }
        try { return block() } finally { synchronized(usageLock) { replacingRootfs = false } }
    }

    private suspend fun deleteInstalledRootfs(rootfsDir: File) {
        if (Files.exists(rootfsDir.toPath(), NOFOLLOW_LINKS)) {
            check(Files.isDirectory(rootfsDir.toPath(), NOFOLLOW_LINKS))
            unmountRootfs(rootfsDir)
            check(!Files.exists(linuxMountMarker(rootfsDir).toPath(), NOFOLLOW_LINKS)) {
                "Rootfs mount cleanup has not been confirmed"
            }
            assertNoRootfsMounts(rootfsDir)
            deleteTreeNoFollow(rootfsDir.toPath())
        }
    }

    fun findProotBinary(): File? = sequenceOf(configuredProot(), readProotConfiguration(), File(runtimeDir, "proot"))
        .plus((System.getenv("PATH") ?: "").split(File.pathSeparator).filter { it.isNotBlank() }
            .map { File(it, "proot") }).filterNotNull().firstOrNull { it.isFile && it.canExecute() }

    private fun readConfiguredProotPath(): String? = runCatching {
        File(baseDir, "proot-path").takeIf { it.isFile }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun readProotConfiguration(): File? = readConfiguredProotPath()?.let(::File)

    private fun readRuntimeMode(): LinuxRuntimeMode = runCatching {
        LinuxRuntimeMode.valueOf(File(baseDir, "runtime-mode").readText().trim())
    }.getOrDefault(LinuxRuntimeMode.AUTO)

    // Replace the configuration entry itself, never write through an existing symlink.
    private fun writeConfiguration(name: String, value: String, parent: File = baseDir) {
        Files.createDirectories(parent.toPath())
        val staging = Files.createTempFile(parent.toPath(), "$name-", ".tmp")
        try {
            Files.write(staging, value.toByteArray(Charsets.UTF_8))
            Files.move(staging, File(parent, name).toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(staging)
        }
    }

    suspend fun setRuntimeMode(mode: LinuxRuntimeMode): LinuxEnvironmentState = mutex.withLock {
        withContext(Dispatchers.IO) {
            writeConfiguration("runtime-mode", mode.name)
            refresh()
        }
    }

    suspend fun clearProotConfiguration(): LinuxEnvironmentState = mutex.withLock {
        withContext(Dispatchers.IO) {
            Files.deleteIfExists(File(baseDir, "proot-path").toPath())
            refresh()
        }
    }

    suspend fun configureProot(path: String): LinuxEnvironmentState = mutex.withLock {
        withContext(Dispatchers.IO) {
            require(path.isNotBlank()) { "proot path must be an executable host binary" }
            val file = File(path.trim()).canonicalFile
            require(file.isFile && file.canExecute()) { "proot path must be an executable host binary" }
            writeConfiguration("proot-path", file.absolutePath)
            refresh()
        }
    }

    fun prootTemporaryDirectory(): File = File(baseDir, "proot-tmp").also { Files.createDirectories(it.toPath()) }

    suspend fun installProot(url: String, expectedSha256: String): LinuxEnvironmentState = mutex.withLock {
        check(!mutableState.value.recoverySuspended) { "Linux runtime installation is suspended in crash recovery mode" }
        require(isValidProotSha256(expectedSha256)) { "A valid proot SHA-256 is required" }
        withContext(Dispatchers.IO) {
            Files.createDirectories(runtimeDir.toPath())
            val staging = Files.createTempFile(runtimeDir.toPath(), "proot-", ".download").toFile()
            try {
                downloader.download(url, staging)
                check(sha256Hex(staging).equals(expectedSha256, ignoreCase = true)) { "proot SHA-256 mismatch" }
                setTarPermissions(staging, 493L)
                Files.move(staging.toPath(), File(runtimeDir, "proot").toPath(), StandardCopyOption.REPLACE_EXISTING)
            } finally { Files.deleteIfExists(staging.toPath()) }
        }
        refresh()
    }

    private val mutableState = MutableStateFlow(loadInitialState())
    val state: StateFlow<LinuxEnvironmentState> = mutableState.asStateFlow()

    val rootfsDirectory: File get() = rootfsDir

    fun setRecoverySuspended(suspended: Boolean) {
        mutableState.value = mutableState.value.copy(recoverySuspended = suspended)
    }

    fun refresh(): LinuxEnvironmentState = synchronized(usageLock) {
        if (replacingRootfs) return mutableState.value
        val current = mutableState.value
        val reloaded = loadInitialState().copy(
            installing = current.installing,
            progressMessage = current.progressMessage,
            lastError = current.lastError,
            recoverySuspended = current.recoverySuspended,
        )
        mutableState.value = reloaded
        reloaded
    }

    fun info(): LinuxEnvironmentInfo = mutableState.value.toSdkInfo()

    /**
     * Resolves an executable inside the installed Linux rootfs (e.g. `python3`, `node`, `sh`)
     * or returns `null` when not installed in rootfs.
     */
    fun findToolBinary(name: String): File? {
        if (!mutableState.value.installed || mutableState.value.recoverySuspended) return null
        val candidates = listOf(
            File(rootfsDir, "usr/bin/$name"),
            File(rootfsDir, "bin/$name"),
            File(rootfsDir, "usr/local/bin/$name"),
            File(rootfsDir, "sbin/$name"),
            File(rootfsDir, "usr/sbin/$name"),
        )
        return candidates.firstOrNull { Files.exists(it.toPath(), NOFOLLOW_LINKS) && !Files.isDirectory(it.toPath(), NOFOLLOW_LINKS) }
    }

    fun buildEnvironmentOverrides(): Map<String, String> = linkedMapOf(
        "PATH" to "/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "HOME" to "/root", "TERM" to "xterm-256color", "LANG" to "C.UTF-8", "TMPDIR" to "/tmp",
    )

    suspend fun installFromUrl(
        profileId: String,
        archiveUrl: String,
        expectedSha256: String? = null,
        expectedInstallations: List<LinuxInstallation> = state.value.installations,
    ): LinuxEnvironmentState = mutex.withLock {
        if (mutableState.value.recoverySuspended) {
            throw IllegalStateException("Linux environment installation is suspended in crash recovery mode")
        }
        val cleanProfile = profileId.trim().ifEmpty { "custom" }
        val cleanUrl = archiveUrl.trim()
        require(cleanUrl.isNotEmpty()) { "Archive URL must not be blank" }
        val preset = DEFAULT_LINUX_PROFILES.firstOrNull { it.defaultArchiveUrl == cleanUrl }
        val supplied = expectedSha256?.trim()?.takeIf { it.isNotEmpty() }
        require(supplied == null || isValidProotSha256(supplied)) { "Invalid archive SHA-256" }
        val pinned = preset?.defaultSha256
        require(pinned == null || supplied == null || pinned.equals(supplied, true)) { "Unexpected preset SHA-256" }
        val checksum = pinned ?: supplied

        mutableState.value = mutableState.value.copy(
            installing = true,
            progressMessage = "Downloading $cleanProfile…",
            lastError = null,
        )
        val stagingFile = File(baseDir, "download-${System.currentTimeMillis()}.tar.gz")
        val stagingRoot = File(baseDir, "rootfs-staging-${System.currentTimeMillis()}")
        try {
            withContext(Dispatchers.IO) {
                baseDir.mkdirs()
                downloader.download(cleanUrl, stagingFile)
                checksum?.let { expected ->
                    val actual = sha256Hex(stagingFile)
                    if (!actual.equals(expected, ignoreCase = true)) {
                        throw IOException("Archive SHA-256 mismatch: expected $expected, got $actual")
                    }
                }
                mutableState.value = mutableState.value.copy(progressMessage = "Extracting $cleanProfile…")
                stagingRoot.mkdirs()
                // Mirrors must carry the exact pinned digest to use the same archive layout.
                val layout = DEFAULT_LINUX_PROFILES.firstOrNull {
                    it.defaultSha256?.equals(checksum, ignoreCase = true) == true
                }
                extractTarArchive(stagingFile, stagingRoot, layout?.archiveDirectory)
                if (layout?.archiveDirectory != null &&
                    !Files.isRegularFile(safeArchivePath(stagingRoot.toPath().toRealPath(), "usr/bin/apt-get"), NOFOLLOW_LINKS)
                ) throw IOException("Incomplete Debian archive")
                prepareRootfs(stagingRoot)
                mutateRootfs {
                    check(!state.value.recoverySuspended)
                    val before = loadInitialState()
                    check(before.installations == expectedInstallations) { "Linux installations changed. Review again." }
                    val id = layout?.id ?: cleanProfile
                    val previous = before.replacementFor(id)
                    val location = previous?.location ?: LinuxLocation.forProfile(id)
                    val parent = location.parent(baseDir)
                    Files.createDirectories(parent.toPath())
                    check(Files.isDirectory(parent.toPath(), NOFOLLOW_LINKS))
                    val target = File(parent, "rootfs")
                    if (previous != null) {
                        deleteInstalledRootfs(target)
                    } else {
                        check(!Files.exists(target.toPath(), NOFOLLOW_LINKS)) { "Unexpected Linux root directory" }
                    }
                    Files.move(stagingRoot.toPath(), target.toPath())
                    writeMetadata(parent, id, cleanUrl)
                    select(location)
                }
            }
        } catch (cancelled: CancellationException) {
            mutableState.value = mutableState.value.copy(installing = false, progressMessage = null)
            throw cancelled
        } catch (error: Exception) {
            mutableState.value = mutableState.value.copy(
                installing = false,
                progressMessage = null,
                lastError = error.message ?: error.javaClass.simpleName,
            )
            throw error
        } finally {
            runCatching { stagingFile.delete() }
            runCatching { deleteTreeNoFollow(stagingRoot.toPath()) }
        }
    }

    private fun select(location: LinuxLocation): LinuxEnvironmentState {
        writeConfiguration("selected-root", location.name)
        return publishInstallations()
    }

    private fun publishInstallations(): LinuxEnvironmentState {
        val updated = loadInitialState().copy(recoverySuspended = state.value.recoverySuspended)
        mutableState.value = updated
        return updated
    }

    private fun checkedRoot(installation: LinuxInstallation): File {
        check(!state.value.recoverySuspended)
        check(readInstallation(installation.location) == installation) { "Linux installation changed. Review again." }
        return File(installation.location.parent(baseDir), "rootfs")
    }

    suspend fun activate(installation: LinuxInstallation): LinuxEnvironmentState = mutex.withLock {
        withContext(Dispatchers.IO) {
            mutateRootfs {
                checkedRoot(installation)
                select(installation.location)
            }
        }
    }

    suspend fun releaseMounts(installation: LinuxInstallation = checkNotNull(state.value.active)) = mutex.withLock {
        withContext(Dispatchers.IO) {
            mutateRootfs {
                val root = checkedRoot(installation)
                if (Files.exists(linuxMountMarker(root).toPath(), NOFOLLOW_LINKS)) unmountRootfs(root)
                check(!Files.exists(linuxMountMarker(root).toPath(), NOFOLLOW_LINKS))
                assertNoRootfsMounts(root)
            }
        }
    }

    suspend fun browse(
        path: List<String>,
        page: Int = 0,
        installation: LinuxInstallation = checkNotNull(state.value.active),
    ): LinuxFilePage = mutex.withLock {
        withContext(Dispatchers.IO) {
            // Browsing never changes the terminal selection or implicitly unmounts a root.
            mutateRootfs {
                val root = checkedRoot(installation)
                if (Files.exists(linuxMountMarker(root).toPath(), NOFOLLOW_LINKS)) throw LinuxMountsActive()
                assertNoRootfsMounts(root)
                readLinuxPage(root.toPath(), path, page)
            }
        }
    }

    suspend fun remove(expected: LinuxInstallation? = state.value.active): LinuxEnvironmentState = mutex.withLock {
        withContext(Dispatchers.IO) {
            mutateRootfs {
                check(expected == state.value.active) { "Linux selection changed. Review again." }
                if (expected != null) {
                    val root = checkedRoot(expected)
                    deleteInstalledRootfs(root)
                    Files.deleteIfExists(File(root.parentFile, "metadata.json").toPath())
                }
                // Never redirect subsequent commands to another distribution implicitly.
                publishInstallations()
            }
        }
    }

    private fun loadInitialState(): LinuxEnvironmentState {
        val installations = LinuxLocation.entries.mapNotNull(::readInstallation)
        val selection = File(baseDir, "selected-root")
        val selected = if (Files.isRegularFile(selection.toPath(), NOFOLLOW_LINKS)) {
            runCatching { LinuxLocation.valueOf(selection.readText().trim()) }.getOrNull()
        } else null
        val location = selected ?: LinuxLocation.LEGACY
        val active = installations.firstOrNull { it.location == location }
        val root = File(location.parent(baseDir), "rootfs")
        return LinuxEnvironmentState(
            installed = active != null,
            installations = installations,
            selected = location,
            profileId = active?.profileId,
            rootfsPath = if (active != null) root.absolutePath else null,
            archiveUrl = active?.archiveUrl,
            availableTools = if (active != null) discoverTools(root) else emptySet(),
            prootPath = findProotBinary()?.absolutePath,
            runtimeMode = readRuntimeMode(),
            configuredProotPath = readConfiguredProotPath(),
        )
    }

    private fun discoverTools(root: File): Set<String> {
        val found = linkedSetOf<String>()
        val probeNames = listOf(
            "sh", "ash", "bash", "busybox", "python3", "python", "node", "npm",
            "uv", "ssh", "ssh-keygen", "sshd", "apk", "apt-get", "git", "curl", "wget", "tar", "gzip", "awk", "sed", "grep", "jq", "proot",
        )
        val binDirs = listOf("usr/local/bin", "usr/bin", "bin", "usr/sbin", "sbin")
            .map { File(root, it) }
            .filter { it.isDirectory }
        for (name in probeNames) {
            if (binDirs.any { Files.exists(File(it, name).toPath(), NOFOLLOW_LINKS) }) {
                found += name
            }
        }
        return found
    }

    private fun readInstallation(location: LinuxLocation): LinuxInstallation? {
        val parent = location.parent(baseDir)
        val root = File(parent, "rootfs")
        if (!Files.isDirectory(parent.toPath(), NOFOLLOW_LINKS) ||
            !Files.isDirectory(root.toPath(), NOFOLLOW_LINKS) || root.list().isNullOrEmpty()
        ) return null
        val metadata = File(parent, "metadata.json")
        val parsed = runCatching {
            if (!Files.isRegularFile(metadata.toPath(), NOFOLLOW_LINKS)) return@runCatching null
            val obj = Json.parseToJsonElement(metadata.readText(Charsets.UTF_8)).jsonObject
            val profile = obj["profileId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return@runCatching null
            val url = obj["archiveUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            // Older custom downloads inherited whichever preset was selected. Trust the original
            // URL for those records, and the verified target on subsequent reinstalls.
            val distribution = when {
                location != LinuxLocation.LEGACY -> location
                obj["distribution"]?.jsonPrimitive?.contentOrNull != null ->
                    LinuxLocation.forProfile(obj.getValue("distribution").jsonPrimitive.content)
                else -> LinuxLocation.forProfile(linuxArchiveProfile(url.orEmpty(), null))
            }
            LinuxInstallation(location, profile, url, obj["installedAtMillis"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(), distribution)
        }.getOrNull()
        return parsed ?: if (location == LinuxLocation.LEGACY) LinuxInstallation(location, "local", null, null, LinuxLocation.CUSTOM) else null
    }

    private fun writeMetadata(parent: File, profileId: String, archiveUrl: String) {
        val payload = buildJsonObject {
            put("profileId", profileId)
            put("distribution", LinuxLocation.forProfile(profileId).profile ?: "custom")
            put("archiveUrl", archiveUrl)
            put("installedAtMillis", System.currentTimeMillis())
        }.toString()
        writeConfiguration("metadata.json", payload, parent)
    }

    companion object {
        internal fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buf = ByteArray(16_384)
                while (true) {
                    val count = input.read(buf)
                    if (count < 0) break
                    digest.update(buf, 0, count)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }

        /**
         * Streaming TAR extractor for plain, gzip and XZ input (USTAR + POSIX).
         * Safely rejects path traversal entries (`..`) outside [destDir].
         */
        internal fun extractTarArchive(
            archiveFile: File,
            destDir: File,
            archiveDirectory: String? = null,
            linkCreator: (Path, Path) -> Unit = { destination, source -> Files.createLink(destination, source) },
        ) {
            Files.createDirectories(destDir.toPath())
            val root = destDir.toPath().toRealPath()
            val hardLinks = linkedMapOf<Path, String>()
            val directoryModes = linkedMapOf<Path, Long>()
            BufferedInputStream(FileInputStream(archiveFile)).use { raw ->
                raw.mark(6)
                val magic = ByteArray(6)
                val count = readFully(raw, magic)
                raw.reset()
                val input = when {
                    count >= 2 && magic[0] == 0x1f.toByte() && magic[1] == 0x8b.toByte() -> GZIPInputStream(raw)
                    magic.contentEquals(org.tukaani.xz.XZ.HEADER_MAGIC) -> XZInputStream(raw, 96 * 1024)
                    else -> raw
                }
                input.use { stream ->
                    val header = ByteArray(512)
                    var longName: String? = null
                    var longLink: String? = null
                    val globalPax = mutableMapOf<String, String>()
                    val localPax = mutableMapOf<String, String>()
                    while (true) {
                        val read = readFully(stream, header)
                        if (read == 0) break
                        if (read < 512) throw IOException("Truncated TAR header")
                        if (header.all { it == 0.toByte() }) break
                        val checksum = parseTarOctal(header, 148, 8)
                        val actual = header.indices.sumOf { if (it in 148..155) 32L else (header[it].toInt() and 255).toLong() }
                        if (checksum != actual) throw IOException("Invalid TAR checksum")
                        val type = header[156].toInt().toChar()
                        val headerSize = parseTarOctal(header, 124, 12)
                        if (type in listOf('L', 'K', 'x', 'g')) {
                            if (headerSize !in 0..1_048_576L) throw IOException("Oversized TAR extension")
                            val bytes = ByteArray(headerSize.toInt())
                            if (readFully(stream, bytes) != bytes.size) throw IOException("Truncated TAR extension")
                            when (type) {
                                'L' -> longName = bytes.toString(Charsets.UTF_8).trimEnd('\u0000')
                                'K' -> longLink = bytes.toString(Charsets.UTF_8).trimEnd('\u0000')
                                'x' -> localPax.putAll(parsePax(bytes))
                                'g' -> globalPax.putAll(parsePax(bytes))
                            }
                            skipTarPadding(stream, headerSize)
                            continue
                        }
                        val pax = globalPax + localPax
                        val rawName = parseTarString(header, 0, 100)
                        val prefix = parseTarString(header, 345, 155)
                        val fullName = pax["path"] ?: longName ?: if (prefix.isEmpty()) rawName else "$prefix/$rawName"
                        val name = archiveRelativePath(fullName, archiveDirectory)
                        val link = pax["linkpath"] ?: longLink ?: parseTarString(header, 157, 100)
                        val size = pax["size"]?.let { it.toLongOrNull() ?: throw IOException("Invalid PAX size") } ?: headerSize
                        if (size < 0) throw IOException("Negative TAR size")
                        val mode = parseTarOctal(header, 100, 8)
                        longName = null
                        longLink = null
                        localPax.clear()
                        val target = safeArchivePath(root, name)
                        if (target == root) {
                            if (type != '5') throw IOException("TAR entry replaces root directory")
                            skipBytes(stream, size)
                        } else {
                            // Never open an existing leaf symlink (including dangling absolute links).
                            if (Files.isSymbolicLink(target)) throw IOException("TAR entry overwrites symbolic link: $name")
                            Files.createDirectories(target.parent)
                            hardLinks.remove(target)
                            directoryModes.remove(target)
                            when (type) {
                                '5' -> {
                                    Files.createDirectories(target)
                                    directoryModes[target] = mode
                                    skipBytes(stream, size)
                                }
                                '0', '\u0000' -> {
                                    // Unlink first: a prior hard link must not redirect writes to another entry.
                                    Files.deleteIfExists(target)
                                    FileOutputStream(target.toFile()).use { copyExact(stream, it, size) }
                                    setTarPermissions(target.toFile(), mode)
                                }
                                '2' -> {
                                    if (link.isEmpty()) throw IOException("Empty TAR symbolic link")
                                    Files.deleteIfExists(target)
                                    Files.createSymbolicLink(target, java.nio.file.Paths.get(link))
                                    skipBytes(stream, size)
                                }
                                '1' -> {
                                    val relativeLink = archiveRelativePath(link, archiveDirectory)
                                    safeArchivePath(root, relativeLink)
                                    Files.deleteIfExists(target)
                                    hardLinks[target] = relativeLink
                                    skipBytes(stream, size)
                                }
                                else -> skipBytes(stream, size) // Device nodes are supplied by bind mounts.
                            }
                        }
                        skipTarPadding(stream, size)
                    }
                    // Validate the XZ footer even if the TAR end marker precedes the last block.
                    if (stream is XZInputStream) {
                        val padding = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = stream.read(padding)
                            if (n < 0) break
                            total += n
                            if (total > 1024 * 1024 || (0 until n).any { padding[it] != 0.toByte() }) {
                                throw IOException("Invalid trailing TAR data")
                            }
                        }
                    }
                }
            }
            while (hardLinks.isNotEmpty()) {
                var progress = false
                val iterator = hardLinks.iterator()
                while (iterator.hasNext()) {
                    val (destination, name) = iterator.next()
                    val source = safeArchivePath(root, name)
                    safeArchivePath(root, root.relativize(destination).toString().replace(File.separatorChar, '/'))
                    if (Files.isSymbolicLink(source)) throw IOException("TAR hard link targets symbolic link: $name")
                    if (!Files.isRegularFile(source, NOFOLLOW_LINKS)) continue
                    createHardLinkOrCopy(destination, source, linkCreator)
                    iterator.remove()
                    progress = true
                }
                if (!progress) throw IOException("Unresolved TAR hard links: ${hardLinks.values}")
            }
            directoryModes.entries.sortedByDescending { it.key.nameCount }.forEach { (path, mode) ->
                safeArchivePath(root, root.relativize(path).toString().replace(File.separatorChar, '/'))
                if (Files.isSymbolicLink(path)) throw IOException("TAR directory replaced by symbolic link")
                setTarPermissions(path.toFile(), mode)
            }
        }

        private fun createHardLinkOrCopy(
            destination: Path,
            source: Path,
            linkCreator: (Path, Path) -> Unit,
        ) {
            try {
                linkCreator(destination, source)
            } catch (error: Exception) {
                val linkRestricted = error is AccessDeniedException ||
                    error is UnsupportedOperationException ||
                    error is SecurityException ||
                    (error is FileSystemException && error !is FileAlreadyExistsException && error !is NoSuchFileException)
                if (!linkRestricted) throw error
                // Android SELinux (untrusted_app) denies link(2) with EACCES inside app data directories.
                // Fall back to copying the verified regular file while preserving permissions.
                Files.newInputStream(source, NOFOLLOW_LINKS).use { input ->
                    FileOutputStream(destination.toFile()).use { output -> input.copyTo(output) }
                }
                copyFilePermissions(source, destination)
            }
        }

        private fun copyFilePermissions(source: Path, destination: Path) {
            val srcPosix = Files.getFileAttributeView(source, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
            val dstPosix = Files.getFileAttributeView(destination, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
            if (srcPosix != null && dstPosix != null) {
                dstPosix.setPermissions(srcPosix.readAttributes().permissions())
            } else if (source.toFile().canExecute()) {
                destination.toFile().setExecutable(true, false)
            }
        }

        private fun archiveRelativePath(name: String, directory: String?): String {
            if (directory == null) return name
            if (name == directory || name == "$directory/") return "."
            if (!name.startsWith("$directory/")) throw IOException("Unexpected top-level TAR entry")
            val relative = name.removePrefix("$directory/")
            if (".." in relative.split('/')) throw IOException("Invalid nested TAR entry")
            return relative
        }

        private fun safeArchivePath(root: Path, name: String): Path {
            if (name.isEmpty() || name.startsWith("/") || name.contains('\\') || Regex("^[A-Za-z]:").containsMatchIn(name)) {
                throw IOException("Unsafe TAR path: $name")
            }
            val target = root.resolve(name).normalize()
            if (!target.startsWith(root)) throw IOException("TAR entry escapes rootfs directory: $name")
            // Resolve the parent only: link targets themselves may be absolute container paths.
            if (target != root) {
                // Resolve the nearest existing parent, including links left unresolved by
                // File.canonicalFile on Windows. Missing directories are created later.
                var parent = target.parent
                while (parent != root && Files.notExists(parent, NOFOLLOW_LINKS)) parent = parent.parent
                if (parent != root && !parent.toRealPath().startsWith(root)) {
                    throw IOException("TAR symbolic link parent escapes rootfs directory: $name")
                }
            }
            return target
        }

        private fun parsePax(bytes: ByteArray): Map<String, String> {
            val fields = mutableMapOf<String, String>()
            var offset = 0
            while (offset < bytes.size) {
                val space = (offset until bytes.size).firstOrNull { bytes[it] == 32.toByte() }
                    ?: throw IOException("Invalid PAX record")
                val length = String(bytes, offset, space - offset, Charsets.US_ASCII).toIntOrNull()
                    ?: throw IOException("Invalid PAX length")
                if (length <= space - offset + 1 || length > bytes.size - offset || bytes[offset + length - 1] != 10.toByte()) {
                    throw IOException("Truncated PAX record")
                }
                val record = String(bytes, space + 1, offset + length - space - 2, Charsets.UTF_8)
                val separator = record.indexOf('=')
                if (separator <= 0) throw IOException("Invalid PAX field")
                fields[record.substring(0, separator)] = record.substring(separator + 1)
                offset += length
            }
            return fields
        }

        internal fun setTarPermissions(file: File, mode: Long) {
            // Android forbids getFileStore even though its POSIX attribute view is supported.
            if (Files.getFileAttributeView(file.toPath(), java.nio.file.attribute.PosixFileAttributeView::class.java, NOFOLLOW_LINKS) != null) {
                val symbols = "rwxrwxrwx".mapIndexed { index, char -> if (mode and (1L shl (8 - index)) != 0L) char else '-' }.joinToString("")
                Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString(symbols))
                // Preserve sticky bit for shared temporary directories, but never restore setuid/setgid.
                if (mode and 512L != 0L) Files.setAttribute(file.toPath(), "unix:mode", (mode and 1023L).toInt())
            } else if (mode and 73L != 0L) {
                file.setExecutable(true, false)
            }
        }

        internal fun prepareRootfs(directory: File) {
            val root = directory.toPath().toRealPath()
            listOf("etc", "proc", "sys", "dev", "dev/pts", "tmp", "workspace", "root").forEach { name ->
                val target = safeArchivePath(root, name)
                if (Files.isSymbolicLink(target)) throw IOException("Unsafe rootfs mount directory: $name")
                Files.createDirectories(target)
            }
            val resolv = safeArchivePath(root, "etc/resolv.conf")
            // A host-visible absolute link is not a working resolver inside a new container.
            val valid = if (Files.isSymbolicLink(resolv)) {
                val link = Files.readSymbolicLink(resolv)
                val resolved = (if (link.isAbsolute) root.resolve(link.toString().trimStart('/')) else resolv.parent.resolve(link)).normalize()
                resolved.startsWith(root) && resolved.toFile().canonicalFile.toPath().startsWith(root) && Files.isRegularFile(resolved)
            } else Files.isRegularFile(resolv)
            if (!valid) {
                Files.deleteIfExists(resolv)
                Files.write(resolv, "nameserver 8.8.8.8\nnameserver 1.1.1.1\n".toByteArray())
            }
            setTarPermissions(root.resolve("tmp").toFile(), 1023L)
        }

        internal fun deleteTreeNoFollow(path: Path) {
            if (!Files.exists(path, NOFOLLOW_LINKS)) return
            if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
                val permissions = Files.getFileAttributeView(path, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)
                if (permissions != null) {
                    permissions.setPermissions(permissions.readAttributes().permissions() + setOf(
                        PosixFilePermission.OWNER_READ,
                        PosixFilePermission.OWNER_WRITE,
                        PosixFilePermission.OWNER_EXECUTE,
                    ))
                } else {
                    path.toFile().setWritable(true, true)
                }
                Files.newDirectoryStream(path).use { children -> children.forEach { deleteTreeNoFollow(it) } }
            }
            Files.delete(path)
        }

        internal fun assertNoRootfsMounts(root: File) {
            val mounts = File("/proc/mounts")
            if (!mounts.isFile) {
                check(System.getProperty("os.name", "").orEmpty().startsWith("Windows")) { "Cannot verify rootfs mounts" }
                return
            }
            val prefix = root.canonicalPath
            val mounted = mounts.readLines().mapNotNull { line ->
                line.split(' ').getOrNull(1)?.let { encoded ->
                    Regex("\\\\([0-7]{3})").replace(encoded) { it.groupValues[1].toInt(8).toChar().toString() }
                }
            }.filter { it == prefix || it.startsWith("$prefix/") }
            check(mounted.isEmpty()) { "Refusing to delete mounted rootfs: $mounted" }
        }

        private fun parseTarString(buf: ByteArray, offset: Int, length: Int): String {
            var end = offset
            val limit = offset + length
            while (end < limit && buf[end] != 0.toByte()) end++
            return String(buf, offset, end - offset, Charsets.UTF_8)
        }

        private fun parseTarOctal(buf: ByteArray, offset: Int, length: Int): Long {
            val raw = parseTarString(buf, offset, length).trim()
            if (raw.isEmpty()) return 0L
            return raw.toLongOrNull(8) ?: throw IOException("Invalid TAR numeric field")
        }

        private fun readFully(stream: InputStream, target: ByteArray): Int {
            var total = 0
            while (total < target.size) {
                val n = stream.read(target, total, target.size - total)
                if (n < 0) return total
                total += n
            }
            return total
        }

        private fun copyExact(input: InputStream, output: FileOutputStream, count: Long) {
            var remaining = count
            val buf = ByteArray(16_384)
            while (remaining > 0L) {
                val toRead = minOf(remaining, buf.size.toLong()).toInt()
                val n = input.read(buf, 0, toRead)
                if (n < 0) throw IOException("Truncated TAR entry data")
                output.write(buf, 0, n)
                remaining -= n
            }
        }

        private fun skipBytes(input: InputStream, count: Long) {
            var remaining = count
            val buf = ByteArray(8_192)
            while (remaining > 0L) {
                val n = input.read(buf, 0, minOf(remaining, buf.size.toLong()).toInt())
                if (n < 0) throw IOException("Truncated TAR payload")
                remaining -= n
            }
        }

        private fun skipTarPadding(input: InputStream, size: Long) {
            val rem = size % 512L
            if (rem != 0L) skipBytes(input, 512L - rem)
        }
    }
}

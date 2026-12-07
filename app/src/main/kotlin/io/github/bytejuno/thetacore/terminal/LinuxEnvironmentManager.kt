package io.github.bytejuno.thetacore.terminal

import android.content.Context
import io.github.bytejuno.thetacore.sdk.LinuxEnvironmentInfo
import io.github.bytejuno.thetacore.sdk.linuxEnvironmentInfo
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
)

internal val DEFAULT_LINUX_PROFILES: List<LinuxEnvironmentProfile> = listOf(
    LinuxEnvironmentProfile(
        id = "alpine-minirootfs",
        displayName = "Alpine Linux Mini Rootfs",
        defaultArchiveUrl = "https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64/alpine-minirootfs-3.21.3-aarch64.tar.gz",
        licenseNotice = "Alpine Linux (MIT / GPLv2+ packages); downloaded on demand as independent runtime files.",
    ),
    LinuxEnvironmentProfile(
        id = "debian-toolchain",
        displayName = "Debian Userland Toolchain",
        defaultArchiveUrl = "https://github.com/debuerreotype/docker-debian-artifacts/archive/refs/heads/dist-arm64v8.tar.gz",
        licenseNotice = "Debian userland packages (DFSG / GPL / MIT); downloaded on demand as independent runtime files.",
    ),
)

internal data class LinuxEnvironmentState(
    val installed: Boolean = false,
    val profileId: String? = null,
    val rootfsPath: String? = null,
    val archiveUrl: String? = null,
    val availableTools: Set<String> = emptySet(),
    val installing: Boolean = false,
    val progressMessage: String? = null,
    val lastError: String? = null,
    val recoverySuspended: Boolean = false,
) {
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

internal object HttpArchiveDownloader : ArchiveDownloader {
    override suspend fun download(url: String, destination: File) = withContext(Dispatchers.IO) {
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
        val conn = (parsed.openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Theta-LinuxEnv/1.0")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("Download failed with HTTP $code for $url")
            }
            conn.inputStream.use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(16_384)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * Manages on-demand download, extraction, inspection, and removal of a local Linux rootfs / toolchain.
 * Large rootfs archives are never bundled in the initial APK; they are fetched on demand into `files/linux-env/`.
 */
internal class LinuxEnvironmentManager(
    private val baseDir: File,
    private val downloader: ArchiveDownloader = HttpArchiveDownloader,
) {
    private val mutex = Mutex()
    private val metadataFile = File(baseDir, "metadata.json")
    private val rootfsDir = File(baseDir, "rootfs")

    private val mutableState = MutableStateFlow(loadInitialState())
    val state: StateFlow<LinuxEnvironmentState> = mutableState.asStateFlow()

    val rootfsDirectory: File get() = rootfsDir

    fun setRecoverySuspended(suspended: Boolean) {
        mutableState.value = mutableState.value.copy(recoverySuspended = suspended)
    }

    fun refresh(): LinuxEnvironmentState {
        val current = mutableState.value
        val reloaded = loadInitialState().copy(
            installing = current.installing,
            progressMessage = current.progressMessage,
            lastError = current.lastError,
            recoverySuspended = current.recoverySuspended,
        )
        mutableState.value = reloaded
        return reloaded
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
        return candidates.firstOrNull { it.isFile }
    }

    /**
     * Builds environment variables layered on top of the current process environment so commands
     * executed in [io.github.bytejuno.thetacore.sdk.TerminalMode.LINUX] see the installed rootfs tools first.
     */
    fun buildEnvironmentOverrides(existingPath: String?): Map<String, String> {
        val paths = buildList {
            if (rootfsDir.isDirectory) {
                listOf("usr/local/bin", "usr/bin", "bin", "usr/sbin", "sbin").forEach { rel ->
                    val dir = File(rootfsDir, rel)
                    if (dir.isDirectory) add(dir.absolutePath)
                }
            }
            existingPath?.takeIf { it.isNotBlank() }?.let { add(it) }
        }.joinToString(File.pathSeparator)
        val homeDir = File(rootfsDir, "root").also { if (rootfsDir.isDirectory) it.mkdirs() }
        val tmpDir = File(rootfsDir, "tmp").also { if (rootfsDir.isDirectory) it.mkdirs() }
        return linkedMapOf(
            "THETA_LINUX_ROOTFS" to rootfsDir.absolutePath,
            "PATH" to paths,
            "HOME" to homeDir.absolutePath,
            "TMPDIR" to tmpDir.absolutePath,
            "LANG" to "C.UTF-8",
        )
    }

    suspend fun installFromUrl(
        profileId: String,
        archiveUrl: String,
        expectedSha256: String? = null,
    ): LinuxEnvironmentState = mutex.withLock {
        if (mutableState.value.recoverySuspended) {
            throw IllegalStateException("Linux environment installation is suspended in crash recovery mode")
        }
        val cleanProfile = profileId.trim().ifEmpty { "custom" }
        val cleanUrl = archiveUrl.trim()
        require(cleanUrl.isNotEmpty()) { "Archive URL must not be blank" }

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
                expectedSha256?.trim()?.takeIf { it.isNotEmpty() }?.let { expected ->
                    val actual = sha256Hex(stagingFile)
                    if (!actual.equals(expected, ignoreCase = true)) {
                        throw IOException("Archive SHA-256 mismatch: expected $expected, got $actual")
                    }
                }
                mutableState.value = mutableState.value.copy(progressMessage = "Extracting $cleanProfile…")
                stagingRoot.mkdirs()
                extractTarArchive(stagingFile, stagingRoot)
                if (rootfsDir.exists()) rootfsDir.deleteRecursively()
                if (!stagingRoot.renameTo(rootfsDir)) {
                    stagingRoot.copyRecursively(rootfsDir, overwrite = true)
                    stagingRoot.deleteRecursively()
                }
                writeMetadata(cleanProfile, cleanUrl)
            }
            val installedState = loadInitialState().copy(
                installing = false,
                progressMessage = null,
                lastError = null,
                recoverySuspended = mutableState.value.recoverySuspended,
            )
            mutableState.value = installedState
            installedState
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
            runCatching { if (stagingRoot.exists()) stagingRoot.deleteRecursively() }
        }
    }

    suspend fun remove(): LinuxEnvironmentState = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (rootfsDir.exists()) rootfsDir.deleteRecursively()
            if (metadataFile.exists()) metadataFile.delete()
        }
        val cleared = loadInitialState().copy(
            recoverySuspended = mutableState.value.recoverySuspended,
        )
        mutableState.value = cleared
        cleared
    }

    private fun loadInitialState(): LinuxEnvironmentState {
        val meta = readMetadata()
        val exists = rootfsDir.isDirectory && (rootfsDir.listFiles()?.isNotEmpty() == true)
        val tools = if (exists) discoverTools(rootfsDir) else emptySet()
        return LinuxEnvironmentState(
            installed = exists,
            profileId = if (exists) meta?.first ?: "local" else null,
            rootfsPath = if (exists) rootfsDir.absolutePath else null,
            archiveUrl = if (exists) meta?.second else null,
            availableTools = tools,
        )
    }

    private fun discoverTools(root: File): Set<String> {
        val found = linkedSetOf<String>()
        val probeNames = listOf(
            "sh", "ash", "bash", "busybox", "python3", "python", "node", "npm",
            "git", "curl", "wget", "tar", "gzip", "awk", "sed", "grep", "jq", "proot",
        )
        val binDirs = listOf("usr/local/bin", "usr/bin", "bin", "usr/sbin", "sbin")
            .map { File(root, it) }
            .filter { it.isDirectory }
        for (name in probeNames) {
            if (binDirs.any { File(it, name).exists() }) {
                found += name
            }
        }
        // Also detect host-provided system tools when rootfs delegates to them.
        if ("sh" !in found && File("/system/bin/sh").exists()) {
            found += "sh"
        }
        return found
    }

    private fun readMetadata(): Pair<String, String?>? {
        if (!metadataFile.isFile) return null
        return runCatching {
            val obj = Json.parseToJsonElement(metadataFile.readText(Charsets.UTF_8)).jsonObject
            val profile = obj["profileId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
            val url = obj["archiveUrl"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            profile to url
        }.getOrNull()
    }

    private fun writeMetadata(profileId: String, archiveUrl: String) {
        metadataFile.parentFile?.mkdirs()
        val payload = buildJsonObject {
            put("profileId", profileId)
            put("archiveUrl", archiveUrl)
            put("installedAtMillis", System.currentTimeMillis())
        }.toString()
        metadataFile.writeText(payload, Charsets.UTF_8)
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
         * Pure-JVM TAR / TAR.GZ extractor (USTAR + POSIX) with zero third-party dependencies.
         * Safely rejects path traversal entries (`..`) outside [destDir].
         */
        internal fun extractTarArchive(archiveFile: File, destDir: File) {
            val rawStream = BufferedInputStream(FileInputStream(archiveFile))
            rawStream.mark(2)
            val b0 = rawStream.read()
            val b1 = rawStream.read()
            rawStream.reset()
            val isGzip = (b0 == 0x1F && b1 == 0x8B)
            val tarStream: InputStream = if (isGzip) GZIPInputStream(rawStream) else rawStream
            val canonicalDest = destDir.canonicalFile
            tarStream.use { stream ->
                val header = ByteArray(512)
                var longName: String? = null
                while (true) {
                    val read = readFully(stream, header)
                    if (read == 0) break
                    if (read < 512) throw IOException("Truncated TAR header")
                    if (header.all { it == 0.toByte() }) break
                    val rawName = parseTarString(header, 0, 100)
                    val prefix = parseTarString(header, 345, 155)
                    val entryName = longName ?: if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
                    longName = null
                    val mode = parseTarOctal(header, 100, 8)
                    val size = parseTarOctal(header, 124, 12)
                    val typeFlag = header[156].toInt().toChar()

                    if (typeFlag == 'L') {
                        val nameBytes = ByteArray(size.toInt())
                        if (readFully(stream, nameBytes) != nameBytes.size) throw IOException("Truncated GNU LongName")
                        skipTarPadding(stream, size)
                        longName = String(nameBytes, Charsets.UTF_8).trimEnd('\u0000')
                        continue
                    }

                    val normalized = entryName.trimStart('/').removePrefix("./")
                    if (normalized.isEmpty() || normalized == ".") {
                        skipBytes(stream, size)
                        skipTarPadding(stream, size)
                        continue
                    }
                    val target = File(destDir, normalized).canonicalFile
                    if (!target.path.startsWith(canonicalDest.path + File.separator) && target != canonicalDest) {
                        throw IOException("TAR entry escapes rootfs directory: $entryName")
                    }
                    when (typeFlag) {
                        '5' -> {
                            target.mkdirs()
                            skipBytes(stream, size)
                        }
                        '0', '\u0000' -> {
                            target.parentFile?.mkdirs()
                            FileOutputStream(target).use { out ->
                                copyExact(stream, out, size)
                            }
                            if ((mode and 0b001_000_000L) != 0L) {
                                runCatching { target.setExecutable(true, false) }
                            }
                        }
                        else -> {
                            // Symlinks, pax headers, device nodes: skip payload cleanly in pure JVM extractor.
                            skipBytes(stream, size)
                        }
                    }
                    skipTarPadding(stream, size)
                }
            }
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
            return raw.toLongOrNull(8) ?: 0L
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
                if (n < 0) break
                remaining -= n
            }
        }

        private fun skipTarPadding(input: InputStream, size: Long) {
            val rem = size % 512L
            if (rem != 0L) skipBytes(input, 512L - rem)
        }
    }
}

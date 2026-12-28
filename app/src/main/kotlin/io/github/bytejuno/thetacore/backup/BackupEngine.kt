package io.github.bytejuno.thetacore.backup

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.channels.FileChannel
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.FileVisitResult
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.StandardOpenOption.*
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

// Targets are constructed by the host, never by archive metadata. No directory-wide private backup.
internal data class BackupTarget(
    val prefix: String,
    val section: BackupSection,
    val location: File,
    val directory: Boolean = false,
    val include: (String) -> Boolean = { true },
    val snapshot: ((File) -> Unit)? = null,
    val validate: (File) -> Unit = {},
    val companions: List<File> = emptyList(),
    val generated: Boolean = false,
    val prepareRestore: (File) -> Unit = {},
    val required: Boolean = false,
)

internal data class BackupRestoreResult(val restartRequired: Boolean = true)

internal class BackupEngine(
    private val targets: List<BackupTarget>,
    private val temporaryRoot: File,
    private val appVersion: String,
    private val limits: BackupLimits = BackupLimits(),
    private val beforeReplace: (Int) -> Unit = {},
    private val rootAccess: BackupRootAccess? = null,
) {
    init {
        require(targets.map { it.prefix }.distinct().size == targets.size)
        targets.forEach { safePath(it.prefix) }
    }

    fun export(output: File, selectedSections: Set<BackupSection> = BackupSection.entries.toSet()): BackupPreview = synchronized(lock) {
        require(selectedSections.isNotEmpty())
        val stage = newStage()
        try {
            val records = mutableListOf<BackupFile>()
            val skipped = mutableListOf<String>()
            val elevated = mutableListOf<String>()
            val sourceReader = BackupSourceReader(limits, rootAccess)
            var totalBytes = 0L
            fun addRecord(record: BackupFile) {
                if (records.size >= limits.entries) throw BackupLimitException(BackupLimit.ENTRY_COUNT)
                if (record.sizeBytes > limits.totalBytes - totalBytes) throw BackupLimitException(BackupLimit.TOTAL_SIZE)
                totalBytes += record.sizeBytes
                records += record
            }
            for (target in targets.filter { it.section in selectedSections }) {
                val source = target.location.toPath().toAbsolutePath()
                checkParents(source)
                if (!target.generated && !Files.exists(source, NOFOLLOW_LINKS)) {
                    require(!target.required) { "Required backup source missing" }
                    continue
                }
                if (target.directory) {
                    require(Files.isDirectory(source, NOFOLLOW_LINKS))
                    treeFiles(source, skipped, rootAccess).forEach { path ->
                        val relative = source.relativize(path).joinToString("/")
                        if (allowedTreePath(relative) && target.include(relative)) {
                            val name = "${target.prefix}/$relative"
                            val destination = stage.resolve(name)
                            Files.createDirectories(destination.parent)
                            // Host tools (root shell, Linux chroot) can drop files into the workspace that the
                            // app uid cannot read. Read those through root so the archive stays complete; only
                            // entries root cannot read either are skipped and reported to the caller.
                            when (sourceReader.read(path, destination)) {
                                BackupSourceRead.APP -> addRecord(record(name, target.section, destination))
                                BackupSourceRead.ROOT -> {
                                    addRecord(record(name, target.section, destination))
                                    elevated += name
                                }
                                BackupSourceRead.SKIPPED -> skipped += name
                            }
                        }
                    }
                } else {
                    require(target.generated || Files.isRegularFile(source, NOFOLLOW_LINKS))
                    val destination = stage.resolve(target.prefix)
                    Files.createDirectories(destination.parent)
                    if (target.snapshot != null) target.snapshot.invoke(destination.toFile())
                    else Files.newInputStream(source, NOFOLLOW_LINKS).use { input ->
                        Files.newOutputStream(destination, CREATE_NEW).use { copyWithinFileLimit(input, it, limits.fileBytes) }
                    }
                    target.validate(destination.toFile())
                    addRecord(record(target.prefix, target.section, destination))
                }
            }
            val manifest = BackupManifest(createdAtEpochMs = System.currentTimeMillis(), appVersion = appVersion,
                sections = selectedSections, files = records)
            val bytes = manifest.encode()
            if (bytes.size > limits.manifestBytes) throw BackupLimitException(BackupLimit.MANIFEST_SIZE)
            ZipOutputStream(output.outputStream().buffered()).use { zip ->
                zip.putNextEntry(ZipEntry(BackupManifest.NAME)); zip.write(bytes); zip.closeEntry()
                records.forEach { file ->
                    zip.putNextEntry(ZipEntry(file.path))
                    Files.newInputStream(stage.resolve(file.path)).use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            BackupPreview(manifest, skipped.toList(), elevated.toList())
        } finally { deleteTree(stage) }
    }

    // Inspection streams every entry, including hashes, without touching any live target.
    fun inspect(inputFile: File): BackupPreview = readArchive(inputFile, null)

    fun restore(inputFile: File, selectedSections: Set<BackupSection>): BackupRestoreResult = synchronized(lock) {
        require(selectedSections.isNotEmpty())
        val stage = newStage()
        val replacements = mutableListOf<Replacement>()
        var keepRecovery = false
        var journalWritten = false
        try {
            val preview = readArchive(inputFile, stage)
            require(preview.sections.containsAll(selectedSections))
            val planned = linkedMapOf<Path, Path?>()
            targets.filter { it.section in selectedSections }.forEach { target ->
                val root = target.location.toPath().toAbsolutePath()
                checkParents(root)
                if (target.directory && Files.exists(root, NOFOLLOW_LINKS)) {
                    require(Files.isDirectory(root, NOFOLLOW_LINKS))
                    treeFiles(root).forEach { path ->
                        val relative = root.relativize(path).joinToString("/")
                        if (allowedTreePath(relative) && target.include(relative)) planned[path] = null
                    }
                } else if (!target.directory && Files.exists(root, NOFOLLOW_LINKS)) planned[root] = null
                target.companions.forEach { companion ->
                    val path = companion.toPath().toAbsolutePath(); checkParents(path)
                    if (Files.exists(path, NOFOLLOW_LINKS)) planned[path] = null
                }
            }
            preview.manifest.files.filter { it.section in selectedSections }.forEach { file ->
                val (target, relative) = resolve(file)
                val live = (if (relative == null) target.location.toPath() else target.location.toPath().resolve(relative)).toAbsolutePath()
                target.validate(stage.resolve(file.path).toFile())
                target.prepareRestore(stage.resolve(file.path).toFile())
                planned[live] = stage.resolve(file.path)
            }
            planned.forEach { (live, incoming) ->
                checkParents(live.toAbsolutePath())
                require(!Files.exists(live, NOFOLLOW_LINKS) || Files.isRegularFile(live, NOFOLLOW_LINKS))
                Files.createDirectories(live.toAbsolutePath().parent)
                val id = UUID.randomUUID().toString()
                val ready = live.resolveSibling(".${live.fileName}.backup-ready-$id")
                val rollback = live.resolveSibling(".${live.fileName}.backup-rollback-$id")
                replacements += Replacement(live, ready, rollback, Files.exists(live, NOFOLLOW_LINKS), incoming == null)
                if (incoming != null) Files.copy(incoming, ready) else Files.createFile(ready)
                force(ready)
            }
            if (replacements.size > limits.entries) throw BackupLimitException(BackupLimit.ENTRY_COUNT)
            // Journal is forced before the first live rename. Cold-start recovery replays it backwards.
            writeJournal(replacements)
            journalWritten = true
            try {
                replacements.forEachIndexed { index, item ->
                    beforeReplace(index)
                    if (item.existed) Files.move(item.live, item.rollback, ATOMIC_MOVE)
                    if (!item.remove) Files.move(item.ready, item.live, ATOMIC_MOVE)
                    syncDirectory(item.live.parent)
                }
                Files.delete(journal)
                syncDirectory(journal.parent)
                journalWritten = false
            } catch (error: Throwable) {
                try {
                    rollback(replacements)
                    Files.deleteIfExists(journal)
                    journalWritten = false
                } catch (recovery: Throwable) {
                    keepRecovery = true; error.addSuppressed(recovery)
                }
                throw error
            }
            // Removing the journal commits the transaction; leftovers are now disposable originals.
            BackupRestoreResult()
        } finally {
            if (!keepRecovery) {
                replacements.forEach { Files.deleteIfExists(it.ready); Files.deleteIfExists(it.rollback) }
                if (journalWritten) Files.deleteIfExists(journal)
            }
            deleteTree(stage)
        }
    }

    fun recoverInterruptedRestore() = synchronized(lock) {
        if (Files.exists(journal, NOFOLLOW_LINKS)) {
            val lines = Files.readAllLines(journal)
            if (lines.size > limits.entries) throw BackupLimitException(BackupLimit.ENTRY_COUNT)
            val items = lines.map { line ->
                val parts = line.split('\t'); require(parts.size == 5)
                val item = Replacement(File(parts[0]).toPath(), File(parts[1]).toPath(), File(parts[2]).toPath(), parts[3].toBooleanStrict(), parts[4].toBooleanStrict())
                require(item.live.isAbsolute && item.live.normalize() == item.live)
                require(targets.any { target ->
                    val root = target.location.toPath().toAbsolutePath()
                    item.live == root || (target.directory && item.live.startsWith(root)) || target.companions.any { it.toPath().toAbsolutePath() == item.live }
                })
                require(item.ready.parent == item.live.parent && item.rollback.parent == item.live.parent)
                require(item.ready.fileName.toString().startsWith(".${item.live.fileName}.backup-ready-") &&
                    item.rollback.fileName.toString().startsWith(".${item.live.fileName}.backup-rollback-"))
                checkParents(item.live)
                item
            }
            rollback(items)
            items.forEach { Files.deleteIfExists(it.ready); Files.deleteIfExists(it.rollback) }
            Files.delete(journal)
        }
    }

    private data class Replacement(val live: Path, val ready: Path, val rollback: Path, val existed: Boolean, val remove: Boolean)
    private val journal get() = temporaryRoot.toPath().resolve("restore-journal")
    private fun writeJournal(items: List<Replacement>) {
        require(!Files.exists(journal, NOFOLLOW_LINKS))
        val pending = journal.resolveSibling("restore-journal.tmp")
        try {
            val bytes = items.joinToString("\n") { "${it.live.toAbsolutePath()}\t${it.ready.toAbsolutePath()}\t${it.rollback.toAbsolutePath()}\t${it.existed}\t${it.remove}" }.toByteArray(Charsets.UTF_8)
            Files.write(pending, bytes, CREATE, TRUNCATE_EXISTING)
            force(pending)
            Files.move(pending, journal, ATOMIC_MOVE)
            syncDirectory(journal.parent)
        } finally { Files.deleteIfExists(pending) }
    }
    private fun rollback(items: List<Replacement>) {
        var failure: Throwable? = null
        items.asReversed().forEach { item -> try {
            if (Files.exists(item.rollback, NOFOLLOW_LINKS)) {
                Files.deleteIfExists(item.live)
                Files.move(item.rollback, item.live, ATOMIC_MOVE)
            } else if (!item.existed && !item.remove && !Files.exists(item.ready, NOFOLLOW_LINKS)) Files.deleteIfExists(item.live)
            syncDirectory(item.live.parent)
        } catch (error: Throwable) { if (failure == null) failure = error else failure!!.addSuppressed(error) } }
        failure?.let { throw it }
    }

    private fun readArchive(input: File, stage: Path?): BackupPreview {
        val maxArchiveBytes = limits.maxArchiveBytes()
        if (input.length() > maxArchiveBytes) throw BackupLimitException(BackupLimit.TOTAL_SIZE)
        ZipFile(input).use { zip ->
            val entries = zip.entries().asSequence().take(limits.entries + 2).toList()
            if (entries.size > limits.entries + 1) throw BackupLimitException(BackupLimit.ENTRY_COUNT)
            require(entries.map { it.name }.distinct().size == entries.size)
            entries.forEach { safePath(it.name); require(!it.isDirectory) }
            val metadata = requireNotNull(zip.getEntry(BackupManifest.NAME))
            val manifest = zip.getInputStream(metadata).use { stream ->
                val bytes = stream.readNBytes(limits.manifestBytes + 1)
                if (bytes.size > limits.manifestBytes) throw BackupLimitException(BackupLimit.MANIFEST_SIZE)
                BackupManifest.decode(bytes)
            }
            if (manifest.files.size > limits.entries) throw BackupLimitException(BackupLimit.ENTRY_COUNT)
            require(manifest.files.map { it.path }.distinct().size == manifest.files.size)
            targets.filter { it.required && it.section in manifest.sections }.forEach { target ->
                require(manifest.files.any { it.path == target.prefix && it.section == target.section })
            }
            require(entries.map { it.name }.toSet() == manifest.files.map { it.path }.toSet() + BackupManifest.NAME)
            var total = 0L
            manifest.files.forEach { file ->
                safePath(file.path); resolve(file)
                if (file.sizeBytes !in 0..limits.fileBytes) throw BackupLimitException(BackupLimit.FILE_SIZE)
                require(file.section in manifest.sections && file.sha256.matches(Regex("[0-9a-f]{64}")))
                if (file.sizeBytes > limits.totalBytes - total) throw BackupLimitException(BackupLimit.TOTAL_SIZE)
                total += file.sizeBytes
                val entry = requireNotNull(zip.getEntry(file.path))
                require(entry.size == file.sizeBytes)
                val digest = MessageDigest.getInstance("SHA-256")
                val destination = stage?.resolve(file.path)
                destination?.let { Files.createDirectories(it.parent) }
                val output = destination?.let { Files.newOutputStream(it, CREATE_NEW) } ?: OutputStream.nullOutputStream()
                output.use { sink -> zip.getInputStream(entry).use { source ->
                    val size = boundedCopy(source, sink, file.sizeBytes, digest)
                    require(size == file.sizeBytes && hex(digest.digest()) == file.sha256) { "Backup SHA-256 mismatch" }
                } }
            }
            return BackupPreview(manifest)
        }
    }

    private fun resolve(file: BackupFile): Pair<BackupTarget, String?> {
        val target = requireNotNull(targets.singleOrNull {
            it.section == file.section && (file.path == it.prefix && !it.directory || it.directory && file.path.startsWith("${it.prefix}/"))
        }) { "Entry outside backup whitelist" }
        val relative = if (target.directory) file.path.removePrefix("${target.prefix}/") else null
        if (relative != null) require(allowedTreePath(relative) && target.include(relative))
        return target to relative
    }
    private fun record(name: String, section: BackupSection, file: Path): BackupFile {
        val size = Files.size(file); if (size > limits.fileBytes) throw BackupLimitException(BackupLimit.FILE_SIZE)
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(file).use { boundedCopy(it, OutputStream.nullOutputStream(), limits.fileBytes, digest) }
        return BackupFile(name, section, size, hex(digest.digest()))
    }
    private fun copyWithinFileLimit(input: InputStream, output: OutputStream, limit: Long) {
        try { boundedCopy(input, output, limit) }
        catch (_: IllegalArgumentException) { throw BackupLimitException(BackupLimit.FILE_SIZE) }
    }
    private fun newStage(): Path {
        checkParents(temporaryRoot.toPath().toAbsolutePath())
        Files.createDirectories(temporaryRoot.toPath())
        return Files.createTempDirectory(temporaryRoot.toPath(), "stage-")
    }
    private fun treeFiles(root: Path, skipped: MutableList<String>? = null,
                          rootAccess: BackupRootAccess? = null): List<Path> {
        val files = mutableListOf<Path>()
        Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                if (dir != root && !allowedTreePath(root.relativize(dir).joinToString("/"))) FileVisitResult.SKIP_SUBTREE
                else FileVisitResult.CONTINUE
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) {
                    files.add(file)
                    if (files.size > limits.entries) throw BackupLimitException(BackupLimit.ENTRY_COUNT)
                }
                return FileVisitResult.CONTINUE
            }
            override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                // Only export tolerates unreadable subtrees; restore and verification still fail loudly.
                if (skipped != null && exc is AccessDeniedException) {
                    val directory = Files.isDirectory(file)
                    val relative = root.relativize(file).joinToString("/")
                    // The app uid cannot reach this entry, so let root enumerate/read it instead of dropping it.
                    if (rootAccess != null) {
                        if (directory) {
                            val listed = rootAccess.listFiles(file.toString(), limits.entries - files.size)
                            if (listed != null) {
                                listed.forEach { sub ->
                                    val resolved = runCatching { safePath(sub); file.resolve(sub) }.getOrNull()
                                    if (resolved != null) {
                                        files.add(resolved)
                                        if (files.size > limits.entries) throw BackupLimitException(BackupLimit.ENTRY_COUNT)
                                    }
                                }
                                return FileVisitResult.CONTINUE
                            }
                        } else {
                            files.add(file)
                            if (files.size > limits.entries) throw BackupLimitException(BackupLimit.ENTRY_COUNT)
                            return FileVisitResult.CONTINUE
                        }
                    }
                    skipped += relative + (if (directory) "/" else "")
                    return FileVisitResult.CONTINUE
                }
                throw exc
            }
        })
        return files.sorted()
    }
    companion object {
        private val lock = Any()
        internal fun safePath(name: String) {
            require(name.isNotEmpty() && name.length <= 1024 && !name.startsWith('/') && '\\' !in name && ':' !in name && name.none { it.isISOControl() })
            require(name.split('/').all { it.isNotEmpty() && it != "." && it != ".." })
        }
        internal fun allowedTreePath(name: String): Boolean {
            safePath(name)
            return name.split('/').none { segment ->
                val value = segment.lowercase()
                value in setOf("linux-env", "rootfs", "cache", ".cache", "no_backup", "no-backup", ".git") ||
                    listOf("secret", "token", "credential", "keystore", "password", "api-key", "api_key").any { it in value } ||
                    value == ".env" || value.endsWith(".pem") || value.endsWith(".key") || value.endsWith(".jks") || ".backup-" in value
            }
        }
        internal fun checkParents(path: Path) {
            var current: Path? = path.toAbsolutePath()
            while (current != null) {
                require(!Files.isSymbolicLink(current)) { "Symbolic link in backup path" }
                current = current.parent
            }
        }
        internal fun boundedCopy(input: InputStream, output: OutputStream, limit: Long, digest: MessageDigest? = null): Long {
            val buffer = ByteArray(32 * 1024); var total = 0L
            while (true) {
                val count = input.read(buffer); if (count < 0) break
                total += count; require(total <= limit) { "Backup size limit exceeded" }
                digest?.update(buffer, 0, count); output.write(buffer, 0, count)
            }
            return total
        }
        private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
        private fun force(path: Path) { FileChannel.open(path, WRITE).use { it.force(true) } }
        private fun syncDirectory(path: Path) {
            if (File.separatorChar != '\\') FileChannel.open(path, READ).use { it.force(true) }
        }
        private fun deleteTree(path: Path) {
            if (Files.exists(path, NOFOLLOW_LINKS)) Files.walk(path).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
        }
    }
}

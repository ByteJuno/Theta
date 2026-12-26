package io.github.bytejuno.thetacore.workspace

import io.github.bytejuno.thetacore.sdk.WorkspaceBridge
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.WorkspaceEditResult
import io.github.bytejuno.thetacore.sdk.WorkspaceEntry
import io.github.bytejuno.thetacore.sdk.WorkspaceGlobResult
import io.github.bytejuno.thetacore.sdk.WorkspaceGrepMatch
import io.github.bytejuno.thetacore.sdk.WorkspaceGrepResult
import io.github.bytejuno.thetacore.sdk.WorkspaceListResult
import io.github.bytejuno.thetacore.sdk.WorkspaceReadResult
import io.github.bytejuno.thetacore.sdk.WorkspaceWriteResult
import io.github.bytejuno.thetacore.sdk.workspaceEditResult
import io.github.bytejuno.thetacore.sdk.workspaceEntry
import io.github.bytejuno.thetacore.sdk.workspaceGlobResult
import io.github.bytejuno.thetacore.sdk.workspaceGrepMatch
import io.github.bytejuno.thetacore.sdk.workspaceGrepResult
import io.github.bytejuno.thetacore.sdk.workspaceListResult
import io.github.bytejuno.thetacore.sdk.workspaceReadResult
import io.github.bytejuno.thetacore.sdk.workspaceWriteResult
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val WORKSPACE_DEFAULT_READ_LIMIT = 200
internal const val WORKSPACE_MAX_READ_LIMIT = 2_000
internal const val WORKSPACE_MAX_PAGE_BYTES = 256 * 1024
internal const val WORKSPACE_MAX_LIST_ENTRIES = 2_000
internal const val WORKSPACE_MAX_GREP_FILE_BYTES = 16 * 1024 * 1024L
private const val BINARY_SNIFF_BYTES = 8_192

/**
 * Pure JVM implementation of [WorkspaceBridge] and backing logic for `fs_*` built-in tools.
 *
 * Relative paths resolve against [rootDir]; absolute device paths are accessed directly with
 * no artificial sandbox blocking.
 */
internal class WorkspaceFileOperations(
    private val rootDirProvider: () -> File,
    private val maxPageBytes: Int = WORKSPACE_MAX_PAGE_BYTES,
    private val projects: ProjectDirectories? = null,
    val changes: WorkspaceChanges = WorkspaceChanges(),
    private val configuredRoot: () -> File = rootDirProvider,
) : WorkspaceBridge {

    fun forRun(env: ToolEnv): WorkspaceFileOperations {
        val project = projects?.directory(env) ?: return this
        return WorkspaceFileOperations({ project }, maxPageBytes, changes = changes)
    }

    override val rootDir: File get() = rootDirProvider()

    override fun resolve(path: String): File = resolveWithRoot(path).second

    // Pin a relative write to one root. Absolute writes must not create an unused workspace.
    private fun resolveWithRoot(path: String): Pair<File?, File> {
        val trimmed = path.trim()
        require('\u0000' !in trimmed) { "Path must not contain NUL bytes" }
        val candidate = File(trimmed)
        if (candidate.isAbsolute) return null to candidate
        val root = rootDir
        return root to if (trimmed.isEmpty() || trimmed == ".") root else File(root, trimmed)
    }

    private fun track(path: String, action: FileAction): Pair<File, (() -> Unit)?> {
        val (relativeRoot, file) = resolveWithRoot(path)
        val root = relativeRoot ?: try { configuredRoot() } catch (_: Exception) { return file to null }
        return file to changes.begin(root, file, action)
    }

    override suspend fun readFile(
        path: String,
        offsetLine: Int,
        limitLines: Int,
    ): WorkspaceReadResult = withContext(Dispatchers.IO) {
        require(offsetLine >= 1) { "offsetLine must be >= 1 (got $offsetLine)" }
        require(limitLines in 1..WORKSPACE_MAX_READ_LIMIT) {
            "limitLines must be in 1..$WORKSPACE_MAX_READ_LIMIT (got $limitLines)"
        }
        val file = resolve(path)
        requireReadableFile(file)
        if (isBinaryFile(file)) {
            throw IOException("Cannot read binary file as text (${file.length()} bytes): ${file.absolutePath}")
        }
        val sizeBytes = file.length()
        val endTarget = offsetLine.toLong() + limitLines.toLong() - 1L
        val selected = StringBuilder()
        var totalLines = 0
        var firstCollected = 0
        var lastCollected = 0
        var collectedBytes = 0
        var truncatedByBytes = false

        BufferedReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8)).use { reader ->
            while (true) {
                currentCoroutineContext().ensureActive()
                val line = reader.readLine() ?: break
                totalLines++
                if (totalLines >= offsetLine && totalLines <= endTarget && !truncatedByBytes) {
                    val lineBytes = line.toByteArray(Charsets.UTF_8).size + (if (selected.isEmpty()) 0 else 1)
                    if (collectedBytes + lineBytes > maxPageBytes) {
                        if (selected.isEmpty()) {
                            val clipped = clipUtf8(line, maxPageBytes)
                            selected.append(clipped)
                            firstCollected = totalLines
                            lastCollected = totalLines
                            collectedBytes = maxPageBytes
                        }
                        truncatedByBytes = true
                    } else {
                        if (selected.isNotEmpty()) selected.append('\n')
                        selected.append(line)
                        if (firstCollected == 0) firstCollected = totalLines
                        lastCollected = totalLines
                        collectedBytes += lineBytes
                    }
                }
            }
        }

        if (totalLines == 0) {
            if (offsetLine > 1) {
                throw IndexOutOfBoundsException("offsetLine $offsetLine is out of bounds for empty file (0 lines): ${file.absolutePath}")
            }
            return@withContext workspaceReadResult(
                path = file.absolutePath,
                content = "",
                startLine = 0,
                endLine = 0,
                totalLines = 0,
                hasMore = false,
                truncated = false,
                sizeBytes = sizeBytes,
            )
        }

        if (offsetLine > totalLines) {
            throw IndexOutOfBoundsException(
                "offsetLine $offsetLine exceeds total line count $totalLines for file: ${file.absolutePath}",
            )
        }

        val hasMore = lastCollected < totalLines
        workspaceReadResult(
            path = file.absolutePath,
            content = selected.toString(),
            startLine = firstCollected,
            endLine = lastCollected,
            totalLines = totalLines,
            hasMore = hasMore,
            truncated = truncatedByBytes,
            sizeBytes = sizeBytes,
        )
    }

    override suspend fun writeFile(
        path: String,
        content: String,
        append: Boolean,
        createDirs: Boolean,
    ): WorkspaceWriteResult = withContext(Dispatchers.IO) {
        val (file, record) = track(path, if (append) FileAction.APPEND else FileAction.WRITE)
        if (file.exists() && file.isDirectory) {
            throw IOException("Cannot write file: path is a directory: ${file.absolutePath}")
        }
        val parent = file.parentFile
        if (parent != null && !parent.exists()) {
            if (!createDirs) {
                throw IOException("Parent directory does not exist: ${parent.absolutePath}")
            }
            if (!parent.mkdirs() && !parent.isDirectory) {
                throw IOException("Failed to create parent directory: ${parent.absolutePath}")
            }
        }
        val bytes = content.toByteArray(Charsets.UTF_8)
        try {
            FileOutputStream(file, append).use { out ->
                out.write(bytes)
                out.flush()
            }
        } catch (error: IOException) {
            throw withRootOwnershipHint(file, error)
        }
        record?.invoke()
        workspaceWriteResult(
            path = file.absolutePath,
            bytesWritten = bytes.size.toLong(),
            appended = append,
        )
    }

    override suspend fun editFile(
        path: String,
        oldText: String,
        newText: String,
        replaceAll: Boolean,
    ): WorkspaceEditResult = withContext(Dispatchers.IO) {
        require(oldText.isNotEmpty()) { "oldText must not be empty" }
        val (file, record) = track(path, FileAction.EDIT)
        requireReadableFile(file)
        if (isBinaryFile(file)) {
            throw IOException("Cannot edit binary file as text (${file.length()} bytes): ${file.absolutePath}")
        }
        val original = file.readText(Charsets.UTF_8)
        val occurrences = countOccurrences(original, oldText)
        if (occurrences == 0) {
            throw IllegalArgumentException("Target snippet not found in file: ${file.absolutePath}")
        }
        if (occurrences > 1 && !replaceAll) {
            throw IllegalArgumentException(
                "Target snippet matched $occurrences times in ${file.absolutePath}; provide more context or set replaceAll=true",
            )
        }
        val updated = if (replaceAll) {
            original.replace(oldText, newText)
        } else {
            val idx = original.indexOf(oldText)
            buildString(original.length - oldText.length + newText.length) {
                append(original, 0, idx)
                append(newText)
                append(original, idx + oldText.length, original.length)
            }
        }
        try {
            OutputStreamWriter(FileOutputStream(file, false), Charsets.UTF_8).use { writer ->
                writer.write(updated)
                writer.flush()
            }
        } catch (error: IOException) {
            throw withRootOwnershipHint(file, error)
        }
        record?.invoke()
        workspaceEditResult(
            path = file.absolutePath,
            replacements = if (replaceAll) occurrences else 1,
        )
    }

    override suspend fun listDir(
        path: String?,
        recursive: Boolean,
        maxEntries: Int,
    ): WorkspaceListResult = withContext(Dispatchers.IO) {
        val cap = maxEntries.coerceIn(1, WORKSPACE_MAX_LIST_ENTRIES)
        val dir = if (path.isNullOrBlank()) rootDir else resolve(path)
        if (!dir.exists()) throw IOException("Directory not found: ${dir.absolutePath}")
        if (!dir.isDirectory) throw IOException("Path is not a directory: ${dir.absolutePath}")

        val results = mutableListOf<WorkspaceEntry>()
        var truncated = false

        suspend fun visit(current: File, prefix: String) {
            currentCoroutineContext().ensureActive()
            val children = current.listFiles()?.sortedWith(
                compareByDescending<File> { it.isDirectory }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
            ) ?: return
            for (child in children) {
                if (results.size >= cap) {
                    truncated = true
                    return
                }
                val relName = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                results += workspaceEntry(
                    name = relName,
                    path = child.absolutePath,
                    isDirectory = child.isDirectory,
                    sizeBytes = if (child.isFile) child.length() else 0L,
                    lastModifiedMillis = child.lastModified(),
                )
                if (recursive && child.isDirectory && !isSymlink(child)) {
                    visit(child, relName)
                    if (truncated) return
                }
            }
        }

        visit(dir, "")
        workspaceListResult(
            directory = dir.absolutePath,
            entries = results,
            truncated = truncated,
        )
    }

    override suspend fun glob(
        pattern: String,
        rootPath: String?,
        maxResults: Int,
    ): WorkspaceGlobResult = withContext(Dispatchers.IO) {
        val cleanPattern = pattern.trim()
        require(cleanPattern.isNotEmpty()) { "Glob pattern must not be blank" }
        val cap = maxResults.coerceIn(1, WORKSPACE_MAX_LIST_ENTRIES)
        val root = if (rootPath.isNullOrBlank()) rootDir else resolve(rootPath)
        if (!root.exists()) throw IOException("Search root not found: ${root.absolutePath}")
        if (!root.isDirectory) throw IOException("Search root is not a directory: ${root.absolutePath}")

        val matcher = compileGlobRegex(cleanPattern)
        val matches = mutableListOf<String>()
        var truncated = false

        suspend fun walk(current: File, relPrefix: String) {
            currentCoroutineContext().ensureActive()
            val children = current.listFiles()?.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }) ?: return
            for (child in children) {
                val rel = if (relPrefix.isEmpty()) child.name else "$relPrefix/${child.name}"
                if (matcher.matches(rel)) {
                    if (matches.size >= cap) {
                        truncated = true
                        return
                    }
                    matches += rel
                }
                if (child.isDirectory && !isSymlink(child)) {
                    walk(child, rel)
                    if (truncated) return
                }
            }
        }

        walk(root, "")
        workspaceGlobResult(
            root = root.absolutePath,
            pattern = cleanPattern,
            matches = matches,
            truncated = truncated,
        )
    }

    override suspend fun grep(
        pattern: String,
        path: String?,
        isRegex: Boolean,
        ignoreCase: Boolean,
        glob: String?,
        maxMatches: Int,
    ): WorkspaceGrepResult = withContext(Dispatchers.IO) {
        require(pattern.isNotEmpty()) { "Search pattern must not be empty" }
        val cap = maxMatches.coerceIn(1, WORKSPACE_MAX_LIST_ENTRIES)
        val target = if (path.isNullOrBlank()) rootDir else resolve(path)
        if (!target.exists()) throw IOException("Search path not found: ${target.absolutePath}")

        val regex = if (isRegex) {
            try {
                val options = if (ignoreCase) setOf(RegexOption.IGNORE_CASE) else emptySet()
                Regex(pattern, options)
            } catch (error: Exception) {
                throw IllegalArgumentException("Invalid regular expression '$pattern': ${error.message}", error)
            }
        } else {
            null
        }
        val globRegex = glob?.trim()?.takeIf { it.isNotEmpty() }?.let(::compileGlobRegex)

        val matches = mutableListOf<WorkspaceGrepMatch>()
        var truncated = false
        var skippedBinary = 0

        fun matchesLine(line: String): Boolean =
            if (regex != null) regex.containsMatchIn(line)
            else line.contains(pattern, ignoreCase = ignoreCase)

        suspend fun searchFile(file: File, displayPath: String, failOnBinary: Boolean) {
            currentCoroutineContext().ensureActive()
            if (!file.canRead() || file.length() > WORKSPACE_MAX_GREP_FILE_BYTES) return
            if (isBinaryFile(file)) {
                if (failOnBinary) {
                    throw IOException("Cannot grep binary file (${file.length()} bytes): ${file.absolutePath}")
                }
                skippedBinary++
                return
            }
            BufferedReader(InputStreamReader(FileInputStream(file), Charsets.UTF_8)).use { reader ->
                var lineNumber = 0
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val line = reader.readLine() ?: break
                    lineNumber++
                    if (matchesLine(line)) {
                        if (matches.size >= cap) {
                            truncated = true
                            return
                        }
                        matches += workspaceGrepMatch(
                            path = displayPath,
                            lineNumber = lineNumber,
                            lineText = if (line.length > 500) line.substring(0, 500) + "..." else line,
                        )
                    }
                }
            }
        }

        if (target.isFile) {
            searchFile(target, target.absolutePath, failOnBinary = true)
        } else {
            suspend fun walkDir(current: File, relPrefix: String) {
                currentCoroutineContext().ensureActive()
                val children = current.listFiles()?.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }) ?: return
                for (child in children) {
                    val rel = if (relPrefix.isEmpty()) child.name else "$relPrefix/${child.name}"
                    if (child.isDirectory) {
                        if (!isSymlink(child)) {
                            walkDir(child, rel)
                            if (truncated) return
                        }
                    } else if (child.isFile) {
                        if (globRegex == null || globRegex.matches(rel) || globRegex.matches(child.name)) {
                            searchFile(child, rel, failOnBinary = false)
                            if (truncated) return
                        }
                    }
                }
            }
            walkDir(target, "")
        }

        workspaceGrepResult(
            root = target.absolutePath,
            pattern = pattern,
            matches = matches,
            truncated = truncated,
            skippedBinaryFiles = skippedBinary,
        )
    }

    private fun withRootOwnershipHint(file: File, error: IOException): IOException {
        val message = error.message.orEmpty()
        val isPermissionDenied = message.contains("EACCES", ignoreCase = true) ||
            message.contains("Permission denied", ignoreCase = true)
        val underWorkspace = runCatching {
            file.canonicalPath.startsWith(rootDir.canonicalPath)
        }.getOrDefault(file.absolutePath.startsWith(rootDir.absolutePath))
        if (!isPermissionDenied || !underWorkspace) return error
        val targetPath = file.absolutePath.replace("'", "'\\''")
        return IOException(
            "${error.message} — Hint: this path may have been created by a Root command. " +
                "Avoid writing into the workspace as root, or restore app ownership via root shell: " +
                "chown -R \"$(stat -c '%u:%g' '${rootDir.absolutePath}')\" '$targetPath'",
            error,
        )
    }

    private fun requireReadableFile(file: File) {
        if (!file.exists()) throw IOException("File not found: ${file.absolutePath}")
        if (file.isDirectory) throw IOException("Path is a directory, not a file: ${file.absolutePath}")
        if (!file.canRead()) throw IOException("File is not readable: ${file.absolutePath}")
    }

    private fun isBinaryFile(file: File): Boolean {
        if (file.length() == 0L) return false
        val buffer = ByteArray(BINARY_SNIFF_BYTES)
        val count = FileInputStream(file).use { it.read(buffer) }
        if (count <= 0) return false
        for (i in 0 until count) {
            if (buffer[i].toInt() == 0) return true
        }
        return false
    }

    private fun isSymlink(file: File): Boolean = runCatching {
        java.nio.file.Files.isSymbolicLink(file.toPath())
    }.getOrDefault(false)

    private fun countOccurrences(haystack: String, needle: String): Int {
        var count = 0
        var from = 0
        while (true) {
            val found = haystack.indexOf(needle, from)
            if (found < 0) return count
            count++
            from = found + needle.length
        }
    }

    private fun clipUtf8(text: String, maxBytes: Int): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        if (bytes.size <= maxBytes) return text
        var end = maxBytes
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return String(bytes, 0, end, Charsets.UTF_8)
    }
}

/**
 * Cross-platform POSIX-style glob compiler supporting `*`, `**`, `?`, `[abc]`, and `{a,b}`.
 * Normalizes `\` to `/` so patterns behave identically on Android/Linux and Windows JVM tests.
 */
internal fun compileGlobRegex(pattern: String): Regex {
    val normalized = pattern.replace('\\', '/').trimStart('/')
    val regex = StringBuilder("^")
    var i = 0
    while (i < normalized.length) {
        when (val c = normalized[i]) {
            '*' -> {
                if (i + 1 < normalized.length && normalized[i + 1] == '*') {
                    val nextAfter = i + 2
                    if (nextAfter < normalized.length && normalized[nextAfter] == '/') {
                        regex.append("(?:.*/)?")
                        i += 3
                    } else {
                        regex.append(".*")
                        i += 2
                    }
                } else {
                    regex.append("[^/]*")
                    i++
                }
            }
            '?' -> {
                regex.append("[^/]")
                i++
            }
            '[' -> {
                val close = normalized.indexOf(']', i + 1)
                if (close > i + 1) {
                    val inner = normalized.substring(i + 1, close)
                    val negated = inner.startsWith("!") || inner.startsWith("^")
                    val body = if (negated) inner.substring(1) else inner
                    regex.append('[')
                    if (negated) regex.append('^')
                    regex.append(body)
                    regex.append(']')
                    i = close + 1
                } else {
                    regex.append("\\[")
                    i++
                }
            }
            '{' -> {
                val close = normalized.indexOf('}', i + 1)
                if (close > i + 1) {
                    val parts = normalized.substring(i + 1, close).split(',')
                    regex.append("(?:")
                    regex.append(parts.joinToString("|") { Regex.escape(it) })
                    regex.append(')')
                    i = close + 1
                } else {
                    regex.append("\\{")
                    i++
                }
            }
            '.', '(', ')', '+', '|', '^', '$', '@', '%' -> {
                regex.append('\\').append(c)
                i++
            }
            else -> {
                regex.append(c)
                i++
            }
        }
    }
    regex.append('$')
    return Regex(regex.toString())
}

package io.github.bytejuno.thetacore.sdk

import io.github.bytejuno.thetacore.sdk.protocol.immutableCopy
import java.io.File

/** Paginated file read result returned by [WorkspaceBridge.readFile] (API Level 2). */
interface WorkspaceReadResult {
    val path: String
    val content: String
    val startLine: Int
    val endLine: Int
    val totalLines: Int
    val hasMore: Boolean
    val truncated: Boolean
    val sizeBytes: Long
}

fun workspaceReadResult(
    path: String,
    content: String,
    startLine: Int,
    endLine: Int,
    totalLines: Int,
    hasMore: Boolean,
    truncated: Boolean = false,
    sizeBytes: Long = 0L,
): WorkspaceReadResult = WorkspaceReadResultImpl(
    path = path,
    content = content,
    startLine = startLine,
    endLine = endLine,
    totalLines = totalLines,
    hasMore = hasMore,
    truncated = truncated,
    sizeBytes = sizeBytes,
)

/** File write confirmation returned by [WorkspaceBridge.writeFile]. */
interface WorkspaceWriteResult {
    val path: String
    val bytesWritten: Long
    val appended: Boolean
}

fun workspaceWriteResult(
    path: String,
    bytesWritten: Long,
    appended: Boolean = false,
): WorkspaceWriteResult = WorkspaceWriteResultImpl(path, bytesWritten, appended)

/** Exact snippet replacement confirmation returned by [WorkspaceBridge.editFile]. */
interface WorkspaceEditResult {
    val path: String
    val replacements: Int
}

fun workspaceEditResult(
    path: String,
    replacements: Int,
): WorkspaceEditResult = WorkspaceEditResultImpl(path, replacements)

/** Single entry returned by [WorkspaceBridge.listDir]. */
interface WorkspaceEntry {
    val name: String
    val path: String
    val isDirectory: Boolean
    val sizeBytes: Long
    val lastModifiedMillis: Long
}

fun workspaceEntry(
    name: String,
    path: String,
    isDirectory: Boolean,
    sizeBytes: Long = 0L,
    lastModifiedMillis: Long = 0L,
): WorkspaceEntry = WorkspaceEntryImpl(name, path, isDirectory, sizeBytes, lastModifiedMillis)

/** Directory listing result returned by [WorkspaceBridge.listDir]. */
interface WorkspaceListResult {
    val directory: String
    val entries: List<WorkspaceEntry>
    val truncated: Boolean
}

fun workspaceListResult(
    directory: String,
    entries: List<WorkspaceEntry>,
    truncated: Boolean = false,
): WorkspaceListResult = WorkspaceListResultImpl(directory, immutableCopy(entries), truncated)

/** Glob search result returned by [WorkspaceBridge.glob]. */
interface WorkspaceGlobResult {
    val root: String
    val pattern: String
    val matches: List<String>
    val truncated: Boolean
}

fun workspaceGlobResult(
    root: String,
    pattern: String,
    matches: List<String>,
    truncated: Boolean = false,
): WorkspaceGlobResult = WorkspaceGlobResultImpl(root, pattern, immutableCopy(matches), truncated)

/** Single match returned by [WorkspaceBridge.grep]. */
interface WorkspaceGrepMatch {
    val path: String
    val lineNumber: Int
    val lineText: String
}

fun workspaceGrepMatch(
    path: String,
    lineNumber: Int,
    lineText: String,
): WorkspaceGrepMatch = WorkspaceGrepMatchImpl(path, lineNumber, lineText)

/** Search result returned by [WorkspaceBridge.grep]. */
interface WorkspaceGrepResult {
    val root: String
    val pattern: String
    val matches: List<WorkspaceGrepMatch>
    val truncated: Boolean
    val skippedBinaryFiles: Int
}

fun workspaceGrepResult(
    root: String,
    pattern: String,
    matches: List<WorkspaceGrepMatch>,
    truncated: Boolean = false,
    skippedBinaryFiles: Int = 0,
): WorkspaceGrepResult = WorkspaceGrepResultImpl(
    root = root,
    pattern = pattern,
    matches = immutableCopy(matches),
    truncated = truncated,
    skippedBinaryFiles = skippedBinaryFiles,
)

/**
 * Host direct bridge on [PluginContext] for accessing the shared workspace directory
 * and performing direct file read/write/edit/list/glob/grep operations on any
 * readable/writable path on the device (API Level 2).
 */
interface WorkspaceBridge {
    val rootDir: File

    /** Resolves relative paths against [rootDir] and accepts absolute device paths directly. */
    fun resolve(path: String): File

    suspend fun readFile(
        path: String,
        offsetLine: Int = 1,
        limitLines: Int = 200,
    ): WorkspaceReadResult

    suspend fun writeFile(
        path: String,
        content: String,
        append: Boolean = false,
        createDirs: Boolean = true,
    ): WorkspaceWriteResult

    suspend fun editFile(
        path: String,
        oldText: String,
        newText: String,
        replaceAll: Boolean = false,
    ): WorkspaceEditResult

    suspend fun listDir(
        path: String? = null,
        recursive: Boolean = false,
        maxEntries: Int = 200,
    ): WorkspaceListResult

    suspend fun glob(
        pattern: String,
        rootPath: String? = null,
        maxResults: Int = 200,
    ): WorkspaceGlobResult

    suspend fun grep(
        pattern: String,
        path: String? = null,
        isRegex: Boolean = true,
        ignoreCase: Boolean = false,
        glob: String? = null,
        maxMatches: Int = 200,
    ): WorkspaceGrepResult
}

internal object UnsupportedWorkspaceBridge : WorkspaceBridge {
    private fun unsupported(): Nothing =
        throw UnsupportedOperationException("WorkspaceBridge is not available in this PluginContext")

    override val rootDir: File get() = unsupported()
    override fun resolve(path: String): File = unsupported()
    override suspend fun readFile(path: String, offsetLine: Int, limitLines: Int): WorkspaceReadResult = unsupported()
    override suspend fun writeFile(path: String, content: String, append: Boolean, createDirs: Boolean): WorkspaceWriteResult = unsupported()
    override suspend fun editFile(path: String, oldText: String, newText: String, replaceAll: Boolean): WorkspaceEditResult = unsupported()
    override suspend fun listDir(path: String?, recursive: Boolean, maxEntries: Int): WorkspaceListResult = unsupported()
    override suspend fun glob(pattern: String, rootPath: String?, maxResults: Int): WorkspaceGlobResult = unsupported()
    override suspend fun grep(
        pattern: String,
        path: String?,
        isRegex: Boolean,
        ignoreCase: Boolean,
        glob: String?,
        maxMatches: Int,
    ): WorkspaceGrepResult = unsupported()
}

private class WorkspaceReadResultImpl(
    override val path: String,
    override val content: String,
    override val startLine: Int,
    override val endLine: Int,
    override val totalLines: Int,
    override val hasMore: Boolean,
    override val truncated: Boolean,
    override val sizeBytes: Long,
) : WorkspaceReadResult

private class WorkspaceWriteResultImpl(
    override val path: String,
    override val bytesWritten: Long,
    override val appended: Boolean,
) : WorkspaceWriteResult

private class WorkspaceEditResultImpl(
    override val path: String,
    override val replacements: Int,
) : WorkspaceEditResult

private class WorkspaceEntryImpl(
    override val name: String,
    override val path: String,
    override val isDirectory: Boolean,
    override val sizeBytes: Long,
    override val lastModifiedMillis: Long,
) : WorkspaceEntry

private class WorkspaceListResultImpl(
    override val directory: String,
    override val entries: List<WorkspaceEntry>,
    override val truncated: Boolean,
) : WorkspaceListResult

private class WorkspaceGlobResultImpl(
    override val root: String,
    override val pattern: String,
    override val matches: List<String>,
    override val truncated: Boolean,
) : WorkspaceGlobResult

private class WorkspaceGrepMatchImpl(
    override val path: String,
    override val lineNumber: Int,
    override val lineText: String,
) : WorkspaceGrepMatch

private class WorkspaceGrepResultImpl(
    override val root: String,
    override val pattern: String,
    override val matches: List<WorkspaceGrepMatch>,
    override val truncated: Boolean,
    override val skippedBinaryFiles: Int,
) : WorkspaceGrepResult

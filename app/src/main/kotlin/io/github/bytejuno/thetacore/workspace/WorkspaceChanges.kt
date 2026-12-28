package io.github.bytejuno.thetacore.workspace

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal const val CHANGE_HISTORY_LIMIT = 24
internal const val CHANGE_BYTES = 32 * 1024

internal enum class FileAction { CREATE, WRITE, APPEND, EDIT }
internal enum class PreviewIssue { BINARY, LARGE, UNAVAILABLE }

// Deliberately not a data class: don't include private text in toString(), logs or saved state.
internal class WorkspaceChange(
    val root: File,
    val path: String,
    val action: FileAction,
    val time: Long,
    val issue: PreviewIssue?,
    private val before: String?,
    private val after: String?,
) {
    fun diff(): LineDiff? = if (before == null || after == null) null else lineDiff(before, after)
}

/** Process-only, newest first across all roots. No scanning, persistent copies or model messages. */
internal class WorkspaceChanges {
    private val recent = MutableStateFlow<List<WorkspaceChange>>(emptyList())
    val history = recent.asStateFlow()

    private class Snapshot(val text: String? = null, val issue: PreviewIssue? = null)

    private fun snapshot(root: File, path: String): Snapshot = try {
        val preview = WorkspaceBrowser(root, project = true).preview(path, CHANGE_BYTES)
        val text = preview.text
        when {
            preview.truncated -> Snapshot(issue = PreviewIssue.LARGE)
            text == null || text.any { it.isISOControl() && it !in "\r\n\t" } -> Snapshot(issue = PreviewIssue.BINARY)
            else -> Snapshot(text)
        }
    } catch (_: Exception) {
        Snapshot(issue = PreviewIssue.UNAVAILABLE)
    }

    // Capture only strict descendants. Never extend the bridge's absolute-path privileges to the UI.
    private fun relative(root: File, file: File): String? {
        val base = requireProjectDirectory(root).toPath()
        val raw = file.toPath()
        if (raw.any { it.toString() == ".." }) return null
        val target = raw.normalize()
        if (target == base || !target.startsWith(base) || file.canonicalFile.toPath() != target) return null
        val relative = base.relativize(target)
        var current = base
        for (part in relative) {
            current = current.resolve(part)
            if (Files.isSymbolicLink(current)) return null
        }
        // Use the same slash-delimited relative path for the browser, preview and change list.
        return relative.joinToString("/")
    }

    /** Return a completion callback. A failed write never invokes it; preview errors cannot fail a write. */
    fun begin(root: File, file: File, action: FileAction): (() -> Unit)? {
        try {
            val path = relative(root, file) ?: return null
            val created = Files.notExists(file.toPath(), NOFOLLOW_LINKS)
            val before = if (created) Snapshot("") else snapshot(root, path)
            return finish@{
                try {
                    if (relative(root, file) != path) return@finish
                    val after = if (before.issue == null) snapshot(root, path) else before
                    val issue = before.issue ?: after.issue
                    if (!created && issue == null && before.text == after.text) return@finish
                    val change = WorkspaceChange(root, path, if (created) FileAction.CREATE else action,
                        System.currentTimeMillis(), issue, if (issue == null) before.text else null, after.text)
                    recent.update { listOf(change) + it.take(CHANGE_HISTORY_LIMIT - 1) }
                } catch (_: Exception) { /* Recording is best effort. */ }
            }
        } catch (_: Exception) { return null }
    }
}

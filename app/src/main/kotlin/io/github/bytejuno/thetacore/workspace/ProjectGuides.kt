package io.github.bytejuno.thetacore.workspace

import io.github.bytejuno.thetacore.agent.ledger.PROJECT_INSTRUCTIONS_LIMIT
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.BasicFileAttributes

/** Read only on an explicit preview request. Nothing here is attached to a chat request. */
internal data class ProjectGuide(val fileName: String, val paragraphs: List<String>, val truncated: Boolean)

/** Inspect metadata for the two direct children only. Preview checks the files again on demand. */
internal fun projectGuideNames(directory: File): List<String> {
    val root = requireProjectDirectory(directory)
    return listOf("AGENTS.md", "CLAUDE.md").filter { name ->
        val path = File(root, name).toPath()
        try {
            val info = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            info.isRegularFile && info.size() > 0 && Files.isReadable(path)
        } catch (_: java.io.IOException) { false }
        catch (_: SecurityException) { false }
    }
}

internal fun readProjectGuides(directory: File): List<ProjectGuide> {
    val root = requireProjectDirectory(directory)
    val browser = WorkspaceBrowser(root, project = true)
    return projectGuideNames(root).mapNotNull { name ->
        val preview = try { browser.preview(name, PROJECT_GUIDE_BYTES) }
        catch (_: java.io.IOException) { return@mapNotNull null }
        val text = preview.text?.removePrefix("\uFEFF")?.replace("\r\n", "\n")?.replace('\r', '\n')
            ?.takeUnless { value -> value.any { it.isISOControl() && it != '\t' && it != '\n' } }
            ?: return@mapNotNull null
        val paragraphs = guideParagraphs(text).distinctBy(::guideParagraphKey)
        if (paragraphs.isEmpty()) null else ProjectGuide(name, paragraphs, preview.truncated)
    }
}

/** A file with no blank lines must still allow selecting less than the project instruction limit. */
internal fun guideParagraphs(text: String): List<String> = buildList {
    val paragraph = StringBuilder()
    fun flush() {
        val chunk = paragraph.toString().trimEnd()
        paragraph.clear()
        if (chunk.isBlank()) return
        var start = 0
        var remaining = chunk.codePointCount(0, chunk.length)
        while (remaining > PROJECT_INSTRUCTIONS_LIMIT) {
            val next = chunk.offsetByCodePoints(start, PROJECT_INSTRUCTIONS_LIMIT / 2)
            val lineBreak = chunk.lastIndexOf('\n', next).takeIf { it > start } ?: next
            chunk.substring(start, lineBreak).takeIf { it.isNotBlank() }?.let(::add)
            val after = if (chunk[lineBreak] == '\n') lineBreak + 1 else lineBreak
            remaining -= chunk.codePointCount(start, after)
            start = after
        }
        chunk.substring(start).takeIf { it.isNotBlank() }?.let(::add)
    }
    for (line in text.lineSequence()) {
        if (line.isBlank()) flush() else paragraph.appendLine(line)
    }
    flush()
}

// Saving project instructions trims the outer whitespace. Compare without it, but
// keep the selected source text (including indentation) for display and insertion.
internal fun guideParagraphKey(paragraph: String): String = paragraph.trim()

internal fun existingGuideKeys(draft: String): MutableSet<String> =
    guideParagraphs(draft).mapTo(hashSetOf(), ::guideParagraphKey)

internal fun appendGuideParagraphs(draft: String, chosen: List<String>): String {
    val existing = existingGuideKeys(draft)
    val additions = chosen.filter { existing.add(guideParagraphKey(it)) }
    if (additions.isEmpty()) return draft
    return (listOf(draft.trimEnd()).filter { it.isNotBlank() } + additions).joinToString("\n\n")
}

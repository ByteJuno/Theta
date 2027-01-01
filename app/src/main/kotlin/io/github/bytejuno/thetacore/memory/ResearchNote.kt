package io.github.bytejuno.thetacore.memory

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardOpenOption
import java.util.UUID
import kotlinx.serialization.json.*

internal const val RESEARCH_MIME = "text/markdown"

/** Manually saved research has its own lifetime. It never consumes the rolling briefing budget. */
internal data class ResearchNote(
    val slug: String, val title: String, val content: String, val topic: String,
    val time: Long, val version: String = UUID.randomUUID().toString(),
) {
    init {
        require(validSlug.matches(slug) && title.isNotBlank() && title.length <= 120 && topic.length <= 128)
        require(title.none(Char::isISOControl) && topic.none(Char::isISOControl))
        require(content.isNotBlank() && content.length <= 48_000 && '\u0000' !in content)
        require(version.isNotBlank())
    }

    // Keep even newline-heavy imports within a single Android text layout limit.
    fun displayParts(): List<String> = buildList {
        var start = 0
        while (start < content.length) {
            var end = minOf(content.length, start + 1024)
            if (end < content.length) {
                val line = content.lastIndexOf('\n', end - 1)
                if (line > start + 512) end = line + 1
                if (content[end].isLowSurrogate()) end--
            }
            add(content.substring(start, end))
            start = end
        }
    }

    fun matches(query: String) = listOf(slug, title, topic, content).any { it.contains(query, ignoreCase = true) }
    val filename get() = "$slug.md"
    fun markdown() = "# $title\n\n$content"
    fun json(full: Boolean = true) = buildJsonObject {
        put("slug", slug)
        put("title", title)
        put("topic_key", topic)
        put("time", time)
        put("version", version)
        put("length", content.length)
        if (full) put("content", content)
    }

    companion object {
        val validSlug = Regex("[a-z0-9][a-z0-9_-]{0,63}")
        fun decode(value: JsonObject): ResearchNote {
            fun field(key: String) = value.getValue(key).jsonPrimitive.content
            return ResearchNote(field("slug"), field("title"), field("content"), field("topic_key"),
                field("time").toLong(), field("version"))
        }
    }
}

internal enum class NoteSave { SAVED, CHANGED, FULL, DENIED }

/** User-initiated export only. A note name cannot select another directory or replace a workspace file. */
internal fun ResearchNote.exportCopy(root: File): Boolean {
    val directory = root.canonicalFile.toPath().resolve("briefs")
    try {
        Files.createDirectory(directory)
    } catch (_: FileAlreadyExistsException) {
        require(Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS))
    }
    val temporary = Files.createTempFile(directory, ".$slug-", ".tmp")
    return try {
        Files.write(temporary, markdown().toByteArray(Charsets.UTF_8),
            StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)
        try {
            // Moving a same-directory temporary file publishes the complete copy and,
            // without REPLACE_EXISTING, leaves an already-present workspace file intact.
            Files.move(temporary, directory.resolve(filename))
            true
        } catch (_: FileAlreadyExistsException) {
            false
        }
    } finally {
        Files.deleteIfExists(temporary)
    }
}

package io.github.bytejuno.thetacore.terminal

import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes

internal class LinuxMountsActive : IllegalStateException()

internal data class LinuxFileItem(val name: String, val directory: Boolean, val size: Long)
internal data class LinuxFilePage(
    val entries: List<LinuxFileItem> = emptyList(),
    val more: Boolean = false,
    val text: String? = null,
    val pathLabel: String,
)

private const val PAGE_SIZE = 24
private const val TEXT_LIMIT = 32 * 1024
private const val MAX_ENTRIES = 16_384

private fun String.validSegment() = length in 1..255 && this != "." && this != ".." &&
    none { it == '/' || it == '\\' || it == ':' || it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }

private fun Path.stat() = Files.readAttributes(this, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

// Only called with the manager lock held, containers excluded and mount checks complete.
internal fun readLinuxPage(root: Path, parts: List<String>, page: Int): LinuxFilePage {
    require(parts.size <= 64 && parts.all { it.validSegment() } && page in 0..MAX_ENTRIES / PAGE_SIZE)
    val pathLabel = parts.joinToString("/", prefix = "/")
    val nodes = parts.runningFold(root) { parent, name -> parent.resolve(name) }
    val identities = nodes.mapIndexed { index, path ->
        val stat = path.stat()
        check(stat.isDirectory || index != 0 && index == parts.size && stat.isRegularFile)
        stat.fileKey()
    }
    val target = nodes.last()
    val attrs = target.stat()
    val result = if (attrs.isDirectory) {
        val items = mutableListOf<LinuxFileItem>()
        Files.newDirectoryStream(target).use { stream ->
            for ((index, entry) in stream.withIndex()) {
                check(index < MAX_ENTRIES)
                val name = entry.fileName.toString()
                if (!name.validSegment()) continue
                val child = entry.stat()
                if (child.isDirectory || child.isRegularFile) {
                    items += LinuxFileItem(name, child.isDirectory, child.size())
                }
            }
        }
        items.sortWith(compareByDescending<LinuxFileItem> { it.directory }.thenBy { it.name })
        val start = page * PAGE_SIZE
        LinuxFilePage(items.drop(start).take(PAGE_SIZE), items.size > start + PAGE_SIZE, pathLabel = pathLabel)
    } else {
        check(page == 0 && attrs.isRegularFile && attrs.size() <= TEXT_LIMIT)
        val buf = ByteBuffer.allocate(TEXT_LIMIT + 1)
        Files.newByteChannel(target, READ, NOFOLLOW_LINKS).use { channel ->
            while (buf.hasRemaining() && channel.read(buf) > 0) { /* bounded read */ }
        }
        check(buf.hasRemaining())
        buf.flip()
        val text = Charsets.UTF_8.newDecoder().decode(buf).toString()
        check(text.none { it.isISOControl() && it !in "\t\r\n" })
        LinuxFilePage(text = text, pathLabel = pathLabel)
    }
    nodes.forEachIndexed { i, path ->
        val stat = path.stat()
        check(!stat.isSymbolicLink && stat.fileKey() == identities[i])
    }
    return result
}

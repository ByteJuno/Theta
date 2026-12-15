package io.github.bytejuno.thetacore.workspace

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val WORKSPACE_MIME = "*/*"
internal const val WORKSPACE_EXPORT_MIME = "application/octet-stream"
internal const val FILE_PREVIEW_BYTES = 16 * 1024
internal const val PROJECT_GUIDE_BYTES = 64 * 1024
internal data class BrowserEntry(val path: String, val name: String, val folder: Boolean, val size: Long)
internal data class FilePreview(val text: String?, val truncated: Boolean)

internal class WorkspaceBrowser(private val root: File, private val project: Boolean = false) {
    private fun validName(name: String) = name.isNotBlank() && name != "." && name != ".." &&
        name.none { it == '/' || it == '\\' || it.isISOControl() }

    private fun resolve(relative: String): File {
        var target = if (project) requireProjectDirectory(root) else root.canonicalFile
        if (!project) check(target.isDirectory || target.mkdirs() || target.isDirectory)
        if (relative.isEmpty()) return target
        for (part in relative.split('/')) {
            require(validName(part))
            target = File(target, part)
            require(!Files.isSymbolicLink(target.toPath()) && target.canonicalFile == target)
        }
        return target
    }

    suspend fun entries(path: String): List<BrowserEntry> {
        val directory = resolve(path)
        val context = currentCoroutineContext()
        return checkNotNull(directory.listFiles()).mapNotNull { file ->
            context.ensureActive()
            if (Files.isSymbolicLink(file.toPath()) || !validName(file.name)) return@mapNotNull null
            val folder = file.isDirectory
            if (!folder && !file.isFile) return@mapNotNull null
            val relative = if (path.isEmpty()) file.name else path + '/' + file.name
            BrowserEntry(relative, file.name, folder, if (folder) 0 else file.length())
        }.sortedWith(compareByDescending<BrowserEntry> { it.folder }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    fun createFolder(path: String, name: String) {
        require(validName(name.trim()))
        Files.createDirectory(File(resolve(path), name.trim()).toPath())
    }

    private fun open(path: String): InputStream {
        val file = resolve(path).toPath()
        require(Files.isRegularFile(file, NOFOLLOW_LINKS))
        return Files.newInputStream(file, NOFOLLOW_LINKS)
    }

    fun preview(path: String, byteLimit: Int = FILE_PREVIEW_BYTES): FilePreview = open(path).use { input ->
        require(byteLimit in 1..PROJECT_GUIDE_BYTES)
        val bytes = ByteArray(byteLimit + 1)
        var count = 0
        while (count < bytes.size) {
            val read = input.read(bytes, count, bytes.size - count)
            if (read <= 0) break
            count += read
        }
        val clipped = count > byteLimit
        val data = ByteBuffer.wrap(bytes, 0, minOf(count, byteLimit))
        val chars = java.nio.CharBuffer.allocate(data.remaining())
        val result = Charsets.UTF_8.newDecoder().decode(data, chars, !clipped)
        val text = if (result.isError) null else chars.apply { flip() }.toString().takeUnless { '\u0000' in it }
        FilePreview(text, clipped)
    }

    private suspend fun transfer(input: InputStream, output: OutputStream) {
        val buffer = ByteArray(65536)
        val context = currentCoroutineContext()
        while (true) {
            context.ensureActive()
            val length = input.read(buffer)
            if (length < 0) break
            output.write(buffer, 0, length)
        }
    }

    suspend fun copyIn(path: String, name: String, input: InputStream): String {
        val directory = resolve(path)
        require(validName(name))
        val suffix = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
        for (index in 0..9999) {
            val candidate = if (index == 0) name else name.take(suffix) + " (" + index + ")" + name.drop(suffix)
            val file = File(directory, candidate).toPath()
            val output = try { Files.newOutputStream(file, CREATE_NEW) } catch (_: FileAlreadyExistsException) { continue }
            try {
                output.use { transfer(input, it) }
                return candidate
            } catch (failure: Throwable) {
                runCatching { Files.deleteIfExists(file) }
                throw failure
            }
        }
        throw FileAlreadyExistsException(name)
    }

    suspend fun copyOut(path: String, destination: () -> OutputStream) {
        open(path).use { input -> destination().use { transfer(input, it) } }
    }

    suspend fun importDocument(path: String, resolver: ContentResolver, uri: Uri): String {
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file"
        return checkNotNull(resolver.openInputStream(uri)).use { copyIn(path, name, it) }
    }

    suspend fun exportDocument(path: String, resolver: ContentResolver, uri: Uri) =
        copyOut(path) { checkNotNull(resolver.openOutputStream(uri, "wt")) }
}

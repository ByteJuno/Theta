package io.github.bytejuno.thetacore.plugin

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.File
import java.util.Base64
import java.util.zip.ZipFile

private const val MAX_ICON_BYTES = 64 * 1024
private val iconNames = listOf("icon.png", "icon.webp")
internal fun isPluginIconPath(path: String) = path in iconNames

internal fun readPluginIcon(archive: File, apk: Boolean): ByteArray? {
    ZipFile(archive).use { zip ->
        for (name in iconNames) {
            val entry = zip.getEntry(if (apk) "assets/$name" else name) ?: continue
            if (entry.size !in 1L..MAX_ICON_BYTES.toLong()) continue
            val bytes = ByteArray(entry.size.toInt())
            zip.getInputStream(entry).use { stream ->
                java.io.DataInputStream(stream).readFully(bytes)
                if (stream.read() == -1) return bytes
            }
        }
    }
    return null
}

internal fun decodePluginIcon(bytes: ByteArray): Bitmap? {
    if (bytes.size !in 1..MAX_ICON_BYTES) return null
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    if (opts.outMimeType !in setOf("image/png", "image/webp") ||
        opts.outWidth !in 1..512 || opts.outHeight !in 1..512) return null
    opts.inJustDecodeBounds = false
    opts.inSampleSize = 1
    while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > 128) opts.inSampleSize *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}

private val icons by lazy {
    object : LruCache<String, Bitmap>(2 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount + 2 * key.length
    }
}

/** Called on IO. Only fixed paths in host storage, no package code or remote URLs. */
internal fun loadPluginIcon(files: File, id: String, version: Long?, apk: Boolean, preview: String?): Bitmap? {
    return try {
        if (preview != null) {
            if (preview.length !in 1..16384) return null
            icons.get(preview) ?: decodePluginIcon(Base64.getDecoder().decode(preview))?.also { icons.put(preview, it) }
        } else {
            if (version == null || id.isEmpty() || id == "." || id == ".." || '/' in id || '\\' in id) return null
            val extension = if (apk) "apk" else "zip"
            val archive = pluginPath(files.canonicalFile, "plugins/$id/$version/plugin.$extension")
            if (!archive.isFile) return null
            val key = listOf(archive.path, archive.lastModified(), archive.length()).joinToString(":")
            icons.get(key) ?: readPluginIcon(archive, apk)?.let(::decodePluginIcon)?.also { icons.put(key, it) }
        }
    } catch (_: Exception) {
        null
    }
}

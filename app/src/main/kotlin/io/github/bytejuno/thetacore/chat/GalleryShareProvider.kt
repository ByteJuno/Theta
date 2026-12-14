package io.github.bytejuno.thetacore.chat

import android.content.ClipData
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

private const val SHARE_LIFETIME = 60 * 60 * 1000L
private const val SHARE_FOLDER = "gallery-share"
private const val SHARE_MIME = "image/png"
private val shareName = Regex("Theta-[0-9a-f-]{36}[.]png")

/** Only the individual, read-granted PNG is available. No session or prompt is exported. */
class GalleryShareProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri): String? = resolve(uri)?.let { SHARE_MIME }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor? {
        val file = resolve(uri) ?: return null
        val fields = mapOf(OpenableColumns.DISPLAY_NAME to file.name, OpenableColumns.SIZE to file.length())
        val names = projection?.filter { it in fields } ?: fields.keys.toList()
        return MatrixCursor(names.toTypedArray(), 1).apply { addRow(names.map(fields::getValue)) }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException()
        return ParcelFileDescriptor.open(resolve(uri) ?: throw FileNotFoundException(), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun resolve(uri: Uri): File? {
        val app = context ?: return null
        if (uri.authority != app.packageName + ".gallery.share") return null
        val name = uri.pathSegments.singleOrNull()?.takeIf(shareName::matches) ?: return null
        val directory = File(app.cacheDir, SHARE_FOLDER).canonicalFile
        val file = File(directory, name).canonicalFile
        return file.takeIf { it.parentFile == directory && it.isFile && System.currentTimeMillis() - it.lastModified() < SHARE_LIFETIME }
    }
}

internal fun pruneGalleryShares(context: Context, now: Long = System.currentTimeMillis()) {
    File(context.cacheDir, SHARE_FOLDER).listFiles()?.forEach {
        if (it.isFile && now - it.lastModified() >= SHARE_LIFETIME) it.delete()
    }
}

internal fun galleryShareIntent(context: Context, bytes: ByteArray): Intent {
    val directory = File(context.cacheDir, SHARE_FOLDER)
    check(directory.isDirectory || directory.mkdirs())
    pruneGalleryShares(context)
    val file = File(directory, "Theta-" + java.util.UUID.randomUUID() + ".png")
    check(file.createNewFile())
    try {
        file.writeBytes(bytes)
        val uri = Uri.Builder().scheme("content").authority(context.packageName + ".gallery.share")
            .appendPath(file.name).build()
        return Intent(Intent.ACTION_SEND).apply {
            type = SHARE_MIME
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(null, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } catch (failure: Throwable) {
        file.delete()
        throw failure
    }
}

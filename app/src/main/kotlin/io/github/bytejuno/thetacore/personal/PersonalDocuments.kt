package io.github.bytejuno.thetacore.personal

import android.content.ContentResolver
import android.content.Context
import android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns as Media
import androidx.core.content.edit
import java.security.MessageDigest

/** This grant is independent of terminal mounts, workspace access and automatic backups. */
internal class PersonalFolder(private val app: Context) {
    private val prefs get() = app.getSharedPreferences("personal_sources", Context.MODE_PRIVATE)
    private val resolver get() = app.contentResolver
    private fun stored() = prefs.getString("document_tree", null)?.let(Uri::parse)

    private companion object {
        // Settings and tool calls can use different PersonalFolder instances in this process.
        val grants = Any()
    }

    private fun forget() {
        prefs.edit {
            remove("document_tree")
            remove("owns_document_tree")
            remove(PersonalSource.FILES.key)
        }
    }

    fun current(): Uri? = synchronized(grants) {
        val tree = stored() ?: return null
        val permissions = runCatching { resolver.persistedUriPermissions }.getOrNull() ?: return null
        if (permissions.none { it.uri == tree && it.isReadPermission }) {
            // A future grant for automatic backups must not reactivate a revoked search.
            forget()
            return null
        }
        tree
    }

    fun select(tree: Uri): Boolean = synchronized(grants) {
        if (tree.scheme != ContentResolver.SCHEME_CONTENT || !DocumentsContract.isTreeUri(tree) ||
            tree.authority.isNullOrBlank() || tree.toString().length > 4096) return false
        runCatching {
            val old = stored()
            val previousRead = resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }
            resolver.takePersistableUriPermission(tree, FLAG_GRANT_READ_URI_PERMISSION)
            check(resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission })
            val owned = if (old == tree && previousRead) prefs.getBoolean("owns_document_tree", false) else !previousRead
            if (old != tree) clear()
            prefs.edit {
                putString("document_tree", tree.toString())
                putBoolean("owns_document_tree", owned)
            }
            true
        }.getOrDefault(false)
    }

    fun clear() = synchronized(grants) {
        val old = stored()
        val owned = prefs.getBoolean("owns_document_tree", false)
        forget()
        // Another feature may have obtained read/write access to the same tree in the meantime.
        if (old != null && owned) {
            try {
                if (resolver.persistedUriPermissions.any { it.uri == old && it.isReadPermission && !it.isWritePermission }) {
                    resolver.releasePersistableUriPermission(old, FLAG_GRANT_READ_URI_PERMISSION)
                }
            } catch (_: SecurityException) {
                // The grant was revoked concurrently. Local access has already been forgotten.
            }
        }
    }

    fun search(query: PersonalQuery): List<PersonalHit> {
        require(query.source == PersonalSource.FILES && query.owner == null)
        val tree = checkNotNull(current())
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val fields = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_LAST_MODIFIED)
        val hits = checkNotNull(resolver.query(children, fields, null, null, null)).use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_DOCUMENT_ID)
            val nameColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_DISPLAY_NAME)
            val typeColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_MIME_TYPE)
            val timeColumn = cursor.getColumnIndexOrThrow(Document.COLUMN_LAST_MODIFIED)
            val page = PersonalPage(query)
            var scanned = 0
            while (scanned++ < 2000 && cursor.moveToNext()) {
                val name = cursor.getString(nameColumn) ?: continue
                val mime = cursor.getString(typeColumn) ?: continue
                if (!name.matchesFileName(query.keyword) || mime.isBlank() || mime == Document.MIME_TYPE_DIR) continue
                val stamp = personalTimestampMs(cursor.getLong(timeColumn), seconds = false)
                if (!query.window.contains(stamp)) continue
                val id = cursor.getString(idColumn) ?: continue
                // Document IDs may contain literal filesystem paths. Expose only an opaque reference.
                val tag = MessageDigest.getInstance("SHA-256").digest("$tree#$id".toByteArray())
                    .take(12).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
                page.add(PersonalHit(tag, name, null, stamp))
            }
            page.results()
        }
        check(tree == current())
        return hits
    }
}

private fun String.matchesFileName(keyword: String) =
    isNotBlank() && length <= 1024 && contains(keyword, ignoreCase = true) &&
        none { it == '/' || it == '\\' || it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }

internal fun searchDownloads(resolver: ContentResolver, query: PersonalQuery): List<PersonalHit> {
    require(query.source == PersonalSource.DOWNLOADS && query.owner == null)
    val fields = arrayOf(Media._ID, Media.DISPLAY_NAME, Media.DATE_MODIFIED, Media.IS_DOWNLOAD, Media.IS_PENDING, Media.IS_TRASHED)
    val bounds = query.window.selection(Media.DATE_MODIFIED, seconds = true)
    val where = "${Media.DISPLAY_NAME} LIKE ? ESCAPE '!' AND ${Media.IS_DOWNLOAD}=1 AND ${Media.IS_PENDING}=0 AND ${Media.IS_TRASHED}=0" +
        bounds.joinToString("") { " AND " + it.first }
    val args = (listOf(literalPattern(query.keyword)) + bounds.map { it.second }).toTypedArray()
    return checkNotNull(resolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, fields,
        where, args, personalTimeOrder(Media.DATE_MODIFIED, query.oldestFirst))).use { cursor ->
        val id = cursor.getColumnIndexOrThrow(Media._ID)
        val title = cursor.getColumnIndexOrThrow(Media.DISPLAY_NAME)
        val time = cursor.getColumnIndexOrThrow(Media.DATE_MODIFIED)
        val download = cursor.getColumnIndexOrThrow(Media.IS_DOWNLOAD)
        val pending = cursor.getColumnIndexOrThrow(Media.IS_PENDING)
        val trashed = cursor.getColumnIndexOrThrow(Media.IS_TRASHED)
        buildList {
            var matched = 0
            while (size < query.limit && cursor.moveToNext()) {
                val name = cursor.getString(title) ?: continue
                if (!name.matchesFileName(query.keyword) || cursor.getInt(download) != 1 ||
                    cursor.isNull(pending) || cursor.getInt(pending) != 0 ||
                    cursor.isNull(trashed) || cursor.getInt(trashed) != 0) continue
                val stamp = personalTimestampMs(cursor.getLong(time), seconds = true)
                if (!query.window.contains(stamp) || matched++ < query.offset) continue
                add(PersonalHit(cursor.getLong(id).toString(), name, null, stamp))
            }
        }
    }
}

package io.github.bytejuno.thetacore.personal

import android.Manifest.permission.*
import android.content.Context
import androidx.core.content.edit
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.CallLog.Calls
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns as Media
import io.github.bytejuno.thetacore.calendar.AndroidAgendaStore
import io.github.bytejuno.thetacore.calendar.agendaAllowed
import io.github.bytejuno.thetacore.calendar.displayInstant
import io.github.bytejuno.thetacore.notification.NotificationRuntime
import java.time.LocalDate
import java.time.ZoneId

internal fun PersonalSource.permissions() = when (this) {
    PersonalSource.CONTACTS -> arrayOf(READ_CONTACTS)
    PersonalSource.CALLS -> arrayOf(READ_CALL_LOG)
    PersonalSource.IMAGES, PersonalSource.WECHAT_IMAGES, PersonalSource.QQ_IMAGES -> if (Build.VERSION.SDK_INT >= 34)
        arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED) else arrayOf(READ_MEDIA_IMAGES)
    PersonalSource.AUDIO, PersonalSource.RECORDINGS -> arrayOf(READ_MEDIA_AUDIO)
    PersonalSource.FILES, PersonalSource.DOWNLOADS,
    PersonalSource.NOTIFICATIONS, PersonalSource.HISTORY, PersonalSource.CALENDAR -> emptyArray()
}

internal class AndroidPersonalStore(private val app: Context) : PersonalStore {
    val folder = PersonalFolder(app)
    private val settings get() = app.getSharedPreferences("personal_sources", Context.MODE_PRIVATE)
    fun enabled(source: PersonalSource) = settings.getBoolean(source.key, false)

    fun available(source: PersonalSource): Boolean = when (source) {
        PersonalSource.NOTIFICATIONS, PersonalSource.HISTORY -> NotificationRuntime.history(app).refresh().readable
        PersonalSource.CALENDAR -> app.agendaAllowed(false)
        PersonalSource.FILES -> folder.current() != null
        PersonalSource.DOWNLOADS -> true
        else -> source.permissions().any { app.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }

    override fun allowed(source: PersonalSource) = enabled(source) && available(source)

    fun toggle(source: PersonalSource, value: Boolean) {
        val next = value && available(source)
        settings.edit { putBoolean(source.key, next) }
        if (source == PersonalSource.FILES && !next) folder.clear()
        if (source == PersonalSource.HISTORY) NotificationRuntime.history(app).retainDismissed(next)
    }

    override fun find(query: PersonalQuery): List<PersonalHit> {
        check(allowed(query.source))
        return when (query.source) {
            PersonalSource.NOTIFICATIONS, PersonalSource.HISTORY -> checkNotNull(NotificationRuntime.history(app)
                .recent(query.limit, query.owner, query.keyword.takeIf { !query.timeOnly }, includeDismissed = query.source == PersonalSource.HISTORY,
                    fromMs = query.window.start, untilMs = query.window.end, offset = query.offset,
                    oldestFirst = query.oldestFirst)).map {
                PersonalHit(it.postedAtEpochMs.toString(), it.title.ifEmpty { it.appName }, it.text,
                    it.postedAtEpochMs, it.packageName)
            }
            PersonalSource.FILES -> folder.search(query)
            PersonalSource.DOWNLOADS -> searchDownloads(app.contentResolver, query)
            PersonalSource.CALENDAR -> {
                val zone = ZoneId.systemDefault()
                val today = LocalDate.now(zone)
                fun day(offset: Long) = today.plusDays(offset).atStartOfDay(zone).toInstant().toEpochMilli()
                val start = maxOf(day(-7), query.window.start ?: 0L)
                val end = minOf(day(31), query.window.end ?: Long.MAX_VALUE)
                if (start >= end) return emptyList()
                val page = PersonalPage(query)
                AndroidAgendaStore(app).visitInstances(start, end, query.keyword) {
                    val stamp = displayInstant(it.start, it.allDay, zone)
                    if (stamp in start until end) page.add(PersonalHit(it.id.toString(), it.title, it.location, stamp))
                    true
                }
                page.results()
            }
            PersonalSource.CONTACTS -> lookup(query, Phone.CONTENT_URI, Phone.DISPLAY_NAME, Phone.NUMBER,
                null)
            PersonalSource.CALLS -> lookup(query, Calls.CONTENT_URI, Calls.CACHED_NAME, Calls.NUMBER,
                Calls.DATE)
            PersonalSource.IMAGES, PersonalSource.WECHAT_IMAGES, PersonalSource.QQ_IMAGES,
            PersonalSource.AUDIO, PersonalSource.RECORDINGS -> {
                val fixed = query.source.fixedOwner
                require(fixed == null || query.owner == fixed)
                val images = query.source == PersonalSource.IMAGES || fixed != null
                lookup(query, if (images) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                    Media.DISPLAY_NAME, if (images) Media.BUCKET_DISPLAY_NAME else MediaStore.Audio.Media.ALBUM,
                    Media.DATE_ADDED, media = true)
            }
        }
    }

    private fun lookup(query: PersonalQuery, uri: Uri, title: String, detail: String,
        time: String?, media: Boolean = false): List<PersonalHit> {
        val owner = Media.OWNER_PACKAGE_NAME.takeIf { media }
        val recording = MediaStore.Audio.AudioColumns.IS_RECORDING.takeIf { query.source == PersonalSource.RECORDINGS }
        val fields = listOfNotNull("_id", title, detail, time, owner, recording).toTypedArray()
        val pattern = if (query.timeOnly) null else literalPattern(query.keyword)
        val bounds = time?.let { query.window.selection(it, media) }.orEmpty()
        val where = buildList {
            if (pattern != null) add("($title LIKE ? ESCAPE '!' OR $detail LIKE ? ESCAPE '!')")
            if (query.owner != null) add("$owner = ?")
            if (recording != null) add("$recording = 1")
            addAll(bounds.map { it.first })
        }.joinToString(" AND ")
        val args = (listOfNotNull(pattern, pattern, query.owner) + bounds.map { it.second }).toTypedArray()
        val order = if (time == null) "$title ASC, _id ASC" else personalTimeOrder(time, query.oldestFirst)
        return checkNotNull(app.contentResolver.query(uri, fields, where, args, order)).use { cursor ->
            buildList {
                var matched = 0
                while (size < query.limit && cursor.moveToNext()) {
                    val first = cursor.getString(1).orEmpty()
                    val second = cursor.getString(2).orEmpty()
                    val pkg = owner?.let { cursor.getString(cursor.getColumnIndexOrThrow(it)) }
                    // Do not disclose unrelated rows even if a provider ignores the selection.
                    if (query.owner != null && pkg != query.owner) continue
                    if (recording != null && cursor.getInt(cursor.getColumnIndexOrThrow(recording)) != 1) continue
                    if (first.isBlank() && second.isBlank()) continue
                    if (!query.timeOnly && !first.contains(query.keyword, true) && !second.contains(query.keyword, true)) continue
                    val stamp = time?.let { personalTimestampMs(cursor.getLong(cursor.getColumnIndexOrThrow(it)), media) }
                    if (!query.window.contains(stamp) || matched++ < query.offset) continue
                    add(PersonalHit(cursor.getLong(0).toString(), first.ifBlank { second },
                        second.takeIf { first.isNotBlank() }, stamp, pkg))
                }
            }
        }
    }
}

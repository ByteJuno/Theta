package io.github.bytejuno.thetacore.calendar

import android.Manifest.permission.READ_CALENDAR
import android.Manifest.permission.WRITE_CALENDAR
import android.content.ContentProviderOperation as Op
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars as C
import android.provider.CalendarContract.Events as E
import android.provider.CalendarContract.Instances as I
import android.provider.CalendarContract.Reminders as R
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

private const val ACCESS = "calendar_tools"
private const val CAN_READ = "read"
private const val CAN_WRITE = "write"

internal fun Context.agendaAllowed(write: Boolean): Boolean {
    val prefs = getSharedPreferences(ACCESS, Context.MODE_PRIVATE)
    fun allowed(key: String, permission: String) = prefs.getBoolean(key, false) &&
        checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    return allowed(CAN_READ, READ_CALENDAR) && (!write || allowed(CAN_WRITE, WRITE_CALENDAR))
}

internal fun Context.setAgendaAllowed(write: Boolean, enabled: Boolean) {
    val prefs = getSharedPreferences(ACCESS, Context.MODE_PRIVATE).edit()
    prefs.putBoolean(if (write) CAN_WRITE else CAN_READ, enabled)
    if (!write && !enabled) prefs.putBoolean(CAN_WRITE, false)
    prefs.apply()
}

private fun Cursor.long(key: String) = getLong(getColumnIndexOrThrow(key))
private fun Cursor.text(key: String) = getString(getColumnIndexOrThrow(key)).orEmpty()
private val basic = arrayOf(E.CALENDAR_ID, E.TITLE, E.EVENT_TIMEZONE, E.ALL_DAY, E.EVENT_LOCATION)

internal fun displayInstant(ms: Long, allDay: Boolean, zone: ZoneId): Long =
    if (!allDay) ms else Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC)
        .toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()

internal class AndroidAgendaStore(private val app: Context) : AgendaStore {
    private val resolver get() = app.contentResolver
    override fun permitted(write: Boolean) = app.agendaAllowed(write)

    override fun calendars(): List<Agenda> {
        check(permitted(false))
        return checkNotNull(resolver.query(C.CONTENT_URI, arrayOf(C._ID, C.CALENDAR_DISPLAY_NAME, C.CALENDAR_ACCESS_LEVEL),
            C.CALENDAR_ACCESS_LEVEL + ">=?", arrayOf(C.CAL_ACCESS_READ.toString()), C._ID)).use { cursor ->
            buildList {
                while (cursor.moveToNext() && size < MAX_LISTED_CALENDARS) add(Agenda(cursor.long(C._ID),
                    cursor.text(C.CALENDAR_DISPLAY_NAME).take(150), cursor.long(C.CALENDAR_ACCESS_LEVEL) >= C.CAL_ACCESS_CONTRIBUTOR))
            }
        }
    }

    override fun instances(start: Long, end: Long, limit: Int, filter: String): List<Appointment> = buildList {
        if (limit <= 0) return@buildList
        visitInstances(start, end, filter) {
            add(it)
            size < limit
        }
    }

    override fun search(query: AgendaSearch): List<Appointment> {
        val page = AgendaPage(query)
        visitInstances(query.start, query.end, query.keyword, query.zone,
            matchDescription = query.keyword.isNotEmpty(), includeInstant = true) {
            page.add(it)
            true
        }
        return page.rows()
    }

    internal fun visitInstances(start: Long, end: Long, filter: String,
        zone: ZoneId = ZoneId.systemDefault(), matchDescription: Boolean = false,
        includeInstant: Boolean = false, visit: (Appointment) -> Boolean) {
        check(permitted(false))
        // Instances expands recurring events. All-day values are UTC dates, even west of UTC.
        val uri = I.CONTENT_URI.buildUpon().appendPath((start - ONE_DAY_MS).toString())
            .appendPath((end + ONE_DAY_MS).toString()).build()
        val projection = basic + arrayOf(I.EVENT_ID, I.BEGIN, I.END) +
            (if (matchDescription) arrayOf(I.DESCRIPTION) else emptyArray())
        checkNotNull(resolver.query(uri, projection,
            "(${I.STATUS} IS NULL OR ${I.STATUS} != ?) AND ${I.VISIBLE}=1",
            arrayOf(E.STATUS_CANCELED.toString()), "${I.BEGIN}, ${I.EVENT_ID}")).use { cursor ->
            while (cursor.moveToNext()) {
                val allDay = cursor.long(I.ALL_DAY) != 0L
                val from = cursor.long(I.BEGIN)
                val until = cursor.long(I.END)
                val localStart = displayInstant(from, allDay, zone)
                val localEnd = displayInstant(until, allDay, zone)
                if (localStart >= end || (localEnd <= start && !(includeInstant && localStart == start && localEnd == start))) continue
                val title = cursor.text(I.TITLE)
                val place = cursor.text(I.EVENT_LOCATION)
                if (!title.contains(filter, true) && !place.contains(filter, true) &&
                    !(matchDescription && cursor.text(I.DESCRIPTION).contains(filter, true))) continue
                if (!visit(Appointment(cursor.long(I.EVENT_ID), cursor.long(I.CALENDAR_ID), title.take(256),
                    from, until, cursor.text(I.EVENT_TIMEZONE), allDay, place.take(256), editable = false))) break
            }
        }
    }

    override fun occurrenceEnd(event: Appointment, start: Long): Long? {
        check(permitted(false))
        val uri = I.CONTENT_URI.buildUpon().appendPath((start - ONE_DAY_MS).toString())
            .appendPath((start + ONE_DAY_MS).toString()).build()
        val where = "${I.EVENT_ID}=? AND ${I.CALENDAR_ID}=? AND ${I.BEGIN}=? AND ${I.VISIBLE}=1" +
            " AND (${I.STATUS} IS NULL OR ${I.STATUS} != ?)"
        val args = arrayOf(event.id.toString(), event.calendar.toString(), start.toString(), E.STATUS_CANCELED.toString())
        return checkNotNull(resolver.query(uri, arrayOf(I.END, I.ALL_DAY), where, args, null)).use { cursor ->
            if (!cursor.moveToFirst() || cursor.isNull(0) || (cursor.long(I.ALL_DAY) != 0L) != event.allDay) return@use null
            val end = cursor.long(I.END)
            if (cursor.moveToNext()) null else end
        }
    }

    override fun event(id: Long): Appointment? {
        check(permitted(false) && id > 0)
        val projection = basic + arrayOf(E.DTSTART, E.DTEND, E.DESCRIPTION, E.RRULE, E.RDATE, E.ORIGINAL_ID,
            E.HAS_ATTENDEE_DATA, E.HAS_EXTENDED_PROPERTIES, E.STATUS, E.ACCESS_LEVEL, E.AVAILABILITY)
        return checkNotNull(resolver.query(ContentUris.withAppendedId(E.CONTENT_URI, id), projection,
            "${E.DELETED}=0", null, null)).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val minutes = mutableListOf<Int>()
            val title = cursor.text(E.TITLE)
            val location = cursor.text(E.EVENT_LOCATION)
            val description = cursor.text(E.DESCRIPTION)
            val rule = cursor.text(E.RRULE)
            val dates = cursor.text(E.RDATE)
            val original = cursor.text(E.ORIGINAL_ID)
            val hasEnd = !cursor.isNull(cursor.getColumnIndexOrThrow(E.DTEND))
            var simple = hasEnd && rule.isEmpty() && dates.isEmpty() && original.isEmpty() &&
                cursor.long(E.HAS_ATTENDEE_DATA) == 0L &&
                cursor.long(E.HAS_EXTENDED_PROPERTIES) == 0L && cursor.long(E.DTEND) > cursor.long(E.DTSTART) &&
                cursor.long(E.STATUS) != E.STATUS_CANCELED.toLong() && cursor.long(E.ACCESS_LEVEL) == E.ACCESS_DEFAULT.toLong() &&
                cursor.long(E.AVAILABILITY) == E.AVAILABILITY_BUSY.toLong() &&
                title.length in 1..256 && location.length <= 256 && description.length <= 2000
            checkNotNull(resolver.query(R.CONTENT_URI, arrayOf(R.MINUTES, R.METHOD), "${R.EVENT_ID}=?",
                arrayOf(id.toString()), R.MINUTES)).use { reminders ->
                while (reminders.moveToNext()) {
                    val time = reminders.long(R.MINUTES).toInt()
                    if (reminders.long(R.METHOD) != R.METHOD_ALERT.toLong() || time !in 0..40_320 ||
                        minutes.size >= 5 || time in minutes) simple = false
                    minutes += time
                }
            }
            Appointment(id, cursor.long(E.CALENDAR_ID), title, cursor.long(E.DTSTART), cursor.long(E.DTEND),
                cursor.text(E.EVENT_TIMEZONE), cursor.long(E.ALL_DAY) != 0L, location, description, minutes, simple,
                rule, dates, original.toLongOrNull(), hasEnd)
        }
    }

    private fun values(event: Appointment) = ContentValues().apply {
        put(E.TITLE, event.title)
        put(E.DTSTART, event.start)
        put(E.DTEND, event.end)
        put(E.EVENT_TIMEZONE, event.zone)
        put(E.ALL_DAY, if (event.allDay) 1 else 0)
        put(E.EVENT_LOCATION, event.location)
        put(E.DESCRIPTION, event.description)
        put(E.HAS_ALARM, if (event.reminders.isEmpty()) 0 else 1)
    }

    override fun apply(changes: List<Change>): List<Long?> {
        check(permitted(true))
        val ops = arrayListOf<Op>()
        val indices = changes.map { change ->
            val old = change.before
            val next = change.after
            val uri = old?.let { ContentUris.withAppendedId(E.CONTENT_URI, it.id) }
            if (old != null) {
                // Guard the provider transaction against changes since the preview.
                val where = listOf(E.CALENDAR_ID, E.DTSTART, E.DTEND, E.TITLE, E.EVENT_TIMEZONE, E.ALL_DAY,
                    E.DESCRIPTION, E.EVENT_LOCATION).joinToString(" AND ") { "($it=? OR ($it IS NULL AND ?=''))" }
                val args = arrayOf(old.calendar.toString(), old.start.toString(), old.end.toString(), old.title,
                    old.zone, if (old.allDay) "1" else "0", old.description, old.location).flatMap { listOf(it, it) }.toTypedArray()
                ops += Op.newAssertQuery(requireNotNull(uri)).withSelection(
                    "$where AND ${E.DELETED}=0 AND ${E.ORIGINAL_ID} IS NULL" +
                        " AND (${E.RRULE} IS NULL OR ${E.RRULE}='') AND (${E.RDATE} IS NULL OR ${E.RDATE}='')" +
                        " AND COALESCE(${E.HAS_ATTENDEE_DATA},0)=0 AND COALESCE(${E.HAS_EXTENDED_PROPERTIES},0)=0" +
                        " AND COALESCE(${E.STATUS},0)!=${E.STATUS_CANCELED} AND COALESCE(${E.ACCESS_LEVEL},0)=${E.ACCESS_DEFAULT}" +
                        " AND COALESCE(${E.AVAILABILITY},0)=${E.AVAILABILITY_BUSY}", args)
                    .withExpectedCount(1).build()
                ops += Op.newAssertQuery(R.CONTENT_URI).withSelection("${R.EVENT_ID}=?", arrayOf(old.id.toString()))
                    .withExpectedCount(old.reminders.size).build()
                for (minute in old.reminders) {
                    ops += Op.newAssertQuery(R.CONTENT_URI).withSelection("${R.EVENT_ID}=? AND ${R.MINUTES}=? AND ${R.METHOD}=?",
                        arrayOf(old.id.toString(), minute.toString(), R.METHOD_ALERT.toString())).withExpectedCount(1).build()
                }
            }
            val idx = ops.size
            when {
                next == null -> ops += Op.newDelete(requireNotNull(uri)).withExpectedCount(1).build()
                old == null -> ops += Op.newInsert(E.CONTENT_URI).withValues(values(next))
                    .withValue(E.CALENDAR_ID, next.calendar).build()
                else -> ops += Op.newUpdate(requireNotNull(uri)).withValues(values(next)).withExpectedCount(1).build()
            }
            if (next != null && next.reminders != old?.reminders) {
                if (old != null) ops += Op.newDelete(R.CONTENT_URI).withSelection("${R.EVENT_ID}=?",
                    arrayOf(old.id.toString())).withExpectedCount(old.reminders.size).build()
                for (minute in next.reminders) {
                    val insert = Op.newInsert(R.CONTENT_URI).withValue(R.MINUTES, minute).withValue(R.METHOD, R.METHOD_ALERT)
                    if (old == null) insert.withValueBackReference(R.EVENT_ID, idx) else insert.withValue(R.EVENT_ID, old.id)
                    ops += insert.build()
                }
            }
            idx
        }
        val results = resolver.applyBatch(CalendarContract.AUTHORITY, ops)
        return changes.mapIndexed { i, change ->
            when {
                change.after == null -> null
                change.before != null -> change.before.id
                else -> ContentUris.parseId(requireNotNull(results[indices[i]].uri))
            }
        }
    }
}

package io.github.bytejuno.thetacore.calendar

import android.Manifest
import android.app.Application
import android.content.*
import android.content.pm.ProviderInfo
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.CalendarContract
import io.github.bytejuno.thetacore.personal.AndroidPersonalStore
import io.github.bytejuno.thetacore.personal.PersonalQuery
import io.github.bytejuno.thetacore.personal.PersonalSource
import io.github.bytejuno.thetacore.personal.PersonalTimeWindow
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class CalendarProviderTest {
    /** Exercise the actual ContentProviderOperations, including assert queries and reminder back references. */
    private class Provider(val db: SQLiteDatabase) : ContentProvider() {
        override fun onCreate(): Boolean {
            db.execSQL("""CREATE TABLE events (_id INTEGER PRIMARY KEY, calendar_id INTEGER, title TEXT,
                dtstart INTEGER, dtend INTEGER, eventTimezone TEXT, allDay INTEGER, eventLocation TEXT,
                description TEXT, hasAlarm INTEGER, rrule TEXT, rdate TEXT, original_id INTEGER,
                hasAttendeeData INTEGER DEFAULT 0, hasExtendedProperties INTEGER DEFAULT 0,
                eventStatus INTEGER, accessLevel INTEGER DEFAULT 0, availability INTEGER DEFAULT 0,
                deleted INTEGER DEFAULT 0)""")
            db.execSQL("CREATE TABLE reminders (_id INTEGER PRIMARY KEY, event_id INTEGER, minutes INTEGER, method INTEGER)")
            db.execSQL("""CREATE TABLE instances (event_id INTEGER, calendar_id INTEGER, title TEXT,
                begin INTEGER, end INTEGER, eventTimezone TEXT, allDay INTEGER, eventLocation TEXT,
                eventStatus INTEGER, visible INTEGER, description TEXT)""")
            return true
        }
        override fun getType(uri: Uri): String? = null
        private fun table(uri: Uri) = uri.pathSegments.first()
        private fun where(uri: Uri, selection: String?): String? {
            if (table(uri) == "instances") {
                val (_, _, from, until) = uri.pathSegments
                return "begin < $until AND end > $from AND ($selection)"
            }
            if (uri.pathSegments.size == 1) return selection
            val id = "_id=" + ContentUris.parseId(uri)
            return if (selection == null) id else "$id AND ($selection)"
        }
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?) =
            db.query(table(uri), projection, where(uri, selection), args, null, null, sort)
        override fun insert(uri: Uri, values: ContentValues?) =
            ContentUris.withAppendedId(uri, db.insertOrThrow(table(uri), null, requireNotNull(values)))
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) =
            db.update(table(uri), requireNotNull(values), where(uri, selection), args)
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) =
            db.delete(table(uri), where(uri, selection), args)
    }

    private fun exercise(block: (AndroidAgendaStore, SQLiteDatabase) -> Unit) {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
        app.setAgendaAllowed(false, true)
        app.setAgendaAllowed(true, true)
        SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?).use { db ->
            val provider = Provider(db)
            provider.attachInfo(app, ProviderInfo().apply { authority = CalendarContract.AUTHORITY; exported = true })
            ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, provider)
            block(AndroidAgendaStore(app), db)
        }
    }

    private val sample = Appointment(0, 5, "Discussion", 36_000_000, 40_000_000, "Asia/Shanghai", reminders = listOf(5, 15))

    @Test fun thirtyEventsRetainSeparateReminderBackReferencesThroughUndo() = exercise { store, _ ->
        val events = List(30) { i ->
            sample.copy(title = "Row $i", reminders = List(5) { i * 5 + it })
        }
        val created = store.apply(events.map { Change(null, it) }).mapIndexed { index, id ->
            val row = requireNotNull(store.event(requireNotNull(id)))
            assertEquals(events[index].copy(id = id), row)
            row
        }
        assertEquals(30, created.map { it.id }.distinct().size)
        store.apply(created.map { Change(it, null) })
        created.forEach { assertNull(store.event(it.id)) }
    }

    @Test fun remindersAreBoundToTheirOwnInsertAndCanBeReplaced() = exercise { store, db ->
        val other = sample.copy(title = "Other", reminders = listOf(7))
        val (a, b) = store.apply(listOf(Change(null, sample), Change(null, other))).map { requireNotNull(it) }
        val before = sample.copy(id = a)
        assertEquals(before, store.event(a))
        assertEquals(other.copy(id = b), store.event(b))
        db.execSQL("UPDATE events SET description=NULL, eventLocation=NULL WHERE _id=$a")
        val updated = before.copy(title = "Moved", reminders = listOf(30))
        assertEquals(listOf(a), store.apply(listOf(Change(before, updated))))
        assertEquals(updated, store.event(a))
        store.apply(listOf(Change(updated, null)))
        assertNull(store.event(a))
        assertEquals(other.copy(id = b), store.event(b))
    }

    @Test fun personalCalendarPagesVisibleMatchingStartsAndInterpretsAllDayInDeviceZone() = exercise { _, db ->
        val app = RuntimeEnvironment.getApplication()
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val start = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = start + 60_000
        val allDayStart = today.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        fun add(id: Int, from: Long, to: Long, title: String = "Discussion", visible: Int = 1,
            status: Int? = null, allDay: Int = 0) {
            db.execSQL("INSERT INTO instances VALUES(?,5,?,?,?,'UTC',?,'Room',?,?,NULL)",
                arrayOf<Any?>(id, title, from, to, allDay, status, visible))
        }
        add(1, start - 60_000, end)
        add(2, allDayStart, allDayStart + 86_400_000, allDay = 1)
        add(3, start + 1_000, end)
        add(4, start + 1_000, end, status = CalendarContract.Events.STATUS_CANCELED)
        add(5, start + 1_000, end, visible = 0)
        add(6, start + 1_000, end, title = "Other")
        add(7, start + 2_000, end)
        add(8, end, end + 60_000)
        val store = AndroidPersonalStore(app)
        store.toggle(PersonalSource.CALENDAR, true)
        val query = PersonalQuery(PersonalSource.CALENDAR, "Discussion", 2, null,
            window = PersonalTimeWindow(start, end), oldestFirst = true)
        assertEquals(listOf("2", "3"), store.find(query).map { it.record })
        assertEquals(start, requireNotNull(store.find(query).first().timeMs))
        assertEquals(listOf("3", "7"), store.find(query.copy(offset = 1)).map { it.record })
        assertEquals(listOf("7", "3"), store.find(query.copy(oldestFirst = false)).map { it.record })
    }

    @Test fun agendaSearchMatchesNotesAndPagesVisibleOccurrencesInLocalTime() = exercise { store, db ->
        val zone = ZoneId.of("America/Los_Angeles")
        val date = LocalDate.of(2025, 3, 9)
        val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val utc = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        fun add(id: Int, from: Long, to: Long, note: String = "Bring COUPON 50%_", allDay: Int = 0,
            visible: Int = 1, status: Int? = null) {
            db.execSQL("INSERT INTO instances VALUES(?,5,'Meeting',?,?,'UTC',?,'Room',?,?,?)",
                arrayOf<Any?>(id, from, to, allDay, status, visible, note))
        }
        add(1, utc, utc + ONE_DAY_MS, allDay = 1)
        add(3, start, start, note = "Exact coupon 50%_")
        add(4, start + 5, start + 10, note = "Different coupon 50abc")
        add(5, start + 1_000, start + 2_000)
        add(6, start + 3_000, start + 4_000, visible = 0)
        add(7, start + 3_000, start + 4_000, status = CalendarContract.Events.STATUS_CANCELED)
        add(8, end, end + 10)
        add(5, start + 4_000, start + 5_000)
        val query = AgendaSearch(start, end, "coupon 50%_", 2, 0, AgendaOrder.OLDEST, zone)
        val head = store.search(query)
        assertEquals(listOf(1L, 3L, 5L), head.map { it.id })
        assertTrue(head.all { it.description.isEmpty() })
        val tail = store.search(query.copy(offset = 2))
        assertEquals(listOf(5L, 5L), tail.map { it.id })
        assertEquals(listOf(start + 1_000, start + 4_000), tail.map { it.start })
        assertEquals(listOf(5L, 5L, 1L), store.search(query.copy(order = AgendaOrder.NEWEST)).map { it.id })
        assertTrue(store.instances(start, end, 10, "coupon").isEmpty())
        RuntimeEnvironment.getApplication().setAgendaAllowed(false, false)
        assertThrows(IllegalStateException::class.java) { store.search(query) }
    }

    @Test fun searchTimesResolveOnlyTheExactVisibleOccurrenceWithNoSeriesEnd() = exercise { store, db ->
        val id = requireNotNull(store.apply(listOf(Change(null, sample))).single())
        db.execSQL("UPDATE events SET rrule='FREQ=WEEKLY', dtend=NULL WHERE _id=$id")
        val series = requireNotNull(store.event(id))
        assertFalse(series.editable)
        assertEquals(JsonNull, series.json()["end_ms"])
        assertEquals("FREQ=WEEKLY", series.rule)
        val instant = sample.start + 7 * ONE_DAY_MS
        val until = instant + 1_800_000L
        fun insert(event: Long = id, start: Long = instant, visible: Int = 1, status: Int? = null) {
            db.execSQL("INSERT INTO instances VALUES(?,5,'Discussion',?,?,'Asia/Shanghai',0,'',?,?,NULL)",
                arrayOf<Any?>(event, start, until, status, visible))
        }
        insert(event = id + 1)
        insert(start = instant - 1)
        insert(visible = 0)
        insert(status = CalendarContract.Events.STATUS_CANCELED)
        assertNull(store.occurrenceEnd(series, instant))
        insert()
        val service = AgendaService(store)
        val rows = service.query("A", buildJsonObject {
            put("action", "search")
            put("start_ms", instant)
            put("end_ms", until)
        }).getValue("events").jsonArray.map { it.jsonObject }
        val match = rows.single { it["id"] == JsonPrimitive(id) && it["start_ms"] == JsonPrimitive(instant) }
        val result = service.query("A", buildJsonObject {
            put("action", "read")
            put("id", match.getValue("id"))
            put("occurrence_start_ms", match.getValue("start_ms"))
        })
        assertEquals(JsonPrimitive(until), result["end_ms"])
        assertEquals(JsonPrimitive(instant), result["start_ms"])
        assertEquals(JsonPrimitive(sample.start), result["event_start_ms"])
        assertEquals(JsonPrimitive(false), result["editable"])
        assertEquals(sample.reminders, result.getValue("reminders").jsonArray.map { it.jsonPrimitive.int })
        assertNull(store.occurrenceEnd(series.copy(calendar = 9), instant))
        insert()
        assertNull(store.occurrenceEnd(series, instant))
        RuntimeEnvironment.getApplication().setAgendaAllowed(false, false)
        assertThrows(IllegalStateException::class.java) { store.occurrenceEnd(series, instant) }
    }

    @Test fun allDayOccurrencesUseTheRawUtcDateAndRespectExceptions() = exercise { store, db ->
        val start = LocalDate.of(2026, 3, 8).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val end = start + ONE_DAY_MS
        val row = sample.copy(start = start, end = end, allDay = true, zone = "UTC")
        val id = requireNotNull(store.apply(listOf(Change(null, row))).single())
        db.execSQL("UPDATE events SET original_id=400 WHERE _id=$id")
        db.execSQL("INSERT INTO instances VALUES(?,5,'Discussion',?,?,'UTC',1,'',NULL,1,NULL)", arrayOf(id, start, end))
        val event = requireNotNull(store.event(id))
        assertEquals(400L, event.originalId)
        assertFalse(event.editable)
        assertEquals(end, store.occurrenceEnd(event, start))
        assertNull(store.occurrenceEnd(event.copy(allDay = false), start))
        assertNull(store.occurrenceEnd(event, displayInstant(start, true, ZoneId.of("America/Los_Angeles"))))
    }

    @Test fun lateReminderOrRecurrenceChangeRejectsDeletion() = exercise { store, db ->
        val id = requireNotNull(store.apply(listOf(Change(null, sample))).single())
        val deletion = Change(store.event(id), null)
        db.execSQL("UPDATE reminders SET minutes=8 WHERE minutes=5")
        assertThrows(OperationApplicationException::class.java) { store.apply(listOf(deletion)) }
        assertEquals(listOf(8, 15), store.event(id)?.reminders)
        db.execSQL("UPDATE reminders SET minutes=5 WHERE minutes=8")
        db.execSQL("UPDATE events SET rdate='20270101T120000Z'")
        assertThrows(OperationApplicationException::class.java) { store.apply(listOf(deletion)) }
        assertEquals(false, store.event(id)?.editable)
    }
}

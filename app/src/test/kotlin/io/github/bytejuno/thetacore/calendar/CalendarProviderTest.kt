package io.github.bytejuno.thetacore.calendar

import android.Manifest
import android.app.Application
import android.content.*
import android.content.pm.ProviderInfo
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.CalendarContract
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
            return true
        }
        override fun getType(uri: Uri): String? = null
        private fun table(uri: Uri) = uri.pathSegments.first()
        private fun where(uri: Uri, selection: String?): String? {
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

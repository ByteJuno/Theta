package io.github.bytejuno.thetacore.personal

import android.Manifest
import android.app.Application
import android.content.*
import android.content.pm.ProviderInfo
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.provider.MediaStore
import io.github.bytejuno.thetacore.UiStrings
import io.github.bytejuno.thetacore.calendar.setAgendaAllowed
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
class PersonalAccessTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun grantsAreIndependentAndInitiallyOff() {
        val store = AndroidPersonalStore(app)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG)
        assertTrue(PersonalSource.entries.none(store::allowed))
        store.toggle(PersonalSource.CONTACTS, true)
        assertTrue(store.allowed(PersonalSource.CONTACTS))
        assertFalse(store.allowed(PersonalSource.CALLS))
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
        assertFalse(store.allowed(PersonalSource.CONTACTS))
        store.toggle(PersonalSource.CONTACTS, false)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        assertFalse(store.allowed(PersonalSource.CONTACTS))
    }

    @Test fun calendarRequiresBothSwitches() {
        val store = AndroidPersonalStore(app)
        shadowOf(app).grantPermissions(Manifest.permission.READ_CALENDAR)
        store.toggle(PersonalSource.CALENDAR, true)
        assertFalse(store.allowed(PersonalSource.CALENDAR))
        app.setAgendaAllowed(false, true)
        assertFalse(store.allowed(PersonalSource.CALENDAR))
        store.toggle(PersonalSource.CALENDAR, true)
        assertTrue(store.allowed(PersonalSource.CALENDAR))
        app.setAgendaAllowed(false, false)
        assertFalse(store.allowed(PersonalSource.CALENDAR))
    }

    @Test fun approvalShowsActualQueryPackageAndLimit() {
        val review = personalReview("""{"query":"notes","source":"images","package":"com.test","limit":8}""", UiStrings(app.resources))
        assertTrue(review.contains("notes") && review.contains("com.test") && review.contains("8"))
        assertFalse(review.contains("{"))
    }

    private class Provider(val db: SQLiteDatabase, val ignoreSelection: Boolean = false) : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, fields: Array<out String>?, where: String?, args: Array<out String>?, order: String?) =
            db.query("images", fields, where.takeUnless { ignoreSelection }, args.takeUnless { ignoreSelection }, null, null, order)
        override fun getType(uri: Uri) = null
        override fun insert(uri: Uri, values: ContentValues?) = error("write")
        override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<out String>?) = error("write")
        override fun delete(uri: Uri, where: String?, args: Array<out String>?) = error("write")
    }

    @Test fun narrowMediaGrantsDoNotGrantBroadAccessOrTrustIgnoredFilters() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_AUDIO)
        val store = AndroidPersonalStore(app)
        store.toggle(PersonalSource.WECHAT_IMAGES, true)
        store.toggle(PersonalSource.RECORDINGS, true)
        assertFalse(store.allowed(PersonalSource.AUDIO))
        assertFalse(store.allowed(PersonalSource.IMAGES))
        assertFalse(store.allowed(PersonalSource.QQ_IMAGES))
        assertTrue(store.allowed(PersonalSource.RECORDINGS))
        SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?).use { db ->
            db.execSQL("CREATE TABLE images (_id INTEGER PRIMARY KEY, _display_name TEXT, bucket_display_name TEXT, " +
                "album TEXT, date_added INTEGER, owner_package_name TEXT, is_recording INTEGER)")
            db.execSQL("INSERT INTO images VALUES(1,'abc','Test','Test',126,'com.tencent.mm',0)," +
                "(2,'abc','Test','Test',125,'com.tencent.mobileqq',0),(3,'abc','Test','Test',124,NULL,1)")
            val provider = Provider(db, ignoreSelection = true)
            provider.attachInfo(app, ProviderInfo().apply { authority = MediaStore.AUTHORITY; exported = true })
            ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
            fun query(source: PersonalSource) = PersonalQuery(source, "abc", 5, source.fixedOwner)
            assertEquals("1", store.find(query(PersonalSource.WECHAT_IMAGES)).single().record)
            assertEquals("3", store.find(query(PersonalSource.RECORDINGS)).single().record)
            assertThrows(IllegalStateException::class.java) { store.find(query(PersonalSource.QQ_IMAGES)) }
            assertThrows(IllegalArgumentException::class.java) { store.find(query(PersonalSource.WECHAT_IMAGES).copy(owner = null)) }
            store.toggle(PersonalSource.QQ_IMAGES, true)
            assertEquals("2", store.find(query(PersonalSource.QQ_IMAGES)).single().record)
            shadowOf(app).denyPermissions(Manifest.permission.READ_MEDIA_IMAGES)
            assertFalse(store.allowed(PersonalSource.WECHAT_IMAGES))
            assertFalse(store.allowed(PersonalSource.QQ_IMAGES))
            assertTrue(store.allowed(PersonalSource.RECORDINGS))
        }
    }

    @Test fun fixedAppIsVisibleOnApproval() {
        val raw = """{"source":"wechat_chat_images","query":"trip"}"""
        val review = personalReview(raw, UiStrings(app.resources))
        assertTrue(review.contains("com.tencent.mm"))
        assertTrue(review.contains("trip"))
    }

    @Test fun mediaFiltersAreLiteralAndTimestampsInMilliseconds() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES)
        val store = AndroidPersonalStore(app)
        store.toggle(PersonalSource.IMAGES, true)
        SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?).use { db ->
            db.execSQL("CREATE TABLE images (_id INTEGER PRIMARY KEY, _display_name TEXT, bucket_display_name TEXT, date_added INTEGER, owner_package_name TEXT)")
            db.execSQL("INSERT INTO images VALUES(1,'abc.jpg','Test',126,'com.a'),(2,'!%_.jpg','Test',124,'com.b'),(3,'!%_.jpg','Test',123,'com.a')")
            val provider = Provider(db)
            provider.attachInfo(app, ProviderInfo().apply { authority = MediaStore.AUTHORITY; exported = true })
            ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
            val query = PersonalQuery(PersonalSource.IMAGES, "!%_", 5, "com.a")
            assertEquals(listOf(PersonalHit("3","!%_.jpg","Test",123000L,"com.a")), store.find(query))
            assertEquals(2, store.find(query.copy(owner = null)).size)
            assertEquals(0, store.find(query.copy(keyword = "' OR 1=1 --")).size)
        }
    }
}

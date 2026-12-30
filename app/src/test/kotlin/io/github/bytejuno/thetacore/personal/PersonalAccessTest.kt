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

    @Test fun approvalNamesTimeRangeSortAndOffset() {
        val review = personalReview("""{"source":"images","query":"cat","limit":4,"offset":9,
            "start_time":"2026-12-01T01:00Z","end_time":"2026-12-02T01:00Z","sort":"oldest"}""", UiStrings(app.resources))
        assertEquals(5, review.lines().size)
        assertTrue(review.lines()[1].contains("2026-"))
        assertTrue(review.lines()[2].contains("2026-"))
        assertTrue(review.lines()[3].contains("9"))
        assertTrue(review.lines().last().contains("Oldest"))
    }

    @Test fun approvalStatesWhenThereIsNoKeywordAndShowsSourceRangeAndLimit() {
        val review = personalReview("""{"source":"images","time_only":true,"package":"com.test","limit":7,
            "start_time":"2026-12-01T12:00Z","end_time":"2026-12-02T12:00Z"}""", UiStrings(app.resources))
        val lines = review.lines()
        assertTrue(lines[0].contains("without a keyword") && lines[0].contains("7"))
        assertTrue(lines[0].contains(UiStrings(app.resources).get(PersonalSource.IMAGES.titleId())))
        assertTrue(lines[1].contains("com.test"))
        assertTrue(lines[2].contains("2026-") && lines[3].contains("2026-"))
    }

    @Test fun mediaPageSkipsOnlyMatchingRowsInsideTimeWindow() {
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES)
        val store = AndroidPersonalStore(app)
        store.toggle(PersonalSource.IMAGES, true)
        SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?).use { db ->
            db.execSQL("CREATE TABLE images (_id INTEGER PRIMARY KEY, _display_name TEXT, bucket_display_name TEXT, date_added INTEGER, owner_package_name TEXT)")
            db.execSQL("INSERT INTO images VALUES(1,'abc','Test',1,'com.a'),(2,'abc','Test',2,'com.a')," +
                "(3,'abc','Test',3,'com.a'),(4,'abc','Test',4,'com.b'),(5,'abc','Test',5,'com.a'),(6,'abc','Test',6,'com.a')")
            for (ignore in listOf(false, true)) {
                val provider = Provider(db, ignore)
                provider.attachInfo(app, ProviderInfo().apply { authority = MediaStore.AUTHORITY; exported = true })
                ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
                val query = PersonalQuery(PersonalSource.IMAGES, "abc", 2, "com.a", PersonalTimeWindow(1001, 6000), 1)
                assertEquals(listOf("3", "2"), store.find(query).map { it.record })
                assertEquals(listOf("3", "5"), store.find(query.copy(oldestFirst = true)).map { it.record })
                val timed = query.copy(keyword = "", offset = 0, limit = 15)
                assertEquals(listOf("5", "3", "2"), store.find(timed).map { it.record })
            }
        }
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

    @Test fun downloadsAreIndependentAndExcludedRowsStayHidden() {
        val store = AndroidPersonalStore(app)
        val query = PersonalQuery(PersonalSource.DOWNLOADS, "abc", 6, null)
        assertThrows(IllegalStateException::class.java) { store.find(query) }
        store.toggle(PersonalSource.DOWNLOADS, true)
        assertFalse(store.allowed(PersonalSource.FILES))
        assertFalse(store.allowed(PersonalSource.IMAGES))
        SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?).use { db ->
            db.execSQL("CREATE TABLE images (_id INTEGER PRIMARY KEY, _display_name TEXT, " +
                "date_modified INTEGER, is_download INTEGER, is_pending INTEGER, is_trashed INTEGER)")
            db.execSQL("INSERT INTO images VALUES(1,'abc.txt',99,1,0,0),(2,'abc.pdf',123,1,1,0)," +
                "(3,'abc.zip',123,1,0,1),(4,'abc.bin',123,0,0,0),(5,'other',123,1,0,0)," +
                "(6,'private/abc',123,1,0,0),(7,'abc.txt',123,1,NULL,0)")
            for (ignore in listOf(false, true)) {
                val provider = Provider(db, ignore)
                provider.attachInfo(app, ProviderInfo().apply { authority = MediaStore.AUTHORITY; exported = true })
                ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
                assertEquals(listOf(PersonalHit("1", "abc.txt", null, 99000L)), store.find(query))
            }
            store.toggle(PersonalSource.DOWNLOADS, false)
            assertThrows(IllegalStateException::class.java) { store.find(query) }
        }
    }

    @Test fun downloadsPageUsesModificationTimeAndSkipsOnlyEligibleRows() {
        val store = AndroidPersonalStore(app)
        store.toggle(PersonalSource.DOWNLOADS, true)
        SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?).use { db ->
            db.execSQL("CREATE TABLE images (_id INTEGER PRIMARY KEY, _display_name TEXT, " +
                "date_modified INTEGER, is_download INTEGER, is_pending INTEGER, is_trashed INTEGER)")
            db.execSQL("INSERT INTO images VALUES(1,'abc.txt',99,1,0,0),(2,'abc.png',100,1,0,0)," +
                "(3,'abc.pdf',101,1,0,0),(4,'abc.zip',101,1,0,0),(5,'abc.bin',101,1,1,0)," +
                "(6,'abc.csv',102,1,0,0),(7,'abc.wav',NULL,1,0,0),(8,'other',100,1,0,0)")
            val query = PersonalQuery(PersonalSource.DOWNLOADS, "abc", 2, null,
                window = PersonalTimeWindow(99_001, 102_000), oldestFirst = true, offset = 1)
            for (ignore in listOf(false, true)) {
                val provider = Provider(db, ignore)
                provider.attachInfo(app, ProviderInfo().apply { authority = MediaStore.AUTHORITY; exported = true })
                ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
                assertEquals(listOf("3", "4"), store.find(query).map { it.record })
                assertEquals(listOf("4", "2"), store.find(query.copy(oldestFirst = false)).map { it.record })
                val timed = query.copy(keyword = "", offset = 0, limit = 15)
                assertEquals(listOf("2", "8", "3", "4"), store.find(timed).map { it.record })
            }
        }
    }

    @Test fun folderSearchNeedsReadGrantAndDoesNotDisclosePathsOrDirectories() {
        val store = AndroidPersonalStore(app)
        val tree = Uri.parse("content://doc.test/tree/primary%3AReports")
        store.toggle(PersonalSource.FILES, true)
        assertFalse(store.allowed(PersonalSource.FILES))
        assertFalse(store.folder.select(Uri.parse("file:///tmp/")))
        assertTrue(store.folder.select(tree))
        store.toggle(PersonalSource.FILES, true)
        assertTrue(store.allowed(PersonalSource.FILES))
        assertFalse(store.allowed(PersonalSource.DOWNLOADS))
        SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?).use { db ->
            db.execSQL("CREATE TABLE images (document_id TEXT, _display_name TEXT, mime_type TEXT, last_modified INTEGER)")
            db.execSQL("INSERT INTO images VALUES('primary:Reports/ABC.txt','ABC.txt','text/plain',1234)," +
                "('path','abc','vnd.android.document/directory',128),('id','secret/abc.txt','text/plain',135)," +
                "('untyped','abc',NULL,177),('spoof','abc\u202e.txt','text/plain',145)")
            val provider = Provider(db)
            provider.attachInfo(app, ProviderInfo().apply { authority = "doc.test"; exported = true })
            ShadowContentResolver.registerProviderInternal("doc.test", provider)
            val query = PersonalQuery(PersonalSource.FILES, "abc", 5, null)
            val hit = store.find(query).single()
            assertEquals("ABC.txt", hit.title)
            assertEquals(1234L, hit.timeMs)
            assertTrue(hit.record.matches(Regex("[a-f0-9]{24}")))
            assertNull(hit.detail)
            store.toggle(PersonalSource.FILES, false)
            assertNull(store.folder.current())
            assertThrows(IllegalStateException::class.java) { store.find(query) }
            assertFalse(app.contentResolver.persistedUriPermissions.any { it.uri == tree })
        }
    }

    @Test fun revokedTreeCannotBeSilentlyReactivatedByBackup() {
        val store = AndroidPersonalStore(app)
        val tree = Uri.parse("content://doc.test/tree/primary%3AProjects")
        assertTrue(store.folder.select(tree))
        store.toggle(PersonalSource.FILES, true)
        app.contentResolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertFalse(AndroidPersonalStore(app).allowed(PersonalSource.FILES))
        assertFalse(store.enabled(PersonalSource.FILES))
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        app.contentResolver.takePersistableUriPermission(tree, flags)
        assertNull(store.folder.current())
        assertFalse(store.allowed(PersonalSource.FILES))
    }

    @Test fun folderSwitchReleasesOwnedGrantOnlyAndHonorsScanCap() {
        val store = AndroidPersonalStore(app)
        val first = Uri.parse("content://doc.test/tree/primary%3AFirst")
        val second = Uri.parse("content://doc.test/tree/primary%3ASecond")
        assertTrue(store.folder.select(first))
        assertTrue(store.folder.select(first))
        assertTrue(store.folder.select(second))
        assertFalse(app.contentResolver.persistedUriPermissions.any { it.uri == first })
        store.toggle(PersonalSource.FILES, true)
        SQLiteDatabase.create(null as SQLiteDatabase.CursorFactory?).use { db ->
            db.execSQL("CREATE TABLE images (document_id TEXT, _display_name TEXT, mime_type TEXT, last_modified INTEGER)")
            db.execSQL("WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<2001) " +
                "INSERT INTO images SELECT n,'file-'||n||'.txt','text/plain',NULL FROM seq")
            val provider = Provider(db)
            provider.attachInfo(app, ProviderInfo().apply { authority = "doc.test"; exported = true })
            ShadowContentResolver.registerProviderInternal("doc.test", provider)
            val query = PersonalQuery(PersonalSource.FILES, "file-2000.", 5, null)
            assertEquals("file-2000.txt", store.find(query).single().title)
            assertTrue(store.find(query.copy(keyword = "file-2001.")).isEmpty())
            assertEquals(2, store.find(query.copy(keyword = ".txt", limit = 2)).size)
        }
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        app.contentResolver.takePersistableUriPermission(second, flags)
        store.toggle(PersonalSource.FILES, false)
        assertTrue(app.contentResolver.persistedUriPermissions.any { it.uri == second && it.isReadPermission && it.isWritePermission })
    }

    @Test fun disablingFolderSearchPreservesAnExistingBackupGrant() {
        val tree = Uri.parse("content://doc.test/tree/primary%3ABackup")
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        app.contentResolver.takePersistableUriPermission(tree, flags)
        val store = AndroidPersonalStore(app)
        assertTrue(store.folder.select(tree))
        store.toggle(PersonalSource.FILES, true)
        store.toggle(PersonalSource.FILES, false)
        assertNull(store.folder.current())
        assertTrue(app.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission })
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

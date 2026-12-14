package io.github.bytejuno.thetacore.chat

import android.app.Application
import android.content.*
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class GalleryPhotoExportTest {
    @get:Rule val temp = TemporaryFolder()
    private class Photos(val file: File) : ContentProvider() {
        val completed = mutableListOf<String>()
        val target = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "32")
        var failPublish = false
        override fun onCreate() = true
        override fun getType(uri: Uri) = "image/png"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            assertEquals(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, uri)
            assertEquals(1, values!!.getAsInteger(MediaStore.Images.Media.IS_PENDING))
            assertEquals("Pictures/Theta", values.getAsString(MediaStore.Images.Media.RELATIVE_PATH))
            assertEquals("image/png", values.getAsString(MediaStore.Images.Media.MIME_TYPE))
            completed.add("reserve")
            return target
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            assertEquals(target, uri)
            completed.add("write")
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_WRITE_ONLY)
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            assertEquals(target, uri)
            assertEquals(0, values!!.getAsInteger(MediaStore.Images.Media.IS_PENDING))
            if (failPublish) return 0
            completed.add("publish")
            return 1
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            assertEquals(target, uri)
            completed.add("discard")
            return 1
        }
    }
    private fun photos(): Photos = Photos(temp.newFile()).also { provider ->
        provider.attachInfo(RuntimeEnvironment.getApplication(), ProviderInfo().apply { authority = MediaStore.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, provider)
    }
    @Test fun publishOnlyAfterOriginalBytesHaveBeenWritten() {
        val provider = photos()
        val bytes = byteArrayOf(12, 45, 90, 30)
        val result = saveGeneratedImageToPhotos(RuntimeEnvironment.getApplication(), bytes, "image")
        assertEquals(provider.target, result)
        assertArrayEquals(bytes, provider.file.readBytes())
        assertEquals(listOf("reserve", "write", "publish"), provider.completed)
    }
    @Test fun failedPublishDiscardsThePendingPhoto() {
        val provider = photos().apply { failPublish = true }
        assertThrows(IllegalStateException::class.java) {
            saveGeneratedImageToPhotos(RuntimeEnvironment.getApplication(), byteArrayOf(1), "image")
        }
        assertEquals(listOf("reserve", "write", "discard"), provider.completed)
    }
}

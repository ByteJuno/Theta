package io.github.bytejuno.thetacore.notification

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path.Companion.toOkioPath

/** Owned by the process-wide notification runtime. Retains the original one-byte file format. */
internal class NotificationPreference(directory: File, scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob())) {
    private val store = DataStoreFactory.create(
        storage = OkioStorage(FileSystem.SYSTEM, EnabledSerializer) {
            File(directory, "notification-history-enabled").toOkioPath()
        },
        corruptionHandler = ReplaceFileCorruptionHandler { false },
        scope = scope,
    )

    fun read(): Boolean = try {
        runBlocking { store.data.first() }
    } catch (_: IOException) { false }

    fun write(enabled: Boolean) {
        runBlocking { store.updateData { enabled } }
    }
}

private object EnabledSerializer : OkioSerializer<Boolean> {
    override val defaultValue = false
    override suspend fun readFrom(source: BufferedSource): Boolean {
        if (source.exhausted()) throw CorruptionException("Empty notification preference")
        val value = source.readByte().toInt()
        if (value !in 0..1 || !source.exhausted()) throw CorruptionException("Invalid notification preference")
        return value == 1
    }

    override suspend fun writeTo(t: Boolean, sink: BufferedSink) {
        sink.writeByte(if (t) 1 else 0)
    }
}

package io.github.bytejuno.thetacore.voice

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import java.io.File
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path.Companion.toOkioPath

internal data class VoicePreference(val enabled: Boolean = true, val ratePercent: Int = 100, val autoSpeak: Boolean = false) {
    init { require(ratePercent in 50..200 && (enabled || !autoSpeak)) }
}

internal object VoicePreferences {
    private val stores = mutableMapOf<File, DataStore<VoicePreference>>()
    @Synchronized fun inDirectory(directory: File): DataStore<VoicePreference> {
        val file = File(directory, "voice-preferences").absoluteFile
        return stores.getOrPut(file) {
            DataStoreFactory.create(storage = OkioStorage(FileSystem.SYSTEM, VoiceSerializer) { file.toOkioPath() },
                corruptionHandler = ReplaceFileCorruptionHandler { VoicePreference() })
        }
    }
}

internal object VoiceSerializer : OkioSerializer<VoicePreference> {
    override val defaultValue = VoicePreference()
    override suspend fun readFrom(source: BufferedSource): VoicePreference {
        if (!source.request(2)) throw CorruptionException("Short voice preference")
        val flag = source.readByte().toInt()
        val rate = source.readByte().toInt() and 255
        if (flag !in 0..2 || rate !in 50..200 || !source.exhausted()) throw CorruptionException("Invalid voice preference")
        return VoicePreference(enabled = flag != 0, ratePercent = rate, autoSpeak = flag == 2)
    }
    override suspend fun writeTo(t: VoicePreference, sink: BufferedSink) {
        val flag = when {
            t.autoSpeak -> 2
            t.enabled -> 1
            else -> 0
        }
        sink.writeByte(flag).writeByte(t.ratePercent)
    }
}

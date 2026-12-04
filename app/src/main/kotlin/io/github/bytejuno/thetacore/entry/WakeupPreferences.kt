package io.github.bytejuno.thetacore.entry

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.UUID

internal enum class WakeupDestination {
    QUICK_ASK,
    FULL_CHAT,
}

internal data class WakeupPreference(
    val destination: WakeupDestination = WakeupDestination.QUICK_ASK,
    val autoStartVoice: Boolean = false,
)

internal data class WakeupRequest(
    val id: Int,
    val initialText: String? = null,
    val autoSend: Boolean = false,
    val autoStartVoice: Boolean = false,
)

/**
 * Atomic, symlink-checked persistence for assistant wakeup preferences in `noBackupFilesDir`.
 * Falls back cleanly to defaults when the file is absent, corrupted, oversized, or a symlink.
 */
internal class WakeupPreferencesStore(directory: File) {
    private val dir = directory.absoluteFile
    private val file = File(dir, FILE_NAME)
    private val lock = Any()
    private val mutableState = MutableStateFlow(readFromDisk())
    val state: StateFlow<WakeupPreference> = mutableState.asStateFlow()

    fun read(): WakeupPreference = synchronized(lock) {
        val loaded = readFromDisk()
        mutableState.value = loaded
        loaded
    }

    fun save(preference: WakeupPreference): WakeupPreference = synchronized(lock) {
        writeToDisk(preference)
        mutableState.value = preference
        preference
    }

    fun update(transform: (WakeupPreference) -> WakeupPreference): WakeupPreference = synchronized(lock) {
        val next = transform(mutableState.value)
        writeToDisk(next)
        mutableState.value = next
        next
    }

    private fun readFromDisk(): WakeupPreference {
        return try {
            val path = file.toPath()
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return WakeupPreference()
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return WakeupPreference()
            val size = Files.size(path)
            if (size <= 0L || size > MAX_BYTES) return WakeupPreference()
            val props = Properties()
            Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { props.load(it) }
            val destRaw = props.getProperty(KEY_DESTINATION)
            val destination = WakeupDestination.entries.firstOrNull { it.name == destRaw }
                ?: return WakeupPreference()
            val voiceRaw = props.getProperty(KEY_AUTO_START_VOICE)
            val autoVoice = when (voiceRaw) {
                "true" -> true
                "false" -> false
                else -> return WakeupPreference()
            }
            WakeupPreference(destination = destination, autoStartVoice = autoVoice)
        } catch (_: Throwable) {
            WakeupPreference()
        }
    }

    private fun writeToDisk(preference: WakeupPreference) {
        val dirPath = dir.toPath()
        if (Files.exists(dirPath, LinkOption.NOFOLLOW_LINKS)) {
            require(Files.isDirectory(dirPath, LinkOption.NOFOLLOW_LINKS)) { "Wakeup preference directory is invalid" }
        } else {
            Files.createDirectories(dirPath)
        }
        val targetPath = file.toPath()
        if (Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)) {
            require(Files.isRegularFile(targetPath, LinkOption.NOFOLLOW_LINKS)) { "Wakeup preference path is not a regular file" }
        }
        val props = Properties().apply {
            setProperty(KEY_DESTINATION, preference.destination.name)
            setProperty(KEY_AUTO_START_VOICE, preference.autoStartVoice.toString())
        }
        val tempFile = File(dir, "$FILE_NAME.tmp.${UUID.randomUUID()}")
        try {
            FileOutputStream(tempFile).use { stream ->
                props.store(stream, null)
                stream.flush()
                stream.fd.sync()
            }
            try {
                Files.move(
                    tempFile.toPath(),
                    targetPath,
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tempFile.toPath(), targetPath, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: Throwable) {
            runCatching { Files.deleteIfExists(tempFile.toPath()) }
            throw error
        }
    }

    companion object {
        const val FILE_NAME = "wakeup-preferences.properties"
        private const val MAX_BYTES = 4096L
        private const val KEY_DESTINATION = "destination"
        private const val KEY_AUTO_START_VOICE = "autoStartVoice"
    }
}

internal object WakeupPreferences {
    private val stores = mutableMapOf<File, WakeupPreferencesStore>()

    @Synchronized
    fun inDirectory(directory: File): WakeupPreferencesStore {
        val key = runCatching { directory.canonicalFile }.getOrElse { directory.absoluteFile }
        return stores.getOrPut(key) { WakeupPreferencesStore(key) }
    }
}

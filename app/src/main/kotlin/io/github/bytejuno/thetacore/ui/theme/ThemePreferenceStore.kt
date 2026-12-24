package io.github.bytejuno.thetacore.ui.theme

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.okio.OkioSerializer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.Buffer
import kotlinx.serialization.json.*
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path.Companion.toOkioPath

internal enum class ThemeMode { SYSTEM, LIGHT, DARK }
internal enum class UiStyle { MATERIAL3, HYPER }
internal data class DisplaySizes(val interfacePercent: Int = 100, val messagePercent: Int = 100) {
    init {
        require(interfacePercent in INTERFACE_RANGE && messagePercent in MESSAGE_RANGE)
    }
    companion object {
        val INTERFACE_RANGE = 90..120
        val MESSAGE_RANGE = 85..150
    }
}
internal data class BackGestures(val swipe: Boolean = true, val predictive: Boolean = true)

internal data class ThemePreference(
    val mode: ThemeMode = ThemeMode.SYSTEM,
    val dynamic: Boolean = false,
    val themeKey: String? = null,
    val uiStyle: UiStyle = UiStyle.HYPER,
    val sizes: DisplaySizes = DisplaySizes(),
    val palette: BuiltInPalette = BuiltInPalette(),
    val gestures: BackGestures = BackGestures(),
    val enableBlur: Boolean = true,
) {
    fun isDark(systemDark: Boolean) = when (mode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
}
internal data class ThemePreferenceUpdate(val preference: ThemePreference, val themeUnavailable: Boolean = false,
    val revision: Long = 0)

/** Same commit ordering as ChatApprovalSettingsStore: serialize, fsync a temporary file,
 * atomically replace, then publish the durable preference. No speculative cache.
 * DataStore 1.1.7 with OkioStorage publishes its cache before atomicMove completes:
 * a failed move leaves its observed value ahead of disk, violating rollback on failure. */
internal class ThemePreferenceStore(directory: File, private val legacyDynamic: Boolean = false,
    private val fileSystem: FileSystem = FileSystem.SYSTEM) {
    private val root = directory.toPath().toAbsolutePath().normalize()
    private val file = root.resolve(FILE_NAME)
    private val shared = synchronized(states) { states.getOrPut(file.toString()) { SharedState() } }
    private val lock = shared.lock
    private val serializer = ThemePreferenceSerializer()
    val updates = shared.committed.filterNotNull()

    /** Non-suspending best-effort read for platform overlay Views created outside Compose. */
    fun peekSync(): ThemePreference {
        shared.committed.value?.preference?.let { return it }
        return runCatching {
            checkPaths()
            if (Files.notExists(file, NOFOLLOW_LINKS)) return ThemePreference(dynamic = legacyDynamic)
            val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(4097) }
            require(bytes.size <= 4096)
            val value = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            val mode = value["mode"]?.jsonPrimitive?.takeIf { it.isString }?.content?.let {
                runCatching { ThemeMode.valueOf(it) }.getOrNull()
            } ?: ThemeMode.SYSTEM
            val dynamic = value["dynamic"]?.jsonPrimitive?.takeIf { !it.isString }?.booleanOrNull ?: legacyDynamic
            val themeKey = value["themeKey"]?.let {
                if (it == JsonNull) null else it.jsonPrimitive.takeIf { key -> key.isString }?.content
            }
            val style = value["uiStyle"]?.jsonPrimitive?.takeIf { it.isString }?.content?.let {
                runCatching { UiStyle.valueOf(it) }.getOrNull()
            } ?: UiStyle.HYPER
            fun option(key: String) = value[key]?.jsonPrimitive?.takeIf { it.isString }?.content
            val palette = BuiltInPalette(
                option("accent")?.let { runCatching { Accent.valueOf(it) }.getOrNull() } ?: Accent.COBALT,
                option("nightSurface")?.let { runCatching { NightSurface.valueOf(it) }.getOrNull() } ?: NightSurface.DEFAULT,
                option("paletteStyle")?.let { runCatching { PaletteStyle.valueOf(it) }.getOrNull() } ?: PaletteStyle.ORIGINAL,
            )
            val enableBlur = value["enableBlur"]?.jsonPrimitive?.takeIf { !it.isString }?.booleanOrNull ?: true
            ThemePreference(mode = mode, dynamic = dynamic, themeKey = themeKey, uiStyle = style, palette = palette,
                enableBlur = enableBlur)
        }.getOrElse { ThemePreference(dynamic = legacyDynamic) }
    }

    suspend fun current(): ThemePreference = lock.withLock { read().also {
        if (shared.committed.value?.preference != it) publish(it)
    } }
    suspend fun setUiStyle(style: UiStyle) { lock.withLock { persist(read().copy(uiStyle = style)) } }
    suspend fun setSizes(sizes: DisplaySizes) { lock.withLock { persist(read().copy(sizes = sizes)) } }
    suspend fun setPalette(palette: BuiltInPalette) { lock.withLock { persist(read().copy(palette = palette)) } }
    suspend fun setGestures(gestures: BackGestures) { lock.withLock { persist(read().copy(gestures = gestures)) } }
    suspend fun setEnableBlur(enabled: Boolean) { lock.withLock { persist(read().copy(enableBlur = enabled)) } }
    suspend fun setMode(mode: ThemeMode) { lock.withLock { persist(read().copy(mode = mode)) } }
    suspend fun setDynamic(dynamic: Boolean) { lock.withLock { persist(read().copy(dynamic = dynamic, themeKey = null)) } }
    suspend fun setTheme(key: String) { lock.withLock { persist(read().copy(themeKey = key, dynamic = false)) } }
    // UI fallbacks carry the observed commit, so a delayed Activity cannot clear a new
    // explicit choice of the same key. Lifecycle callers already hold the manager gate.
    suspend fun clearUnavailableTheme(expected: String, revision: Long? = null) { lock.withLock {
        val current = read()
        if (current.themeKey == expected && (revision == null || shared.committed.value?.revision == revision))
            persist(current.copy(themeKey = null, dynamic = false), unavailable = true)
    } }
    /** Lifecycle callers await this durable commit before disabling/deleting or re-enabling.
     * The same preference mutex protects newer choices: no captured value is written back. */
    suspend fun clearPluginTheme(pluginId: String) { lock.withLock {
        val current = read()
        if (current.themeKey?.substringBefore('/') == pluginId)
            persist(current.copy(themeKey = null, dynamic = false), unavailable = true)
    } }
    suspend fun retainPluginThemes(activePluginIds: Set<String>) { lock.withLock {
        val current = read()
        val owner = current.themeKey?.substringBefore('/')
        if (owner != null && owner !in activePluginIds)
            persist(current.copy(themeKey = null, dynamic = false), unavailable = true)
    } }

    private fun checkPaths() {
        if (!(Files.notExists(root, NOFOLLOW_LINKS) || Files.isDirectory(root, NOFOLLOW_LINKS)))
            throw IOException("Theme preference directory unavailable")
        if (!(Files.notExists(file, NOFOLLOW_LINKS) || Files.isRegularFile(file, NOFOLLOW_LINKS)))
            throw IOException("Theme preference file unavailable")
    }
    private suspend fun read(): ThemePreference {
        checkPaths()
        if (Files.notExists(file, NOFOLLOW_LINKS)) return ThemePreference(dynamic = legacyDynamic)
        return try {
            val bytes = Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(4097) }
            serializer.readFrom(Buffer().write(bytes))
        } catch (_: CorruptionException) {
            ThemePreference().also { persist(it) }
        }
    }
    private suspend fun persist(preference: ThemePreference, unavailable: Boolean = false) {
        checkPaths()
        Files.createDirectories(root)
        val buffer = Buffer()
        serializer.writeTo(preference, buffer)
        val bytes = buffer.readByteArray()
        val temp = root.resolve("$FILE_NAME-${UUID.randomUUID()}.tmp")
        try {
            FileChannel.open(temp, WRITE, CREATE_NEW, NOFOLLOW_LINKS).use { channel ->
                val data = ByteBuffer.wrap(bytes)
                while (data.hasRemaining()) channel.write(data)
                channel.force(true)
            }
            fileSystem.atomicMove(temp.toFile().toOkioPath(), file.toFile().toOkioPath())
        } finally { Files.deleteIfExists(temp) }
        publish(preference, unavailable)
    }
    private fun publish(preference: ThemePreference, unavailable: Boolean = false) {
        // Only live UI callbacks use this generation; process-loss recovery uses the
        // durable plugin revocation journal. Equal explicit choices still invalidate it.
        shared.committed.value = ThemePreferenceUpdate(preference, unavailable, ++shared.revision)
    }
    private class SharedState {
        val lock = Mutex()
        val committed = MutableStateFlow<ThemePreferenceUpdate?>(null)
        var revision = 0L
    }
    companion object {
        internal const val FILE_NAME = "theme-preferences.json"
        private val states = mutableMapOf<String, SharedState>()
    }
}

internal class ThemePreferenceSerializer(legacyDynamic: Boolean = false) : OkioSerializer<ThemePreference> {
    override val defaultValue = ThemePreference(dynamic = legacyDynamic)
    override suspend fun readFrom(source: BufferedSource): ThemePreference {
        // IO errors propagate; only invalid bytes are treated as corruption.
        val bytes = source.inputStream().readNBytes(4097)
        try {
            require(bytes.size <= 4096)
            val value = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
            require(value.keys.all { it in setOf("mode", "dynamic", "themeKey", "uiStyle", "interfacePercent", "messagePercent",
                "accent", "nightSurface", "paletteStyle", "swipeBack", "predictiveBack", "enableBlur") })
            val mode = value.getValue("mode").jsonPrimitive
            val dynamic = value.getValue("dynamic").jsonPrimitive
            require(mode.isString && !dynamic.isString)
            val themeKey = value["themeKey"]?.let {
                if (it == JsonNull) null else it.jsonPrimitive.also { key -> require(key.isString) }.content.also { key ->
                    require(key.length <= 265 && Regex("[a-zA-Z0-9_.-]+/[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}").matches(key))
                }
            }
            val style = value["uiStyle"]?.jsonPrimitive?.let {
                require(it.isString)
                UiStyle.valueOf(it.content)
            } ?: UiStyle.HYPER
            fun percent(key: String) = value[key]?.jsonPrimitive?.let { require(!it.isString); it.int } ?: 100
            fun option(key: String) = value[key]?.jsonPrimitive?.let { require(it.isString); it.content }
            val palette = BuiltInPalette(option("accent")?.let(Accent::valueOf) ?: Accent.COBALT,
                option("nightSurface")?.let(NightSurface::valueOf) ?: NightSurface.DEFAULT,
                option("paletteStyle")?.let(PaletteStyle::valueOf) ?: PaletteStyle.ORIGINAL)
            fun toggle(key: String) = value[key]?.jsonPrimitive?.let { require(!it.isString); it.boolean } ?: true
            return ThemePreference(ThemeMode.valueOf(mode.content), requireNotNull(dynamic.booleanOrNull), themeKey, style,
                DisplaySizes(percent("interfacePercent"), percent("messagePercent")), palette,
                BackGestures(toggle("swipeBack"), toggle("predictiveBack")),
                enableBlur = toggle("enableBlur"))
        } catch (error: Exception) {
            throw CorruptionException("Invalid theme preference", error)
        }
    }
    override suspend fun writeTo(t: ThemePreference, sink: BufferedSink) {
        sink.writeUtf8(buildJsonObject {
            put("mode", t.mode.name)
            put("dynamic", t.dynamic)
            put("themeKey", t.themeKey)
            put("uiStyle", t.uiStyle.name)
            if (t.sizes.interfacePercent != 100) put("interfacePercent", t.sizes.interfacePercent)
            if (t.sizes.messagePercent != 100) put("messagePercent", t.sizes.messagePercent)
            if (t.palette.accent != Accent.COBALT) put("accent", t.palette.accent.name)
            if (t.palette.night != NightSurface.DEFAULT) put("nightSurface", t.palette.night.name)
            if (t.palette.style != PaletteStyle.ORIGINAL) put("paletteStyle", t.palette.style.name)
            if (!t.gestures.swipe) put("swipeBack", false)
            if (!t.gestures.predictive) put("predictiveBack", false)
            if (!t.enableBlur) put("enableBlur", false)
        }.toString())
    }
}

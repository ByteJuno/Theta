package io.github.bytejuno.thetacore.plugin.market

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.bytejuno.thetacore.R
import io.github.bytejuno.thetacore.plugin.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import java.io.File
import java.io.IOException
import java.util.Base64

internal const val OFFICIAL_MARKET_INDEX_URL = "https://bytejuno.github.io/theta-plugins/v1/index.json"
internal const val OFFICIAL_MARKET_PUBLIC_KEY_BASE64 = "MCowBQYDK2VwAyEALhC++sN7TzDG3v0xM2gjQ9cxPUyMRyosTXpQ0+nJDSU="

internal val OFFICIAL_MARKET_SOURCE = requireNotNull(MarketSource.parse(OFFICIAL_MARKET_INDEX_URL, OFFICIAL_MARKET_PUBLIC_KEY_BASE64))

private fun HttpUrl.signatureUrl(): HttpUrl = newBuilder().encodedPath(encodedPath + ".sig").build()

internal data class MarketSource(val url: String, val key: String) {
    fun publicKey(): ByteArray = Base64.getDecoder().decode(key)

    companion object {
        fun parse(url: String, key: String): MarketSource? = try {
            val address = marketUrl(url.trim())
            require(address.pathSegments.last().isNotEmpty() && key.length <= 256)
            // The transport validates the encoded URL, including the longer signature path.
            marketUrl(address.signatureUrl().toString())
            val bytes = Base64.getDecoder().decode(key.trim())
            require(isMarketPublicKey(bytes))
            MarketSource(address.toString(), Base64.getEncoder().encodeToString(bytes))
        } catch (_: Exception) { null }
    }
}

/** The companion .sig contains the raw detached signature. Both requests use the same
 * bounded, public-address-only transport as packages. No default URL or key is inferred. */
internal suspend fun readMarketIndex(source: MarketSource, cache: File, transport: MarketTransfer): Pair<ByteArray, ByteArray> =
    withContext(Dispatchers.IO) {
        val url = marketUrl(source.url)
        val signatureUrl = url.signatureUrl()
        suspend fun read(address: String, limit: Int, sizeFailure: PluginFailureReason = PluginFailureReason.UNKNOWN): ByteArray {
            val file = File.createTempFile("market-index-", ".tmp", cache)
            try {
                transport.download(address, file, limit.toLong())
                return file.readBytes()
            } catch (tooLarge: MarketDownloadSizeException) {
                throw PluginPackageException("Market index response too large", sizeFailure, tooLarge)
            } finally { java.nio.file.Files.delete(file.toPath()) }
        }
        read(source.url, MARKET_INDEX_MAX_BYTES) to read(signatureUrl.toString(), 64, PluginFailureReason.SIGNATURE_INVALID)
    }

/** One source and engine per manager, shared by all plugin screens. The generation also
 * binds pending confirmation to the selected trust root across edits, failures and retries. */
internal class MarketCatalog(context: Context, private val manager: PluginManager,
    private val transport: MarketTransfer = MarketHttp(), val defaultSource: MarketSource? = OFFICIAL_MARKET_SOURCE) {
    private val prefs = context.getSharedPreferences("market-source", Context.MODE_PRIVATE)
    private val cache = context.cacheDir
    private val changes = Mutex()
    private val refreshes = Mutex()
    var isCustomSource by mutableStateOf(false)
        private set
    var source by mutableStateOf<MarketSource?>(null)
        private set

    init {
        val saved = prefs.all
        isCustomSource = saved.containsKey("url") || saved.containsKey("key")
        source = if (isCustomSource) {
            MarketSource.parse((saved["url"] as? String).orEmpty(), (saved["key"] as? String).orEmpty())
        } else defaultSource
    }

    var index by mutableStateOf<MarketIndex?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var failure by mutableStateOf<Int?>(null)
        private set
    var revision by mutableStateOf(0L)
        private set
    @Volatile private var generation = 0L
    private var engine = source?.let(::engineFor)

    private fun engineFor(selection: MarketSource): MarketEngine {
        val identity = generation
        return manager.marketEngine(listOf(selection.publicKey())) { generation == identity && index != null && !loading }
    }

    suspend fun configure(selection: MarketSource?) = withContext(NonCancellable) {
        // A confirmed edit survives leaving the route while an accepted revocation finishes.
        changes.withLock {
            val effective = selection ?: defaultSource
            if (effective == source && isCustomSource == (selection != null)) return@withLock
            prefs.edit().putString("url", selection?.url).putString("key", selection?.key).apply()
            generation++
            index = null
            failure = null
            loading = false
            engine = effective?.let(::engineFor)
            source = effective
            isCustomSource = selection != null
        }
    }

    suspend fun refresh(selection: MarketSource) = refreshes.withLock {
        val active = engine ?: return@withLock
        if (source != selection) return@withLock
        loading = true
        index = null
        failure = null
        try {
            val (raw, signature) = readMarketIndex(selection, cache, transport)
            changes.withLock {
                if (engine === active) index = withContext(Dispatchers.Default) { active.accept(raw, signature) }
            }
        } catch (deadline: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            if (engine === active) failure = R.string.market_network_failed
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (e: IOException) {
            if (engine === active) failure = R.string.market_network_failed
        } catch (e: Exception) {
            if (engine === active) failure = when ((e as? PluginPackageException)?.reason) {
                PluginFailureReason.SIGNATURE_INVALID -> R.string.market_signature_failed
                PluginFailureReason.CONFIRMATION_EXPIRED -> R.string.market_expired
                else -> R.string.market_load_failed
            }
        } finally {
            if (engine === active) loading = false
            revision++
        }
    }

    suspend fun stage(id: String, version: Long, session: PluginImportSession): MarketStage =
        checkNotNull(engine).stage(id, version, session)
}

package io.github.bytejuno.thetacore.agent.provider.openai

import io.github.bytejuno.thetacore.agent.provider.gemini.VertexEndpoint
import io.github.bytejuno.thetacore.agent.transport.modelAuthentication
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class ImageRequestException(val failure: Failure) : Exception(failure.name) {
    enum class Failure { HTTP, NETWORK, INVALID_RESPONSE, TOO_LARGE, UNSAFE_URL }
}

object ImageLimits {
    const val PER_MESSAGE = 4
    const val BYTES = 8 * 1024 * 1024
    const val RESPONSE_BYTES = 12 * 1024 * 1024
    const val DIMENSION = 4096
    const val PIXELS = 4_194_304L
    fun validDimensions(width: Int, height: Int) = width in 1..DIMENSION && height in 1..DIMENSION &&
        width.toLong() * height <= PIXELS
}

internal fun publicImageAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress) return false
    val bytes = address.address.map { it.toInt() and 255 }
    if (bytes.size == 4) {
        val first = bytes[0]; val second = bytes[1]
        return first !in setOf(0, 10, 127) && first < 224 &&
            !(first == 100 && second in 64..127) && !(first == 169 && second == 254) &&
            !(first == 172 && second in 16..31) && !(first == 192 && second == 168) &&
            !(first == 192 && second == 0 && (bytes[2] == 2 ||
                (bytes[2] == 0 && bytes[3] !in setOf(9, 10)))) &&
            !(first == 192 && second == 88 && bytes[2] == 99) &&
            !(first == 198 && (second in 18..19 || (second == 51 && bytes[2] == 100))) &&
            !(first == 203 && second == 0 && bytes[2] == 113)
    }
    if (bytes.size != 16 || bytes[0] !in 0x20..0x3f) return false
    if (bytes[0] == 0x20 && bytes[1] == 0x01) {
        if (bytes[2] == 0x0d && bytes[3] == 0xb8) return false
        if (bytes[2] <= 1) return bytes[2] == 0 && (
            bytes[3] == 3 ||
                (bytes[3] == 4 && bytes[4] == 1 && bytes[5] == 0x12) ||
                bytes[3] in 0x20..0x3f ||
                (bytes[3] == 1 && bytes.subList(4, 15).all { it == 0 } && bytes[15] in 1..3))
    }
    return !(bytes[0] == 0x20 && bytes[1] == 0x02) &&
        !(bytes[0] == 0x3f && bytes[1] == 0xff && bytes[2] < 0x10)
}

internal class PublicImageDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> = delegate.lookup(hostname).also { addresses ->
        if (addresses.isEmpty() || addresses.any { !publicImageAddress(it) })
            throw java.net.UnknownHostException("Image download requires a public address")
    }
}

class OpenAiImageClient internal constructor(private val generation: OkHttpClient, private val download: OkHttpClient) {
    constructor() : this(builder().build(), builder().proxy(Proxy.NO_PROXY).dns(PublicImageDns()).build())
    companion object {
    private fun builder() = OkHttpClient.Builder().retryOnConnectionFailure(false)
        .followRedirects(false).followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
    }

    suspend fun generate(snapshot: OpenAiRunSnapshot, prompt: String): ByteArray =
        generate(snapshot, prompt, ImageGenerationOptions())

    suspend fun generate(snapshot: OpenAiRunSnapshot, prompt: String, options: ImageGenerationOptions): ByteArray {
        require(prompt.isNotBlank() && prompt.length <= 8000)
        if (snapshot.protocol == "gemini") return generateGemini(snapshot, prompt, options)
        try {
            val base = snapshot.settings.baseUrl.toHttpUrl()
            val capabilities = imageCapabilities(snapshot.settings.baseUrl, snapshot.protocol, snapshot.settings.model)
            require(capabilities.accepts(options))
            val service = capabilities.service
            val endpoint = service.imageEndpoint(base, options.referenceImages.isNotEmpty())
            val payload: RequestBody = if (service != ImageService.OPENAI) {
                capabilities.vendorImageBody(snapshot.settings.model, prompt, options)
                    .toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            } else if (options.referenceImages.isEmpty()) {
                buildJsonObject {
                    put("model", snapshot.settings.model); put("prompt", prompt); put("n", 1)
                    openAiOptions(options, snapshot.settings.model).forEach { (key, value) -> put(key, value) }
                }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            } else {
                MultipartBody.Builder().setType(MultipartBody.FORM)
                    .addFormDataPart("model", snapshot.settings.model)
                    .addFormDataPart("prompt", prompt)
                    .addFormDataPart("n", "1")
                    .apply { openAiOptions(options, snapshot.settings.model).forEach { (key, value) -> addFormDataPart(key, value) } }
                    .apply {
                        options.referenceImages.forEachIndexed { index, bytes ->
                            addFormDataPart("image[]", "reference-$index.png", bytes.toRequestBody("image/png".toMediaType()))
                        }
                    }.build()
            }
            val request = Request.Builder().url(endpoint)
                .apply { snapshot.customHeaders.forEach { (k, v) -> header(k, v) } }
                .header("Accept", "application/json")
                .apply {
                    val token = snapshot.target().credentials.accessToken()
                    if (token.isNotEmpty()) header("Authorization", "Bearer $token")
                }
                .post(oneShot(payload)).build()
            val response = fetch(generation, request, ImageLimits.RESPONSE_BYTES)
            val item = service.imageItem(Json.parseToJsonElement(response.toString(Charsets.UTF_8)).jsonObject)
            val encoded = item["b64_json"]?.jsonPrimitive?.contentOrNull
            if (encoded != null) {
                if (encoded.length > (ImageLimits.BYTES + 2L) / 3 * 4) tooLarge()
                return Base64.getDecoder().decode(encoded).also {
                    require(it.isNotEmpty()); if (it.size > ImageLimits.BYTES) tooLarge()
                }
            }
            val url = imageDownloadUrl(item.getValue("url").jsonPrimitive.content)
            return fetch(download, Request.Builder().url(url).get().build(), ImageLimits.BYTES)
        } catch (error: CancellationException) { throw error }
        catch (error: ImageRequestException) { throw error }
        catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            throw ImageRequestException(ImageRequestException.Failure.NETWORK)
        }
        catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            throw ImageRequestException(ImageRequestException.Failure.INVALID_RESPONSE)
        }
    }

    private fun oneShot(body: RequestBody): RequestBody = object : RequestBody() {
        override fun contentType() = body.contentType()
        override fun contentLength() = body.contentLength()
        override fun isOneShot() = true
        override fun writeTo(sink: okio.BufferedSink) = body.writeTo(sink)
    }

    private fun openAiOptions(options: ImageGenerationOptions, model: String): Map<String, String> = buildMap {
        options.aspectRatio?.let { put("size", sizeFor(it)) }
        options.resolution?.let { tier ->
            val quality = if (model.startsWith("dall-e", ignoreCase = true)) {
                if (tier == "4K") "hd" else "standard"
            } else when (tier) {
                "1K" -> "low"
                "2K" -> "medium"
                else -> "high"
            }
            put("quality", quality)
        }
    }

    private fun sizeFor(aspect: String): String = when (aspect) {
        "16:9", "4:3" -> "1536x1024"
        "9:16", "3:4" -> "1024x1536"
        else -> "1024x1024"
    }

    private suspend fun generateGemini(
        snapshot: OpenAiRunSnapshot,
        prompt: String,
        options: ImageGenerationOptions,
    ): ByteArray {
        try {
            val base = snapshot.settings.baseUrl.toHttpUrl()
            val endpoint = base.newBuilder().apply {
                if (base.encodedPath.endsWith('/')) removePathSegment(base.pathSize - 1)
                addPathSegment("models")
                addPathSegment("${snapshot.settings.model}:generateContent")
            }.build()
            val payload = buildJsonObject {
                putJsonArray("contents") {
                    addJsonObject {
                        putJsonArray("parts") {
                            addJsonObject { put("text", prompt) }
                            options.referenceImages.forEach { bytes ->
                                addJsonObject {
                                    putJsonObject("inlineData") {
                                        put("mimeType", "image/png")
                                        put("data", Base64.getEncoder().encodeToString(bytes))
                                    }
                                }
                            }
                        }
                    }
                }
                putJsonObject("generationConfig") {
                    putJsonArray("responseModalities") { add("TEXT"); add("IMAGE") }
                    if (options.aspectRatio != null || options.resolution != null) {
                        putJsonObject("imageConfig") {
                            options.aspectRatio?.let { put("aspectRatio", it) }
                            options.resolution?.let { put("imageSize", it) }
                        }
                    }
                }
            }.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
            val request = Request.Builder().url(endpoint)
                .apply { snapshot.customHeaders.forEach { (k, v) -> header(k, v) } }
                .header("Accept", "application/json")
                .apply {
                    val token = snapshot.target().credentials.accessToken()
                    if (token.isNotEmpty()) modelAuthentication(token, VertexEndpoint.authentication(base.toString()))
                }
                .post(oneShot(payload)).build()
            val response = fetch(generation, request, ImageLimits.RESPONSE_BYTES)
            val candidates = Json.parseToJsonElement(response.toString(Charsets.UTF_8))
                .jsonObject["candidates"]?.jsonArray.orEmpty()
            val encoded = candidates.asSequence()
                .flatMap { it.jsonObject["content"]?.jsonObject?.get("parts")?.jsonArray.orEmpty().asSequence() }
                .mapNotNull { part ->
                    val obj = part.jsonObject
                    val inline = obj["inlineData"]?.jsonObject ?: obj["inline_data"]?.jsonObject
                    inline?.get("data")?.jsonPrimitive?.contentOrNull
                }.firstOrNull()
                ?: throw IllegalArgumentException("Gemini response did not contain an image")
            if (encoded.length > (ImageLimits.BYTES + 2L) / 3 * 4) tooLarge()
            return Base64.getDecoder().decode(encoded).also {
                require(it.isNotEmpty())
                if (it.size > ImageLimits.BYTES) tooLarge()
            }
        } catch (error: CancellationException) { throw error }
        catch (error: ImageRequestException) { throw error }
        catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            throw ImageRequestException(ImageRequestException.Failure.NETWORK)
        }
        catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            throw ImageRequestException(ImageRequestException.Failure.INVALID_RESPONSE)
        }
    }

    private suspend fun fetch(client: OkHttpClient, request: Request, limit: Int): ByteArray = callbackFlow {
        // GET has no one-shot body: OkHttp may follow up a 503 Retry-After: 0 even
        // with connection retries disabled. Permit only one network exchange per fetch.
        val exchanged = AtomicBoolean()
        val cancelled = AtomicBoolean()
        val call = client.newBuilder().addNetworkInterceptor { chain ->
            if (!exchanged.compareAndSet(false, true))
                throw IOException("Image request follow-up blocked")
            chain.proceed(chain.request())
        }.build().newCall(request)
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (cancelled.get() || call.isCanceled() || !isActive) close() else close(error)
            }
            override fun onResponse(call: Call, response: Response) {
                val reader = launch(Dispatchers.IO) {
                    try {
                        response.use {
                            if (!it.isSuccessful) throw ImageRequestException(ImageRequestException.Failure.HTTP)
                            if (it.body.contentLength() > limit) tooLarge()
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            it.body.byteStream().use { input ->
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    if (output.size() > limit - count) tooLarge()
                                    output.write(buffer, 0, count)
                                }
                            }
                            send(output.toByteArray())
                        }
                        close()
                    } catch (error: Exception) {
                        if (error is CancellationException || cancelled.get() || call.isCanceled() || !isActive) close()
                        else close(error)
                    }
                }
                reader.invokeOnCompletion { response.close() }
            }
        })
        awaitClose {
            cancelled.set(true)
            call.cancel()
        }
    }.single()

    private fun tooLarge(): Nothing = throw ImageRequestException(ImageRequestException.Failure.TOO_LARGE)
}

internal fun imageDownloadUrl(value: String): HttpUrl {
    val url = try { value.toHttpUrl() } catch (_: Exception) {
        throw ImageRequestException(ImageRequestException.Failure.UNSAFE_URL)
    }
    if (value.length > 8192 || url.scheme != "https" ||
        url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null)
        throw ImageRequestException(ImageRequestException.Failure.UNSAFE_URL)
    if ((url.host.contains(':') || url.host.all { it.isDigit() || it == '.' }) &&
        !publicImageAddress(InetAddress.getByName(url.host)))
        throw ImageRequestException(ImageRequestException.Failure.UNSAFE_URL)
    return url
}


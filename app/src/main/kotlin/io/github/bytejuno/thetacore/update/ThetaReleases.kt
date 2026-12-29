package io.github.bytejuno.thetacore.update

import io.github.bytejuno.thetacore.agent.transport.SharedHttpClient
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_RESPONSE = 512L * 1024
private val releaseTag = Regex("v[0-9]{1,9}(?:[.][0-9]{1,9}){2,3}")

internal sealed interface ReleaseStatus {
    data object Empty : ReleaseStatus
    data object Limited : ReleaseStatus
    data object Unavailable : ReleaseStatus
    data class Published(val tag: String, val newer: Boolean) : ReleaseStatus {
        val page get() = "https://github.com/ByteJuno/Theta/releases/tag/$tag"
    }
}

internal fun publishedRelease(release: JSONObject, installed: String): ReleaseStatus.Published {
    require(!release.getBoolean("draft") && !release.getBoolean("prerelease"))
    val tag = release.getString("tag_name")
    require(releaseTag.matches(tag) && releaseTag.matches("v$installed"))
    val remote = tag.drop(1).split('.').map(String::toInt)
    val local = installed.split('.').map(String::toInt)
    for (index in 0..3) {
        val delta = remote.getOrElse(index) { 0 } - local.getOrElse(index) { 0 }
        if (delta != 0) return ReleaseStatus.Published(tag, delta > 0)
    }
    return ReleaseStatus.Published(tag, false)
}

internal class ThetaReleases(
    private val endpoint: HttpUrl = "https://api.github.com/repos/ByteJuno/Theta/releases".toHttpUrl(),
    private val client: OkHttpClient = SharedHttpClient.instance,
) {
    suspend fun check(installed: String): ReleaseStatus {
        val latest = fetch(endpoint.newBuilder().addPathSegment("latest").build())
        return when (latest.first) {
            200 -> publishedRelease(JSONObject(latest.second), installed)
            403, 429 -> ReleaseStatus.Limited
            404 -> {
                // A missing repository and a repository without a stable release both return 404.
                val listing = fetch(endpoint.newBuilder().addQueryParameter("per_page", "1").build())
                when (listing.first) {
                    200 -> {
                        val rows = JSONArray(listing.second)
                        if (rows.length() == 0 || rows.getJSONObject(0).optBoolean("prerelease") ||
                            rows.getJSONObject(0).optBoolean("draft")) ReleaseStatus.Empty
                        else ReleaseStatus.Unavailable
                    }
                    403, 429 -> ReleaseStatus.Limited
                    else -> ReleaseStatus.Unavailable
                }
            }
            else -> ReleaseStatus.Unavailable
        }
    }

    private suspend fun fetch(url: HttpUrl): Pair<Int, String> = suspendCancellableCoroutine { result ->
        val request = Request.Builder().url(url)
            .header("Accept", "application/vnd.github+json").build()
        val call = client.newCall(request)
        call.timeout().timeout(15, TimeUnit.SECONDS)
        result.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = result.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                val data = runCatching {
                    response.use {
                        if (it.code != 200) return@use it.code to ""
                        val input = it.body.source()
                        require(!input.request(MAX_RESPONSE + 1))
                        it.code to input.readUtf8()
                    }
                }
                result.resumeWith(data)
            }
        })
    }
}

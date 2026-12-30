package com.androidguardian.youtube

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class FetchedVideoMeta(
    val videoId: String,
    val title: String,
    val description: String,
    val channelId: String,
    val channelName: String,
    val durationSec: Long? = null
)

/**
 * Pure OkHttp YouTube metadata fetcher (avoids bundling TLS inside Rust).
 * Primary: /youtubei/v1/player; Fallback: /oembed.
 */
class InnerTubeClient(
    private val client: OkHttpClient = sharedHttpClient
) {
    private val ioDispatcher = Dispatchers.IO.limitedParallelism(2)

    suspend fun fetchMetadata(videoId: String): Result<FetchedVideoMeta> = withContext(ioDispatcher) {
        fetchFromPlayer(videoId).recoverCatching { fetchFromOembed(videoId).getOrThrow() }
    }

    suspend fun fetchThumbnailBytes(videoId: String): ByteArray? = withContext(ioDispatcher) {
        for (variant in listOf("mqdefault.jpg", "hqdefault.jpg")) {
            val req = Request.Builder()
                .url("https://i.ytimg.com/vi/$videoId/$variant")
                .get()
                .build()
            val bytes = runCatching {
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.bytes() else null
                }
            }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) return@withContext bytes
        }
        null
    }

    private fun fetchFromPlayer(videoId: String): Result<FetchedVideoMeta> = runCatching {
        val bodyJson = JSONObject().apply {
            put("videoId", videoId)
            put("context", JSONObject().apply {
                put("client", JSONObject().apply {
                    put("clientName", "ANDROID")
                    put("clientVersion", "19.09.37")
                    put("hl", "en")
                })
            })
        }.toString()

        val req = Request.Builder()
            .url("https://www.youtube.com/youtubei/v1/player")
            .post(bodyJson.toRequestBody("application/json".toMediaType()))
            .build()

        client.newCall(req).execute().use { resp ->
            check(resp.isSuccessful) { "InnerTube HTTP ${resp.code}" }
            val raw = resp.body?.string().orEmpty()
            parsePlayerJson(videoId, raw)
        }
    }

    private fun fetchFromOembed(videoId: String): Result<FetchedVideoMeta> = runCatching {
        val req = Request.Builder()
            .url("https://www.youtube.com/oembed?url=https://www.youtube.com/watch?v=$videoId&format=json")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            check(resp.isSuccessful) { "oEmbed HTTP ${resp.code}" }
            parseOembedJson(videoId, resp.body?.string().orEmpty())
        }
    }

    companion object {
        val sharedHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .build()
        }

        fun parsePlayerJson(fallbackVideoId: String, rawJson: String): FetchedVideoMeta {
            val root = JSONObject(rawJson)
            val details = root.getJSONObject("videoDetails")
            return FetchedVideoMeta(
                videoId = details.optString("videoId", fallbackVideoId),
                title = details.optString("title", ""),
                description = details.optString("shortDescription", ""),
                channelId = details.optString("channelId", ""),
                channelName = details.optString("author", ""),
                durationSec = details.optString("lengthSeconds").toLongOrNull()
            )
        }

        fun parseOembedJson(fallbackVideoId: String, rawJson: String): FetchedVideoMeta {
            val root = JSONObject(rawJson)
            return FetchedVideoMeta(
                videoId = fallbackVideoId,
                title = root.optString("title", ""),
                description = "",
                channelId = "",
                channelName = root.optString("author_name", "")
            )
        }
    }
}

package com.webtv.core

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

class WebTvApi(val server: String, private val client: OkHttpClient = http) {
    init { require(ServerAddress.normalize(server) == server) }

    companion object {
        // One client for API, artwork and playback: no redirects outside the chosen LAN server.
        val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .connectTimeout(8, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private fun request(endpoint: String, body: JSONObject? = null, method: String = if (body == null) "GET" else "PUT"): String {
        val builder = Request.Builder().url("$server/api$endpoint")
        if (body != null) builder.method(method, body.toString().toRequestBody("application/json".toMediaType()))
        val call = client.newCall(builder.build())
        call.timeout().timeout(30, TimeUnit.SECONDS)
        return call.execute().use { response ->
            if (!response.isSuccessful) throw IOException("Server returned ${response.code}. Check the server and refresh.")
            response.body?.string() ?: throw IOException("Empty server response")
        }
    }

    suspend fun checkHealth() = withContext(Dispatchers.IO) {
        check(JSONObject(request("/health")).optString("status") == "ok") { "This address is not a WebTV server" }
    }

    suspend fun checkPhoneSharing() = withContext(Dispatchers.IO) {
        check(JSONObject(request("/health")).optJSONObject("capabilities")?.optBoolean("phoneSharing") == true) {
            "Update and restart WebTV on your computer to enable phone sharing"
        }
    }

    /** Start or join the server's current scan, then return any non-fatal folder warning. */
    suspend fun rescanLibrary(): String? = withContext(Dispatchers.IO) {
        try {
            withTimeout(300_000) {
                var scan = JSONObject(request("/library/scans", JSONObject(), "POST"))
                while (scan.getString("status") == "running") {
                    delay(1000)
                    scan = JSONObject(request("/library/scans/current"))
                }
                if (scan.getString("status") == "failed") {
                    val errors = scan.optJSONArray("errors")
                    "Library scan incomplete. " + (if (errors != null && errors.length() > 0)
                        (0 until minOf(errors.length(), 3)).joinToString(" · ") { errors.getString(it) }
                        else "Check your media folders and refresh.")
                } else null
            }
        } catch (_: TimeoutCancellationException) {
            throw IOException("Library scan is still running. Try Refresh again shortly.")
        }
    }

    suspend fun phoneShares(): List<Video> = withContext(Dispatchers.IO) {
        val items = JSONArray(request("/phone-shares"))
        (0 until items.length()).map { Video.fromJson(items.getJSONObject(it)) }
    }

    suspend fun library(): Library = withContext(Dispatchers.IO) {
        val folderJson = JSONArray(request("/folders"))
        val folders = (0 until folderJson.length()).map {
            val item = folderJson.getJSONObject(it)
            Folder(item.getString("id"), item.getString("name"))
        }
        val result = mutableListOf<Video>()
        do {
            val page = JSONObject(request("/videos?limit=200&offset=${result.size}"))
            val items = page.getJSONArray("items")
            for (i in 0 until items.length()) result += Video.fromJson(items.getJSONObject(i))
            if (items.length() == 0) break
        } while (result.size < page.getInt("total"))
        Library(folders, result.distinctBy { it.id })
    }

    suspend fun saveProgress(id: String, seconds: Double, completed: Boolean) = withContext(Dispatchers.IO) {
        require(seconds.isFinite() && seconds >= 0)
        request("/progress/$id", JSONObject().put("position", seconds).put("completed", completed))
        Unit
    }

    fun stream(video: Video) = "$server/api/videos/${video.id}/stream"
    fun thumbnail(video: Video) = "$server/api/videos/${video.id}/thumbnail"
}

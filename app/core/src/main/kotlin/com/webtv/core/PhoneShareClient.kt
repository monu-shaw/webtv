package com.webtv.core

import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import kotlin.coroutines.resumeWithException

data class PhoneVideoMetadata(
    val name: String, val size: Long, val mime: String, val sharedBy: String,
    val duration: Double? = null, val width: Int? = null, val height: Int? = null,
) {
    fun json(): JSONObject = JSONObject().put("name", name.take(512)).put("size", size)
        .put("mime", mime).put("sharedBy", sharedBy.take(80))
        .apply {
            duration?.takeIf { it.isFinite() && it >= 0 }?.let { put("duration", it) }
            width?.takeIf { it in 1..16384 }?.let { put("width", it) }
            height?.takeIf { it in 1..16384 }?.let { put("height", it) }
        }
}

enum class PhoneShareStatus { CONNECTING, SHARING, RECONNECTING, ERROR }

/** Bounded random reads; the protocol never sends the file URI or uploads a whole video. */
class PhoneShareClient(
    private val server: String,
    private val metadata: PhoneVideoMetadata,
    private val scope: CoroutineScope,
    private val read: suspend (offset: Long, length: Int) -> ByteArray,
    private val onStatus: (PhoneShareStatus, String) -> Unit,
    private val http: OkHttpClient = WebTvApi.http,
) {
    init { require(ServerAddress.normalize(server) == server); require(metadata.size > 0) }
    private data class Session(val id: String, val token: String)
    @Volatile private var session: Session? = null
    @Volatile private var socket: WebSocket? = null
    private val stopped = AtomicBoolean(false)
    private val calls = ConcurrentHashMap.newKeySet<Call>()
    private val reads = ConcurrentHashMap<String, Job>()
    private val chunkCalls = ConcurrentHashMap<String, Call>()
    private var loop: Job? = null

    private suspend fun execute(request: Request, requestId: String? = null): Pair<Int, String> = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        call.timeout().timeout(20, TimeUnit.SECONDS)
        calls += call
        if (requestId != null) chunkCalls[requestId] = call
        fun release() {
            calls -= call
            if (requestId != null) chunkCalls.remove(requestId, call)
        }
        continuation.invokeOnCancellation { call.cancel(); release() }
        if (stopped.get()) { continuation.cancel(CancellationException("Sharing stopped")); return@suspendCancellableCoroutine }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                release()
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching { response.use { it.code to it.body?.string().orEmpty() } }
                release()
                if (continuation.isActive) continuation.resumeWith(result)
            }
        })
    }

    fun start() {
        check(loop == null)
        loop = scope.launch(Dispatchers.IO) {
            var attempts = 0
            while (isActive && !stopped.get()) {
                try {
                    onStatus(if (attempts == 0) PhoneShareStatus.CONNECTING else PhoneShareStatus.RECONNECTING,
                        if (attempts == 0) "Connecting to your computer…" else "Reconnecting… Keep the computer and phone on the same network.")
                    if (session == null) {
                        val (code, body) = execute(Request.Builder().url("$server/api/phone-shares")
                            .post(metadata.json().toString().toRequestBody("application/json".toMediaType())).build())
                        if (code == 404) { fatal("Update and restart WebTV on your computer to enable sharing"); break }
                        if (code in listOf(400, 401, 403, 413)) { fatal("Server rejected this video ($code). Check the selected file and server."); break }
                        if (code != 201) throw IOException("Cannot register video ($code)")
                        val json = JSONObject(body)
                        session = Session(json.getString("id"), json.getString("token"))
                    }
                    val current = session!!
                    val disconnected = CompletableDeferred<Int>()
                    socket = http.newWebSocket(Request.Builder().url("$server/api/phone-shares/${current.id}/source")
                        .header("Authorization", "Bearer ${current.token}").build(), object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            if (stopped.get()) { webSocket.close(1000, "Stopped"); return }
                            onStatus(PhoneShareStatus.SHARING, "Ready on TV · Shared from phone")
                        }
                        override fun onMessage(webSocket: WebSocket, text: String) {
                            if (stopped.get()) return
                            try {
                                require(text.length <= 4096)
                                val message = JSONObject(text)
                                when (message.optString("type")) {
                                    "read" -> serve(webSocket, current, message)
                                    "cancel" -> {
                                        val id = message.optString("requestId")
                                        reads.remove(id)?.cancel(); chunkCalls.remove(id)?.cancel()
                                    }
                                    "ready" -> Unit
                                    else -> webSocket.close(1008, "Invalid server message")
                                }
                            } catch (_: Exception) { webSocket.close(1008, "Invalid read request") }
                        }
                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }
                        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { disconnected.complete(code) }
                        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                            disconnected.complete(response?.code ?: 0)
                        }
                    })
                    val code = disconnected.await()
                    socket?.cancel()
                    socket = null
                    reads.values.forEach { it.cancel() }; reads.clear()
                    chunkCalls.values.forEach { it.cancel() }; chunkCalls.clear()
                    if (code in listOf(404, 403)) session = null // Server restarted, or the offline grace period expired.
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    // A foreground notification keeps reconnecting visible and provides Stop.
                }
                attempts++
                if (!stopped.get()) delay((1000L shl attempts.coerceAtMost(3)).coerceAtMost(10000))
            }
        }
    }

    private fun serve(webSocket: WebSocket, current: Session, message: JSONObject) {
        val id = message.getString("requestId")
        val offset = message.getLong("offset")
        val length = message.getInt("length")
        require(id.matches(Regex("[a-f0-9-]{36}")) && length in 1..262144 && offset >= 0 && offset <= metadata.size - length)
        if (reads.size >= 4 || reads.containsKey(id)) {
            webSocket.send(JSONObject().put("type", "read-error").put("requestId", id).toString()); return
        }
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                val bytes = try {
                    read(offset, length).also { require(it.size == length) }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    webSocket.send(JSONObject().put("type", "read-error").put("requestId", id).toString())
                    fatal("The video is no longer readable. Select a local video again.")
                    return@launch
                }
                currentCoroutineContext().ensureActive()
                execute(Request.Builder().url("$server/api/phone-shares/${current.id}/chunks/$id")
                    .header("Authorization", "Bearer ${current.token}")
                    .post(bytes.toRequestBody("application/octet-stream".toMediaType())).build(), id)
            } catch (error: Exception) {
                if (error !is CancellationException && !stopped.get())
                    webSocket.send(JSONObject().put("type", "read-error").put("requestId", id).toString())
            } finally { reads.remove(id) }
        }
        reads[id] = job
        job.start()
    }

    private fun fatal(message: String) {
        if (!stopped.get()) { onStatus(PhoneShareStatus.ERROR, message); close() }
    }

    fun close() {
        if (!stopped.compareAndSet(false, true)) return
        socket?.send("{\"type\":\"stop\"}")
        socket?.close(1000, "Sharing stopped")
        loop?.cancel()
        reads.values.forEach { it.cancel() }; reads.clear()
        calls.forEach { it.cancel() }
        session?.let { current ->
            val call = http.newCall(Request.Builder().url("$server/api/phone-shares/${current.id}")
                .header("Authorization", "Bearer ${current.token}").delete().build())
            call.timeout().timeout(5, TimeUnit.SECONDS)
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = Unit
                override fun onResponse(call: Call, response: Response) { response.close() }
            })
        }
    }
}

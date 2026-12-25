package com.webtv.core

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PhoneShareClientTest {
    @Test fun `phone serves bounded random reads at large offsets and revokes its share on stop`() {
        val server = MockWebServer()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val uploaded = CountDownLatch(1)
        val deleted = CountDownLatch(1)
        val bytes = AtomicReference<ByteArray>()
        val metadata = AtomicReference<JSONObject>()
        val status = AtomicReference<PhoneShareStatus>()
        val requestId = "12345678-1234-1234-1234-123456789abc"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path == "/api/phone-shares" -> {
                    metadata.set(JSONObject(request.body.readUtf8()))
                    MockResponse().setResponseCode(201).setBody("""{"id":"phone-test","token":"secret","chunkBytes":262144}""")
                }
                request.path == "/api/phone-shares/phone-test/source" -> {
                    assertEquals("Bearer secret", request.getHeader("Authorization"))
                    MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                        override fun onOpen(webSocket: WebSocket, response: Response) {
                            webSocket.send("""{"type":"read","requestId":"$requestId","offset":3000000000,"length":257}""")
                        }
                        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, reason) }
                    })
                }
                request.path?.contains("/chunks/") == true -> {
                    assertEquals("POST", request.method)
                    assertEquals("Bearer secret", request.getHeader("Authorization"))
                    bytes.set(request.body.readByteArray()); uploaded.countDown()
                    MockResponse().setResponseCode(204)
                }
                request.method == "DELETE" -> {
                    assertEquals("Bearer secret", request.getHeader("Authorization"))
                    deleted.countDown(); MockResponse().setResponseCode(204)
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        val http = WebTvApi.http.newBuilder().addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().url(server.url(chain.request().url.encodedPath)).build())
        }.build()
        val client = PhoneShareClient("http://192.168.1.10:3000",
            PhoneVideoMetadata("Phone movie.mp4", 4_000_000_000, "video/mp4", "Test phone"), scope,
            read = { offset, length ->
                assertEquals(3_000_000_000, offset)
                assertEquals(257, length)
                ByteArray(length) { ((offset + it) % 251).toByte() }
            }, onStatus = { value, _ -> status.set(value) }, http = http)
        try {
            client.start()
            assertTrue("Phone must answer the requested range", uploaded.await(8, TimeUnit.SECONDS))
            assertEquals(PhoneShareStatus.SHARING, status.get())
            assertEquals(4_000_000_000, metadata.get().getLong("size"))
            assertArrayEquals(ByteArray(257) { ((3_000_000_000 + it) % 251).toByte() }, bytes.get())
            client.close()
            assertTrue("Stop must revoke the source capability", deleted.await(5, TimeUnit.SECONDS))
        } finally { client.close(); scope.cancel(); server.close() }
    }
}

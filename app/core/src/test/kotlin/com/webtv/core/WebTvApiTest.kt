package com.webtv.core

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class WebTvApiTest {
    @Test fun `address validation limits HTTP to explicit private LAN hosts`() {
        assertEquals("http://192.168.1.5:3000", ServerAddress.normalize(" 192.168.1.5 "))
        assertEquals("https://10.0.0.5:4000", ServerAddress.normalize("https://10.0.0.5:4000/"))
        assertEquals("http://172.31.255.5:3000", ServerAddress.normalize("172.31.255.5"))
        listOf("8.8.8.8", "localhost", "example.com", "172.32.0.1", "192.168.999.1",
            "192.168.01.1", "ftp://10.0.0.1", "http://user@10.0.0.1", "10.0.0.1/path",
            "10.0.0.1?test", "10.0.0.1#fragment", "10.0.0.1:0", "10.0.0.1:65536").forEach {
            assertThrows("Accepted unsafe address $it", IllegalArgumentException::class.java) { ServerAddress.normalize(it) }
        }
    }

    private fun video(id: Int) = """{"id":"$id","folderId":"root","name":"Video $id.mp4","relativePath":"Video $id.mp4","duration":null,"height":null,"position":12.5,"completed":0,"watchedAt":null}"""

    @Test fun `API parses server data paginates and writes exact progress contract`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = WebTvApi.http.newBuilder().addInterceptor { chain ->
                val original = chain.request()
                val target = server.url(original.url.encodedPath + if (original.url.encodedQuery != null) "?${original.url.encodedQuery}" else "")
                chain.proceed(original.newBuilder().url(target).build())
            }.build()
            val api = WebTvApi("http://192.168.1.5:3000", client)
            server.enqueue(MockResponse().setBody("""{"status":"ok"}"""))
            api.checkHealth()
            assertEquals("/api/health", server.takeRequest().path)
            server.enqueue(MockResponse().setBody("""[{"id":"root","name":"Movies"}]"""))
            server.enqueue(MockResponse().setBody("""{"total":2,"items":[${video(1)}]}"""))
            server.enqueue(MockResponse().setBody("""{"total":2,"items":[${video(2)}]}"""))
            val library = api.library()
            assertEquals("Movies", library.folders.single().name)
            assertEquals(2, library.videos.size)
            assertNull(library.videos.first().duration)
            assertFalse(library.videos.first().completed)
            assertEquals(12.5, library.videos.first().position, 0.0)
            assertEquals("/api/folders", server.takeRequest().path)
            assertEquals("/api/videos?limit=200&offset=0", server.takeRequest().path)
            assertEquals("/api/videos?limit=200&offset=1", server.takeRequest().path)
            server.enqueue(MockResponse().setBody("""{"saved":true}"""))
            api.saveProgress("1", 42.25, true)
            val request = server.takeRequest()
            assertEquals("PUT", request.method)
            assertEquals("/api/progress/1", request.path)
            val body = JSONObject(request.body.readUtf8())
            assertEquals(42.25, body.getDouble("position"), 0.0)
            assertTrue(body.getBoolean("completed"))
        }
    }

    @Test fun `rescan waits for completion and exposes unavailable folder warnings`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = WebTvApi.http.newBuilder().addInterceptor { chain ->
                chain.proceed(chain.request().newBuilder().url(server.url(chain.request().url.encodedPath)).build())
            }.build()
            val api = WebTvApi("http://192.168.1.5:3000", client)
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"status":"running"}"""))
            server.enqueue(MockResponse().setBody("""{"status":"complete","errors":[]}"""))
            assertNull(api.rescanLibrary())
            val start = server.takeRequest()
            assertEquals("POST", start.method)
            assertEquals("/api/library/scans", start.path)
            assertEquals("GET", server.takeRequest().method)
            server.enqueue(MockResponse().setResponseCode(202).setBody("""{"status":"failed","errors":["Folder unavailable: USB"]}"""))
            assertTrue(api.rescanLibrary()!!.contains("Folder unavailable: USB"))
        }
    }

    @Test fun `HTTP redirects are disabled for API artwork and long playback`() {
        assertFalse(WebTvApi.http.followRedirects)
        assertFalse(WebTvApi.http.followSslRedirects)
        assertEquals(0, WebTvApi.http.callTimeoutMillis)
        assertTrue(Video.fromJson(JSONObject(video(1)).put("completed", 1)).completed)
    }
}

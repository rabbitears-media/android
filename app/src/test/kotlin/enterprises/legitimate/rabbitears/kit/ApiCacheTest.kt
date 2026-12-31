package enterprises.legitimate.rabbitears.kit

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.nio.file.Files
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** The artwork disk cache keeps images, never the server's JSON answers. */
class ApiCacheTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val dir = Files.createTempDirectory("api-cache").toFile()

    @After
    fun stop() {
        server.stop(0)
        dir.deleteRecursively()
    }

    private fun serve(contentType: String, body: String) {
        server.createContext("/") { exchange ->
            exchange.responseHeaders.add("Content-Type", contentType)
            exchange.sendResponseHeaders(200, body.length.toLong())
            exchange.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
    }

    private fun stored(path: String): Int {
        val api =
            Api(ServerEndpoint("http://127.0.0.1:${server.address.port}"), "tok", Api.cached(dir))
        api.http.newCall(Request.Builder().url(api.endpoint.resolve(path)).build()).execute().use {
            it.body.bytes()
        }
        return api.http.cache!!.writeSuccessCount()
    }

    @Test
    fun anAnswerOfJsonIsNotWrittenToTheCache() {
        serve("application/json", """{"ok":true}""")
        assertEquals(0, stored("/api/v2/me"))
    }

    @Test
    fun anAnswerOfAnotherJsonTypeIsNotWrittenEither() {
        serve("application/problem+json; charset=utf-8", """{"code":"internal"}""")
        assertEquals(0, stored("/api/v2/me"))
    }

    @Test
    fun aSnapshotIsNotWrittenToIt() {
        serve("application/octet-stream", "a database")
        val api =
            Api(ServerEndpoint("http://127.0.0.1:${server.address.port}"), "tok", Api.cached(dir))
        val file = dir.resolve("snapshot.part")
        api.download(api.sync.getSyncSnapshotRequestConfig(1), file)
        assertEquals("a database", file.readText())
        assertEquals(0, api.http.cache!!.writeSuccessCount())
    }

    @Test
    fun anImageIsWrittenToIt() {
        serve("image/jpeg", "jpg")
        assertEquals(1, stored("/api/v2/artwork/w500/a.jpg"))
    }
}

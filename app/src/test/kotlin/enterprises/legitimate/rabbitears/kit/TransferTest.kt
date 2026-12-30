package enterprises.legitimate.rabbitears.kit

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransferTest {
    /** The client the app hands downloads keeps a disk cache for artwork, which a file skips. */
    @Test
    fun aDownloadIsNotCopiedIntoTheHttpCache() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val media = ByteArray(4096) { it.toByte() }
        server.createContext("/file") { exchange ->
            exchange.responseHeaders.add("ETag", "\"e1\"")
            exchange.responseHeaders.add("Last-Modified", "Mon, 01 Jan 2024 00:00:00 GMT")
            exchange.sendResponseHeaders(200, media.size.toLong())
            exchange.responseBody.use { it.write(media) }
        }
        server.start()
        try {
            val http = Api.cached(Files.createTempDirectory("http").toFile())
            val into = File(Files.createTempDirectory("media").toFile(), "1.mp4")
            HttpTransfer { http }
                .fetch("http://127.0.0.1:${server.address.port}/file", into, null) { _, _ -> }
            assertEquals(media.size.toLong(), into.length())
            assertEquals(0L, http.cache!!.size())
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun aPartialFileAsLongAsTheFileStartsOverInsteadOfFailing() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val media = ByteArray(200_000) { (it * 7).toByte() }
        val ranges = mutableListOf<String?>()
        server.createContext("/file") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            ranges += range
            exchange.responseHeaders.add("ETag", "\"e1\"")
            if (range != null) exchange.sendResponseHeaders(416, -1)
            else {
                exchange.sendResponseHeaders(200, media.size.toLong())
                exchange.responseBody.use { it.write(media) }
            }
            exchange.close()
        }
        server.start()
        try {
            val into = File(Files.createTempDirectory("media").toFile(), "1.mp4")
            File(into.path + ".part").writeBytes(media)
            HttpTransfer { Api.shared }
                .fetch("http://127.0.0.1:${server.address.port}/file", into, "\"e1\"") { _, _ -> }
            assertEquals(listOf("bytes=${media.size}-", null), ranges)
            assertTrue(media.contentEquals(into.readBytes()))
        } finally {
            server.stop(0)
        }
    }
}

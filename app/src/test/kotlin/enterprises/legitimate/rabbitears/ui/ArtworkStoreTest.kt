package enterprises.legitimate.rabbitears.ui

import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.asAndroidBitmap
import com.sun.net.httpserver.HttpServer
import enterprises.legitimate.rabbitears.kit.Api
import enterprises.legitimate.rabbitears.kit.ServerEndpoint
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ArtworkStoreTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val dir = Files.createTempDirectory("artwork-store").toFile()
    private val asked = Collections.synchronizedList(mutableListOf<String>())
    private val running = AtomicInteger()
    private val peak = AtomicInteger()

    /** Held at the door of every answer until released, when a test needs a request in flight. */
    private var gate: CountDownLatch? = null
    private var arrived = CountDownLatch(0)
    private var slow = 0L

    private val png: ByteArray =
        ByteArrayOutputStream()
            .also { ImageIO.write(BufferedImage(1280, 720, BufferedImage.TYPE_INT_RGB), "png", it) }
            .toByteArray()

    private val store: ArtworkStore

    init {
        server.executor = Executors.newCachedThreadPool()
        server.createContext("/") { exchange ->
            asked += exchange.requestURI.path
            peak.accumulateAndGet(running.incrementAndGet()) { a, b -> maxOf(a, b) }
            arrived.countDown()
            gate?.await(10, TimeUnit.SECONDS)
            if (slow > 0) Thread.sleep(slow)
            running.decrementAndGet()
            exchange.sendResponseHeaders(200, png.size.toLong())
            exchange.responseBody.use { it.write(png) }
        }
        server.start()
        store =
            ArtworkStore(
                Api(
                    ServerEndpoint("http://127.0.0.1:${server.address.port}"),
                    "tok",
                    Api.cached(dir),
                ),
            )
    }

    @After
    fun stop() {
        gate?.countDown()
        server.stop(0)
        dir.deleteRecursively()
    }

    private fun width(path: String, maxPixel: Int) = runBlocking {
        store.load(path, maxPixel)!!.asAndroidBitmap().width
    }

    @Test
    fun imagesDecodeToTheSlotTheyFillAndEachSizeIsKeptApart() {
        val path = "/api/v2/artwork/w1280/a.png"
        // The decoder is real: this fails if Robolectric cannot read the fixture.
        assertNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))
        assertEquals(1280 / 4, width(path, 256))
        assertEquals(1280, width(path, 1024))
        val fetches = asked.size
        assertEquals(1280 / 4, width(path, 200))
        assertEquals(fetches, asked.size)
        assertEquals(1280, store.peek(path)!!.asAndroidBitmap().width)
    }

    @Test
    fun severalTilesAskingForOneImageAtOnceFetchItOnce() {
        slow = 300
        val path = "/api/v2/artwork/w1280/b.png"
        val images = runBlocking {
            List(8) { async(Dispatchers.Default) { store.load(path, 256) } }.awaitAll()
        }
        assertEquals(listOf(path), asked.toList())
        images.forEach { assertSame(images[0], it) }
        assertNotNull(images[0])
    }

    @Test
    fun aTileThatLeftStillLeavesItsImageInMemory() {
        gate = CountDownLatch(1)
        arrived = CountDownLatch(1)
        val path = "/api/v2/artwork/w1280/c.png"
        runBlocking {
            val tile = launch(Dispatchers.Default) { store.load(path, 256) }
            assertTrue(arrived.await(10, TimeUnit.SECONDS))
            tile.cancelAndJoin()
            gate!!.countDown()
            withTimeout(10_000) { while (store.peek(path) == null) delay(20) }
        }
        assertEquals(1, asked.size)
    }

    @Test
    fun loadsRunFourAtATime() {
        slow = 150
        runBlocking {
            List(12) {
                    async(Dispatchers.Default) { store.load("/api/v2/artwork/w1280/$it.png", 256) }
                }
                .awaitAll()
        }
        assertEquals(12, asked.size)
        assertEquals(ArtworkStore.LOADS, peak.get())
    }

    @Test
    fun aPreviewFrameStaysOutOfTheSharedCache() {
        val path = "/api/v2/previews/1/3.jpg"
        runBlocking { assertNotNull(store.loadPreview(path)) }
        assertNull(store.peek(path))
        assertNotNull(store.peekPreview(path))
    }

    @Test
    fun aFrameScrubbedPastBeforeItArrivesIsNotKept() {
        gate = CountDownLatch(1)
        arrived = CountDownLatch(1)
        val path = "/api/v2/previews/1/4.jpg"
        runBlocking {
            val frame =
                launch(Dispatchers.Default, CoroutineStart.DEFAULT) { store.loadPreview(path) }
            assertTrue(arrived.await(10, TimeUnit.SECONDS))
            frame.cancel()
            gate!!.countDown()
            frame.join()
            // The blocking fetch finishes on its own; give it time to wrongly cache.
            delay(500)
        }
        assertNull(store.peekPreview(path))
    }
}

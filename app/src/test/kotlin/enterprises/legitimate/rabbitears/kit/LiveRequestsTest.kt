package enterprises.legitimate.rabbitears.kit

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Request events are followed only while a Requests screen is shown. */
class LiveRequestsTest {
    private val server = FakeServer()
    private val feed = LiveFeed()
    private val api = server.api()

    private fun page(cursor: String, vararg events: String) =
        200 to """{"cursor":"$cursor","resync":false,"events":[${events.joinToString(",")}]}"""

    /** A reverse proxy's 401, which ends following without signing out. */
    private val end = 401 to "<html>401 Authorization Required</html>"

    private suspend fun follow(vararg answers: Pair<Int, String>) {
        val left = answers.toMutableList()
        server.before = {
            val (status, body) = left.removeFirstOrNull() ?: end
            server.on("GET /events", status, body)
        }
        feed.follow(api) {}
    }

    private fun askedFor(kind: String) =
        server.called("GET /events").map { "kinds=$kind" in it.query!! }

    @Test
    fun noRequestEventIsAskedForWhileNoRequestsScreenIsShown() = runBlocking {
        follow(page("c0"), page("c1", """{"kind":"playlist"}"""))
        assertEquals(listOf(false, false, false), askedFor("request"))
        assertEquals(0, feed.requests)
    }

    @Test
    fun theyAreAskedForWhileOneIsShownAndNotAfter() = runBlocking {
        val leave = feed.watchRequests()
        val again = feed.watchRequests()
        follow(page("c0"), page("c1"))
        assertEquals(listOf(true, true, true), askedFor("request"))
        leave()
        leave()
        server.calls.clear()
        follow(page("c2"))
        assertEquals("one screen still shows", listOf(true, true), askedFor("request"))
        again()
        server.calls.clear()
        follow(page("c3"))
        assertEquals(listOf(false, false), askedFor("request"))
    }

    @Test
    fun everyRequestChangeCountsWhateverItsValue() = runBlocking {
        feed.watchRequests()
        follow(
            page("c0"),
            page("c1", """{"kind":"request","requestId":"r1","change":"approved"}"""),
            page("c2", """{"kind":"request","requestId":"r1","change":"withdrawn"}"""),
            page("c3", """{"kind":"request","requestId":"r1","change":"deleted"}"""),
            page("c4", """{"kind":"request","requestId":"r1","change":"a_status_from_later"}"""),
            page("c5", """{"kind":"playlist"}"""),
        )
        assertEquals(4, feed.requests)
    }

    @Test
    fun aResyncReadsRequestsAgainToo() = runBlocking {
        follow(200 to """{"cursor":"c0","resync":true,"events":[]}""")
        assertEquals(1, feed.requests)
    }

    @Test
    fun aRequestsScreenOpeningDuringAPollEndsItAndAsksAgainFromTheSameCursor() = runBlocking {
        val held = CountDownLatch(1)
        var polls = 0
        server.before = {
            polls++
            if (polls == 1) held.await(5, TimeUnit.SECONDS)
            val (status, body) =
                if (polls == 1) page("c1", """{"kind":"playlist"}""") else end
            server.on("GET /events", status, body)
        }
        val following = CoroutineScope(Dispatchers.Default).launch { feed.follow(api) {} }
        while (server.called("GET /events").isEmpty()) delay(10)
        assertFalse("kinds=request" in server.called("GET /events").single().query!!)
        feed.watchRequests()
        delay(300)
        held.countDown()
        following.join()
        val calls = server.called("GET /events")
        assertEquals(2, calls.size)
        assertTrue("kinds=request" in calls[1].query!!)
        assertFalse(
            "the unanswered poll's events are not taken, so none is lost",
            "after=c1" in calls[1].query!!,
        )
        assertEquals(0, feed.playlists)
    }
}

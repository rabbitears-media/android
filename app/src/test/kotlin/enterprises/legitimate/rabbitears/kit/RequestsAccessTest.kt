package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Requests shows while Me.requests is true and the server lists request-withdraw. */
class RequestsAccessTest {
    private val server = FakeServer()

    /** A session leaves its route where the next test would find it. */
    @After
    fun tearDown() {
        ServerRoute.current = null
    }

    private val store =
        MemoryCredentialStore().apply {
            server = "http://192.168.1.20:8477"
            token = "t1"
        }
    private val app = AppModel(store, "Pixel 9", server.http)

    private fun health(features: String) =
        server.on(
            "GET /health",
            200,
            """{"status":"ok","version":"0.64.0","setupRequired":false,"passwordReset":false,""" +
                """"features":$features}""",
        )

    @Test
    fun theFeatureIsDeclaredWithTheReleaseThatAddedIt() {
        assertEquals("0.64.0", Features.known[Features.REQUEST_WITHDRAW])
        assertEquals("request-withdraw", Features.REQUEST_WITHDRAW)
    }

    @Test
    fun showsWhileMeSaysSoAndTheServerListsWithdrawing() = runBlocking {
        health("""["request-withdraw","later-feature"]""")
        server.on("GET /me", body = Json.me(requests = true))
        app.restore()
        assertTrue(app.requestsShown)
    }

    @Test
    fun hiddenWhenMeSaysRequestsAreOff() = runBlocking {
        health("""["request-withdraw"]""")
        server.on("GET /me", body = Json.me(requests = false))
        app.restore()
        assertFalse(app.requestsShown)
    }

    @Test
    fun hiddenOnAServerThatDoesNotListWithdrawing() = runBlocking {
        health("""["request-events-to-requesters"]""")
        server.on("GET /me", body = Json.me(requests = true))
        app.restore()
        assertFalse(app.requestsShown)
    }

    @Test
    fun aHouseholdEventsReadOfMeTurnsItOffAndTheScreensGo() = runBlocking {
        health("""["request-withdraw"]""")
        server.on("GET /me", body = Json.me(requests = true))
        app.restore()
        assertTrue(app.requestsShown)
        server.on("GET /me", body = Json.me(requests = false))
        app.reload()
        assertFalse(app.requestsShown)
    }
}

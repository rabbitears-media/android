package enterprises.legitimate.rabbitears.kit

import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerRouteTest {
    private val server = FakeServer()
    private val asked = mutableListOf<String>()
    private val id = PinnedTrustTest.SERVER_ID
    private val pin = TlsServer.FIXTURE_PINS.getValue("p384")
    private val old = ServerEndpoint("http://192.168.1.20:8477")
    private val new = ServerEndpoint("http://192.168.1.31:8477")

    /** Health at each origin answers with that server id; any other origin refuses. */
    private fun answering(vararg at: Pair<String, String>) {
        server.type = { "application/json" }
        server.respond = { request ->
            val origin = request.url.toString().substringBefore("/api/")
            synchronized(asked) { asked += "${request.method} ${request.url}" }
            val serverId = at.toMap()[origin] ?: throw ConnectException("Connection refused")
            if (request.url.encodedPath.endsWith("/health"))
                200 to
                    """{"status":"ok","version":"0.40.0","setupRequired":false,""" +
                        """"passwordReset":false,"serverId":"$serverId"}"""
            else null
        }
    }

    private val browses = AtomicInteger()
    private var found = listOf<FoundServer>()
    private val browser = Browser { _, report ->
        browses.incrementAndGet()
        found.forEach(report)
        val stop: () -> Unit = {}
        stop
    }
    private var now = 0L
    private var kept: ServerEndpoint? = null

    private fun route(key: ServerEndpoint = old) =
        ServerRoute(
                key,
                serverId = id,
                pin = pin,
                rediscovery = Rediscovery(browser, server.http, windowMs = 1_000),
                moved = { kept = it },
                clock = { now },
            )
            .also { ServerRoute.current = it }

    @After
    fun tearDown() {
        ServerRoute.current = null
    }

    private fun me(key: ServerEndpoint = old) = Api(key, "t1", server.http)

    @Test
    fun aPinnedLanSessionSendsItsTokenOverTlsAtItsAddress() = runBlocking {
        route()
        answering("https://192.168.1.20:8477" to id)
        me().call { system.getHealth() }
        assertEquals(listOf("GET https://192.168.1.20:8477/api/v2/health"), asked)
        assertEquals("http://192.168.1.20:8477/s/1", old.resolveStream("/s/1"))
    }

    @Test
    fun anUnreachableLanServerIsFoundByIdAndItsNewAddressKept() = runBlocking {
        route()
        found =
            listOf(
                FoundServer("Other", ServerEndpoint("http://192.168.1.40:8477"), "someone-else"),
                FoundServer("Den", new, id),
            )
        answering("https://192.168.1.31:8477" to id, "https://192.168.1.40:8477" to id)
        val health = me().call { system.getHealth() }
        assertEquals(id, health.serverId)
        assertEquals(new, kept)
        assertEquals(new, ServerRoute.current?.at)
        assertFalse(
            "a candidate advertising another id is never asked",
            asked.any { "192.168.1.40" in it },
        )
        assertEquals("GET https://192.168.1.31:8477/api/v2/health", asked.last())
        assertEquals("http://192.168.1.31:8477/s/1", old.resolveStream("/s/1"))
    }

    @Test
    fun aCandidateWithoutAnIdMustAnswerHealthAsTheServer() = runBlocking {
        route()
        val broadcast = FoundServer.fromReply("RABBIT-EARS SERVER 1 8477 Den", "192.168.1.31")!!
        assertNull(broadcast.id)
        found = listOf(broadcast)
        answering("https://192.168.1.31:8477" to "another-server")
        assertTrue(runCatching { me().call { system.getHealth() } }.isFailure)
        assertNull(kept)
        assertEquals(old, ServerRoute.current?.at)

        now += ServerRoute.RETRY_MS
        answering("https://192.168.1.31:8477" to id)
        me().call { system.getHealth() }
        assertEquals(new, kept)
    }

    @Test
    fun aTimedOutRequestIsSentAgainOnlyWhenItIsSafeToRepeat() = runBlocking {
        found = listOf(FoundServer("Den", new, id))
        answering("https://192.168.1.31:8477" to id)
        val elsewhere = server.respond
        server.respond = { request ->
            if (request.url.host != "192.168.1.20") elsewhere(request)
            else {
                synchronized(asked) { asked += "${request.method} ${request.url}" }
                throw SocketTimeoutException("timeout")
            }
        }
        server.on("POST /me/lock", 204)

        route()
        assertTrue(runCatching { me().call { profiles.lockDevice() } }.isFailure)
        assertEquals("rediscovered all the same", new, ServerRoute.current?.at)
        assertEquals(1, asked.count { it.startsWith("POST") })

        route()
        me().call { system.getHealth() }
        assertEquals("GET https://192.168.1.31:8477/api/v2/health", asked.last())
    }

    private fun healthChecks() = synchronized(asked) { asked.count { it.endsWith("/health") } }

    @Test
    fun theServersOwnErrorStandsOnceHealthProvesItsId() = runBlocking {
        route()
        found = listOf(FoundServer("Den", new, id))
        answering("https://192.168.1.20:8477" to id, "https://192.168.1.31:8477" to id)
        for (status in listOf(404, 500)) {
            server.error("GET /me", status, "internal")
            val error = runCatching { me().call { auth.getMe() } }.exceptionOrNull()
            assertEquals(status, ApiError.from(error!!)?.status)
        }
        assertEquals(0, browses.get())
        assertEquals(old, ServerRoute.current?.at)
        assertEquals("the second failure takes the first one's check", 1, healthChecks())

        now += ServerRoute.VERDICT_MS
        runCatching { me().call { auth.getMe() } }
        assertEquals("a check stands for 15 seconds", 2, healthChecks())
        assertEquals(0, browses.get())
    }

    @Test
    fun aServerThatAnsweredThenStoppedIsLookedForAtOnce() = runBlocking {
        route()
        found = listOf(FoundServer("Den", new, id))
        answering("https://192.168.1.20:8477" to id, "https://192.168.1.31:8477" to id)
        server.error("GET /me", 404, "not_found")
        assertTrue(runCatching { me().call { auth.getMe() } }.isFailure)
        assertEquals(1, healthChecks())

        answering("https://192.168.1.31:8477" to id)
        server.on("GET /me", body = Json.me())
        assertEquals("Helga", me().call { auth.getMe() }.account.name)
        assertEquals(
            "no answer asks Health again within 15 seconds",
            "GET https://192.168.1.20:8477/api/v2/health",
            asked.filter { "/health" in it }[1],
        )
        assertEquals(1, browses.get())
        assertEquals(new, ServerRoute.current?.at)
    }

    @Test
    fun aCallItsCallerCancelledIsNeitherCheckedNorLookedFor() {
        route()
        found = listOf(FoundServer("Den", new, id))
        lateinit var call: Call
        server.respond = { request ->
            synchronized(asked) { asked += "${request.method} ${request.url}" }
            call.cancel()
            530 to ""
        }
        call =
            me().http.newCall(Request.Builder().url("http://192.168.1.20:8477/api/v2/me").build())
        runCatching { call.execute().close() }
        assertEquals(listOf("GET https://192.168.1.20:8477/api/v2/me"), asked)
        assertEquals(0, browses.get())
    }

    private val public = ServerEndpoint("https://media.example.com")

    /** What answers in the server's place at [public]: [answer], as [type], or what it throws. */
    private class Stranger(
        val name: String,
        val type: String = "application/json",
        val answer: (Request) -> Pair<Int, String>,
    )

    private val strangers =
        listOf(
            Stranger("a dead tunnel's 530", "text/plain") { 530 to "error code: 1033" },
            Stranger("a captive portal's page", "text/html") { 200 to "<html></html>" },
            Stranger("a certificate the platform refuses") {
                throw SSLHandshakeException("certificate expired")
            },
            Stranger("another key") {
                throw SSLHandshakeException("pin").apply {
                    initCause(PinMismatch(it.url.host, 443))
                }
            },
            Stranger("no answer in time") { throw SocketTimeoutException("timeout") },
            Stranger("nothing at all") { throw ConnectException("Connection refused") },
        )

    /** At [public], [stranger] answers every request; at [new], the server answers. */
    private fun replacedBy(stranger: Stranger) {
        answering("https://192.168.1.31:8477" to id)
        val local = server.respond
        server.respond = { request ->
            if (request.url.host != public.host) local(request)
            else {
                synchronized(asked) { asked += "${request.method} ${request.url}" }
                stranger.answer(request)
            }
        }
        server.type = { if (it.url.host == public.host) stranger.type else "application/json" }
    }

    @Test
    fun aPublicAddressThatIsNotTheServerLeavesEachReadToTheServerFoundLocally() = runBlocking {
        server.on("GET /me", body = Json.me())
        for (stranger in strangers) {
            route(public)
            found = listOf(FoundServer("Den", new, id))
            replacedBy(stranger)
            asked.clear()
            val me = me(public).call { auth.getMe() }
            assertEquals(stranger.name, "Helga", me.account.name)
            assertEquals(stranger.name, new, ServerRoute.current?.at)
            assertTrue(stranger.name, "GET https://media.example.com/api/v2/health" in asked)
            assertEquals(stranger.name, "GET https://192.168.1.31:8477/api/v2/me", asked.last())
        }
    }

    @Test
    fun aWriteSomethingElseAnsweredIsNeverSentAgainButTheRouteStillMoves() = runBlocking {
        server.on("POST /me/lock", 204)
        server.on("GET /me", body = Json.me())
        route(public)
        found = listOf(FoundServer("Den", new, id))
        replacedBy(strangers.first())
        val error = runCatching { me(public).call { profiles.lockDevice() } }.exceptionOrNull()
        assertTrue("$error", error is NotResent)
        assertEquals(new, ServerRoute.current?.at)
        assertEquals(
            listOf("POST https://media.example.com/api/v2/me/lock"),
            asked.filter { it.startsWith("POST") },
        )
        me(public).call { auth.getMe() }
        assertEquals("GET https://192.168.1.31:8477/api/v2/me", asked.last())
    }

    @Test
    fun aWriteThatFoundNothingAtThePublicAddressIsSentWhereTheServerIsFound() = runBlocking {
        server.on("POST /me/lock", 204)
        route(public)
        found = listOf(FoundServer("Den", new, id))
        replacedBy(strangers.last())
        me(public).call { profiles.lockDevice() }
        assertEquals(
            listOf(
                "POST https://media.example.com/api/v2/me/lock",
                "POST https://192.168.1.31:8477/api/v2/me/lock",
            ),
            asked.filter { it.startsWith("POST") },
        )
    }

    @Test
    fun aPublicAddressThatIsNotTheServerAndNoServerLocallyFailsAsNoServer() = runBlocking {
        server.on("GET /me", body = Json.me())
        route(public)
        found = emptyList()
        replacedBy(strangers.first())
        var unreachable = 0
        val error = runCatching {
            Api(public, "t1", server.http, onUnreachable = { unreachable++ }).call { auth.getMe() }
        }
            .exceptionOrNull()
        assertTrue("$error", error is ServerLost)
        assertEquals(AppError.Unreachable, AppError.from(error!!, AppError.SignedOut))
        assertEquals(1, unreachable)
        assertEquals(public, ServerRoute.current?.at)
    }

    @Test
    fun aPublicServerUsesItsLanAddressForNowAndGoesBackOnceThePublicOneAnswers() = runBlocking {
        route(public)
        found = listOf(FoundServer("Den", new, id))
        answering("https://192.168.1.31:8477" to id)
        me(public).call { system.getHealth() }
        assertNull("the public address stays stored", kept)
        assertEquals(new, ServerRoute.current?.at)
        assertEquals("GET https://192.168.1.31:8477/api/v2/health", asked.last())

        assertFalse(ServerRoute.current!!.returnToStored(server.http))
        answering(
            "https://media.example.com" to "another-server",
            "https://192.168.1.31:8477" to id,
        )
        assertFalse(ServerRoute.current!!.returnToStored(server.http))
        replacedBy(strangers.first())
        assertFalse(ServerRoute.current!!.returnToStored(server.http))
        assertEquals("a dead tunnel's 530 is no return", new, ServerRoute.current?.at)
        answering("https://media.example.com" to id)
        assertTrue(ServerRoute.current!!.returnToStored(server.http))
        assertEquals(public, ServerRoute.current?.at)
    }

    @Test
    fun rediscoveryNeverRunsBesideItselfNorLoops() {
        route()
        answering()
        val inside = CountDownLatch(1)
        val release = CountDownLatch(1)
        found = emptyList()
        val held = Browser { _, _ ->
            browses.incrementAndGet()
            inside.countDown()
            release.await()
            val stop: () -> Unit = {}
            stop
        }
        ServerRoute.current =
            ServerRoute(
                old,
                serverId = id,
                pin = pin,
                rediscovery = Rediscovery(held, server.http, 200),
                clock = { now },
            )
        val failures = AtomicInteger()
        val requests =
            List(5) {
                thread {
                    runBlocking {
                        if (runCatching { me().call { system.getHealth() } }.isFailure)
                            failures.incrementAndGet()
                    }
                }
            }
        inside.await()
        Thread.sleep(200)
        release.countDown()
        requests.forEach { it.join() }
        assertEquals(5, failures.get())
        assertEquals(1, browses.get())

        // Straight after one that found nothing, the next trigger fails at once.
        assertTrue(runBlocking { runCatching { me().call { system.getHealth() } } }.isFailure)
        assertEquals(1, browses.get())
        now += ServerRoute.RETRY_MS
        assertTrue(runBlocking { runCatching { me().call { system.getHealth() } } }.isFailure)
        assertEquals(2, browses.get())
    }

    @Test
    fun aBroadcastReplyIsReadAsTheServerFormatsIt() {
        assertEquals(
            FoundServer("Den TV", ServerEndpoint("http://192.168.1.31:9000")),
            FoundServer.fromReply("RABBIT-EARS SERVER 1 9000 Den TV", "192.168.1.31"),
        )
        assertEquals("", FoundServer.fromReply("RABBIT-EARS SERVER 1 8477", "10.0.0.2")?.name)
        assertNull(FoundServer.fromReply("RABBIT-EARS DISCOVER 1", "10.0.0.2"))
        assertNull(FoundServer.fromReply("RABBIT-EARS SERVER 1 99999", "10.0.0.2"))
    }
}

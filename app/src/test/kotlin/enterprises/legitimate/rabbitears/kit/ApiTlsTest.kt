package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** Every signed-in client reaches the server through one TLS stack, so they share connections. */
class ApiTlsTest {
    private val server =
        TlsServer("p384").also { it.routes["GET /health"] = 200 to PinnedTrustTest.HEALTH }

    @After
    fun tearDown() {
        server.close()
        ServerRoute.current = null
    }

    @Test
    fun clientsOfTwoApisShareOneSocketFactory() {
        val key = ServerEndpoint("http://127.0.0.1:${server.port}")
        assertSame(Api(key, "t1").http.sslSocketFactory, Api(key, "t2").http.sslSocketFactory)
    }

    @Test
    fun twoApisAskingTheServerInTurnShareItsConnection() = runBlocking {
        val key = ServerEndpoint("http://127.0.0.1:${server.port}")
        ServerRoute.current =
            ServerRoute(key, serverId = PinnedTrustTest.SERVER_ID, pin = server.pin)
        val first = Api(key, "t1")
        first.http.connectionPool.evictAll()
        first.call { system.getHealth() }
        Api(key, "t1").call { system.getHealth() }
        assertEquals(1, first.http.connectionPool.connectionCount())
    }
}

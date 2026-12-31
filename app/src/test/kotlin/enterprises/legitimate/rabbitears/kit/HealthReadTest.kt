package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.Health
import enterprises.legitimate.rabbitears.kit.AppError.NoServer
import enterprises.legitimate.rabbitears.kit.AppModel.Phase
import java.io.File
import java.net.URI
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A Health with one field that does not read: every reader of it keeps the server, with that field
 * at its default, and the answer goes once to the server's Logs. One that is not this server's
 * answer is still no server.
 */
class HealthReadTest {
    private val json = Serializer.kotlinxSerializationJson
    private val server = FakeServer()
    private val store =
        MemoryCredentialStore().apply {
            server = "http://192.168.1.20:8477"
            token = "t1"
        }
    private val app = AppModel(store, "Pixel 9", server.http)
    private val scope = CoroutineScope(Job())
    private val errors =
        ClientErrors(
            File(Files.createTempDirectory("health").toFile(), "queue.json"),
            "1.0.1",
            "Android 16",
            { true },
            scope,
        )

    @After
    fun reset() {
        ClientErrors.shared = null
        scope.cancel()
    }

    /** The recorded answer of the current server, with the optional fields it leaves out. */
    private val recorded: JsonObject =
        JsonObject(
            json
                .parseToJsonElement(
                    javaClass.getResource("/contract/current/getHealth.json")!!.readText(),
                )
                .jsonObject +
                mapOf(
                    "publicUrl" to JsonPrimitive("https://media.example.com"),
                    "setupFromHere" to JsonPrimitive(true),
                    "development" to JsonPrimitive(false),
                ),
        )

    private val id = recorded.getValue("serverId").let { (it as JsonPrimitive).content }

    /** Each field of [recorded] broken one way a later server could send it, with its default. */
    private val broken: Map<String, Pair<JsonElement?, (Health) -> Any?>> =
        mapOf(
            "status" to (buildJsonObject {} to { h: Health -> h.status }),
            "setupRequired" to (JsonPrimitive("yes") to { h: Health -> h.setupRequired }),
            "passwordReset" to (null to { h: Health -> h.passwordReset }),
            "setupFromHere" to (JsonPrimitive("maybe") to { h: Health -> h.setupFromHere }),
            "development" to (buildJsonObject {} to { h: Health -> h.development }),
            "serverName" to (buildJsonObject {} to { h: Health -> h.serverName }),
            "publicUrl" to (JsonPrimitive("http://[not a url") to { h: Health -> h.publicUrl }),
            "timeZone" to (JsonArray(emptyList()) to { h: Health -> h.timeZone }),
            "serverId" to (JsonArray(emptyList()) to { h: Health -> h.serverId }),
        )

    private val defaults =
        mapOf<String, Any?>(
            "status" to Health.Status.ok,
            "setupRequired" to false,
            "passwordReset" to false,
            "setupFromHere" to null,
            "development" to null,
            "serverName" to null,
            "publicUrl" to null,
            "timeZone" to null,
            "serverId" to null,
        )

    private fun without(field: String, to: JsonElement?) =
        JsonObject(recorded - field + (to?.let { mapOf(field to it) } ?: emptyMap()))

    private fun answers(body: Any) {
        server.respond = {
            if (it.url.encodedPath.endsWith("/health")) 200 to body.toString() else null
        }
    }

    private inline fun each(check: (field: String, body: JsonObject) -> Unit) {
        for ((field, broke) in broken) check(field, without(field, broke.first))
    }

    private val base = ServerEndpoint("https://media.example.com")

    @Test
    fun theEndpointKeepsAHealthWhoseFieldDoesNotRead() = runBlocking {
        each { field, body ->
            answers(body)
            val health = base.health(server.http, 1_000)
            assertEquals(field, defaults[field], broken.getValue(field).second(health))
            assertEquals(field, "0.61.1", health.version)
            if (field != "serverId") assertEquals(field, id, health.serverId)
            if (field != "serverName") assertEquals(field, "Test", health.serverName)
            if (field != "publicUrl")
                assertEquals(field, URI("https://media.example.com"), health.publicUrl)
        }
    }

    @Test
    fun aCheckOfTheAddressFindsTheServerWhateverFieldDoesNotRead() = runBlocking {
        each { field, body ->
            answers(body)
            val found = ServerAddress("media.example.com").find(server.http)
            assertEquals(field, base, found.endpoint)
            assertEquals(field, if (field == "serverName") null else "Test", found.name)
        }
    }

    @Test
    fun aRouteProbeAnswersByTheServerIdWhateverElseDoesNotRead() = runBlocking {
        val rediscovery = Rediscovery({ _, _ -> {} }, server.http)
        each { field, body ->
            answers(body)
            assertEquals(field, field != "serverId", rediscovery.proves(base, id, null))
        }
    }

    @Test
    fun discoveryListsAServerWhoseHealthPartlyReads() = runBlocking {
        val home = FoundServer("Home Media", ServerEndpoint.of("192.168.1.20", 8477))
        each { field, body ->
            answers(body)
            val servers = FoundServers(this, server.http)
            servers.found(home).join()
            assertEquals(field, listOf(home), servers.listed)
        }
    }

    @Test
    fun aLaunchKeepsWhatReadsAndReportsTheRestOnce() = runBlocking {
        ClientErrors.shared = errors
        store.token = "t1"
        server.on("GET /me", body = Json.me())
        each { field, body ->
            errors.clear()
            answers(body)
            server.on("GET /me", body = Json.me())
            val launch = AppModel(store, "Pixel 9", server.http)
            launch.restore()
            launch.restore()
            assertEquals(field, Phase.Browsing, launch.phase)
            assertEquals(field, "0.61.1", launch.serverVersion)
            assertEquals(
                field,
                if (field == "serverName") null else "Test",
                store.serverName,
            )
            assertEquals(
                field,
                if (field == "publicUrl") null else "https://media.example.com",
                store.serverPublicUrl,
            )
            assertEquals(
                field,
                if (field == "timeZone") null else "UTC",
                store.serverZone,
            )
            assertEquals(
                field,
                1,
                errors.recent.count { it.context == "getHealth" },
            )
        }
    }

    @Test
    fun aHealthThatReadsWholeIsNotReported() = runBlocking {
        ClientErrors.shared = errors
        answers(recorded)
        server.on("GET /me", body = Json.me())
        app.restore()
        assertEquals("0.61.1", app.serverVersion)
        assertTrue(errors.recent.isEmpty())
    }

    @Test
    fun aServersVersionDoesNotOutliveItsSignIn() = runBlocking {
        answers(recorded)
        server.on("GET /me", body = Json.me())
        server.on("POST /auth/sign-out", 204)
        app.restore()
        assertEquals("0.61.1", app.serverVersion)
        app.signOut()
        assertNull(app.serverVersion)

        store.server = "http://192.168.1.20:8477"
        store.token = "t1"
        app.restore()
        assertEquals("0.61.1", app.serverVersion)
        server.respond = { if (it.url.encodedPath.endsWith("/health")) 503 to "" else null }
        server.error("GET /me", 401, "unauthorized")
        app.restore()
        assertEquals("the server forgot the device", Phase.SignedOut, app.phase)
        assertNull(app.serverVersion)
    }

    @Test
    fun aMismatchIsNamedByTheVersionWhateverElseDoesNotRead() = runBlocking {
        answers(without("setupRequired", JsonPrimitive("yes")) + ("version" to "0.70.0"))
        server.on("GET /me", body = VersionMismatchTest.UNREADABLE)
        app.restore()
        assertEquals(Phase.Mismatched, app.phase)
        assertEquals(VersionMismatch.Differs("192.168.1.20", "0.70.0"), app.mismatch)
    }

    @Test
    fun anAnswerThatIsNotThisServersIsNoServer() = runBlocking {
        val rediscovery = Rediscovery({ _, _ -> {} }, server.http)
        val home = FoundServer("Home Media", ServerEndpoint.of("192.168.1.20", 8477))
        for (body in
            listOf(
                "<html>Welcome</html>",
                "[]",
                "\"ok\"",
                "null",
                """{"status":"ok"}""",
                """{"status":"ok","version":[],"setupRequired":false,"passwordReset":false}""",
                """{"status":"ok","version":null,"setupRequired":false,"passwordReset":false}""",
            )) {
            answers(body)
            val check = runCatching { ServerAddress("media.example.com").find(server.http) }
            assertEquals(
                body,
                NoServer.Kind.NotRabbitEars,
                (check.exceptionOrNull() as? NoServer)?.kind,
            )
            assertFalse(body, rediscovery.proves(base, id, null))
            val servers = FoundServers(this, server.http)
            servers.found(home).join()
            assertTrue(body, servers.listed.isEmpty())
        }
    }

    private operator fun JsonObject.plus(pair: Pair<String, String>) =
        JsonObject(this + (pair.first to JsonPrimitive(pair.second)))
}

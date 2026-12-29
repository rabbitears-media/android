package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.BuildConfig
import enterprises.legitimate.rabbitears.kit.AppModel.Phase
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A launch or sign-in against a server of another release than this build's, through the generated
 * client's own decoding: a server that answers is never called unreachable, and its Health version
 * says which is behind.
 */
class VersionMismatchTest {
    private val server = FakeServer()
    private val store =
        MemoryCredentialStore().apply {
            server = "http://media.example.com:8477"
            token = "old"
        }
    private val app = AppModel(store, "Pixel 9", server.http)
    private val scope = CoroutineScope(Job())
    private val errors =
        ClientErrors(
            File(Files.createTempDirectory("mismatch").toFile(), "queue.json"),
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

    private fun health(version: String) =
        server.on(
            "GET /health",
            body =
                """{"status":"ok","version":"$version","setupRequired":false,"passwordReset":false}""",
        )

    private suspend fun failed(block: suspend () -> Unit): Throwable? = runCatching {
        block()
    }
        .exceptionOrNull()

    /** skipSegments is optional from 0.61.1: a 0.59.1 server's Me reads, Intros and Credits off. */
    @Test
    fun aMeWithoutSkipSegmentsLaunchesWithoutIntrosAndCredits() = runBlocking {
        server.on("GET /me", body = ME_0591)
        health("0.59.1")
        app.restore()
        assertEquals(Phase.Browsing, app.phase)
        assertNull(app.me?.skipSegments)
        assertEquals(emptyList<Skips.Setting>(), Skips.settings(app.me))
    }

    @Test
    fun aServerOlderThanTheReplayVersionNeedsAnUpdate() = runBlocking {
        ClientErrors.shared = errors
        server.on("GET /me", body = UNREADABLE)
        health("0.59.1")
        app.restore()
        val behind = VersionMismatch.ServerBehind("media.example.com", "0.59.1")
        assertEquals(Phase.Mismatched, app.phase)
        assertEquals(behind, app.mismatch)
        assertEquals("This server needs an update", behind.title)
        assertEquals(
            "media.example.com runs Rabbit Ears 0.59.1. This app needs " +
                "${ActionQueue.REPLAY_VERSION} or later.",
            behind.detail,
        )
        assertEquals("the session is kept for Try again", "old", store.token)
        assertTrue(
            "the answer that did not read goes to the server's Logs",
            errors.recent.any { it.context == "getMe" },
        )

        server.on("GET /me", body = Json.me())
        health(BuildConfig.API_VERSION)
        app.restore()
        assertEquals("Try again once the server is updated", Phase.Browsing, app.phase)
    }

    @Test
    fun aServerAtTheFloorWhoseMeDoesNotReadDoesNotMatch() = runBlocking {
        server.on("GET /me", body = UNREADABLE)
        health(ActionQueue.REPLAY_VERSION)
        app.restore()
        val differs = VersionMismatch.Differs("media.example.com", ActionQueue.REPLAY_VERSION)
        assertEquals(Phase.Mismatched, app.phase)
        assertEquals(differs, app.mismatch)
        assertEquals("This app and the server don’t match", differs.title)
        assertEquals(
            "media.example.com runs Rabbit Ears ${ActionQueue.REPLAY_VERSION}; this app was " +
                "built for ${BuildConfig.API_VERSION}. Update whichever is older.",
            differs.detail,
        )
        assertEquals("old", store.token)
    }

    @Test
    fun aNewerServerWhoseMeDoesNotReadDoesNotMatch() = runBlocking {
        server.on("GET /me", body = UNREADABLE)
        health("0.70.0")
        app.restore()
        assertEquals(Phase.Mismatched, app.phase)
        assertEquals(VersionMismatch.Differs("media.example.com", "0.70.0"), app.mismatch)
    }

    @Test
    fun aRefusalOfTheServersOwnOtherThanUnauthorizedDoesNotMatch() = runBlocking {
        server.error("GET /me", 404, "not_found")
        health("0.70.0")
        app.restore()
        assertEquals(Phase.Mismatched, app.phase)
        assertEquals(VersionMismatch.Differs("media.example.com", "0.70.0"), app.mismatch)
    }

    @Test
    fun aHealthThatDoesNotReadEitherStillDoesNotMatch() = runBlocking {
        server.on("GET /me", body = UNREADABLE)
        server.on("GET /health", body = """{"status":"ok"}""")
        app.restore()
        val differs = VersionMismatch.Differs("media.example.com", null)
        assertEquals(Phase.Mismatched, app.phase)
        assertEquals(differs, app.mismatch)
        assertEquals(
            "media.example.com runs a Rabbit Ears this app can’t read; this app was built " +
                "for ${BuildConfig.API_VERSION}. Update whichever is older.",
            differs.detail,
        )
    }

    @Test
    fun noAnswerIsStillUnreachable() = runBlocking {
        server.before = { throw IOException("connection refused") }
        app.restore()
        assertEquals(Phase.Unreachable, app.phase)
        assertEquals("old", store.token)
    }

    @Test
    fun aServerErrorIsStillUnreachable() = runBlocking {
        server.error("GET /me", 503, "unavailable")
        health("0.59.1")
        app.restore()
        assertEquals(Phase.Unreachable, app.phase)
    }

    /** A proxy's own page, even a 401, is no answer of the server's. */
    @Test
    fun anErrorPageInAnotherShapeIsStillUnreachable() = runBlocking {
        server.on("GET /me", 401, "<html>Authorization Required</html>")
        health("0.59.1")
        app.restore()
        assertEquals(Phase.Unreachable, app.phase)
        assertEquals("old", store.token)
    }

    /** A proxy before a stopped server answers Me and Health alike with an error page. */
    @Test
    fun anErrorStatusFromHealthTooIsUnreachable() = runBlocking {
        server.on("GET /me", body = UNREADABLE)
        server.on("GET /health", 502, "")
        app.restore()
        assertEquals(Phase.Unreachable, app.phase)
    }

    @Test
    fun aHealthThatGetsNoAnswerIsUnreachable() = runBlocking {
        server.on("GET /me", body = UNREADABLE)
        server.before = { if (it == "GET /health") throw IOException("connection reset") }
        app.restore()
        assertEquals(Phase.Unreachable, app.phase)
    }

    @Test
    fun theServersOwnUnauthorizedStillSignsOut() = runBlocking {
        server.error("GET /me", 401, "unauthorized")
        health("0.59.1")
        app.restore()
        assertEquals(Phase.SignedOut, app.phase)
        assertNull(store.token)
    }

    @Test
    fun signingInToAnOlderServerSaysItNeedsAnUpdate() = runBlocking {
        store.server = null
        store.token = null
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":$UNREADABLE}""")
        health("0.59.1")
        val error = failed { app.signIn("192.168.1.20", "a@example.com", "x") }
        assertEquals(
            "This server needs an update. 192.168.1.20 runs Rabbit Ears 0.59.1. This app needs " +
                "${ActionQueue.REPLAY_VERSION} or later.",
            error?.message,
        )
        assertNull(store.token)
    }

    @Test
    fun aWrongPasswordAtAnOlderServerIsStillAWrongPassword() = runBlocking {
        server.error("POST /auth/sign-in", 401, "unauthorized")
        health("0.59.1")
        val error = failed { app.signIn("192.168.1.20", "a@example.com", "x") }
        assertEquals(AppError.WrongCredentials.message, error?.message)
    }

    @Test
    fun joiningANewerServerWhoseMeDoesNotReadDoesNotMatch() = runBlocking {
        server.on("POST /join/ABCD-EFGH", 201, """{"token":"t1","me":$UNREADABLE}""")
        health("0.70.0")
        val error = failed { app.acceptJoin("192.168.1.20", "ABCD-EFGH", "Sam", "pw") }
        assertEquals(
            AppError.Mismatch(VersionMismatch.Differs("192.168.1.20", "0.70.0")).message,
            error?.message,
        )
    }

    @Test
    fun aTVLinkedAtANewerServerWhoseMeDoesNotReadDoesNotMatch() = runBlocking {
        server.on(
            "POST /device-links",
            201,
            """{"id":"L1","code":"7KQ4-MNP2","link":"/link?code=7KQ4-MNP2",""" +
                """"expiresAt":"2026-12-03T10:10:00Z","pollToken":"p"}""",
        )
        server.on(
            "GET /device-links/L1",
            body =
                """{"status":"approved","expiresAt":"2026-12-03T10:10:00Z",""" +
                    """"signIn":{"token":"t","me":$UNREADABLE}}""",
        )
        health("0.70.0")
        val offer = app.requestLink("192.168.1.20")
        val error = failed { app.pollLink(offer.link, "192.168.1.20") }
        assertEquals(
            AppError.Mismatch(VersionMismatch.Differs("192.168.1.20", "0.70.0")).message,
            error?.message,
        )
    }

    /**
     * A newer server's values this build doesn't list, and fields it doesn't know, don't stop a
     * launch.
     */
    @Test
    fun aNewerServersUnknownValuesAndFieldsStillLaunch() = runBlocking {
        val me =
            Json.me(
                    1,
                    Json.account("1", "Helga"),
                    Json.account("2", "Sam", kind = "teen", filterMode = "curated"),
                )
                .replace(""""platform":"android"""", """"platform":"visionos"""")
                .replace(
                    """"gravatar":false,""",
                    """"gravatar":false,"seasonPasses":{"on":true},""",
                )
        server.on("GET /me", body = me)
        health("0.70.0")
        app.restore()
        assertEquals(Phase.Browsing, app.phase)
        assertEquals(
            listOf("adult", "unknown_default_open_api"),
            app.profiles.map { it.kind.value },
        )
    }

    /**
     * The server refuses this build as below its floor: the app needs the update, not the server.
     */
    @Test
    fun aServerThatRefusesThisAppAsTooOldAsksForTheAppsUpdate() = runBlocking {
        ClientErrors.shared = errors
        server.on("GET /me", 426, TOO_OLD)
        health("0.70.0")
        app.restore()
        val behind = VersionMismatch.ClientBehind("media.example.com")
        assertEquals(Phase.Mismatched, app.phase)
        assertEquals(behind, app.mismatch)
        assertEquals("This app needs an update", behind.title)
        assertEquals(
            "media.example.com no longer supports this version. Update Rabbit Ears to continue.",
            behind.detail,
        )
        assertEquals("the session is kept", "old", store.token)
        assertEquals("a refusal with its own screen", emptyList<Any>(), errors.recent)
    }

    @Test
    fun signingInToAServerThatRefusesThisAppAsTooOldAsksForTheAppsUpdate() = runBlocking {
        store.server = null
        store.token = null
        server.on("POST /auth/sign-in", 426, TOO_OLD)
        health("0.70.0")
        val error = failed { app.signIn("192.168.1.20", "a@example.com", "x") }
        assertEquals(
            "This app needs an update. 192.168.1.20 no longer supports this version. Update " +
                "Rabbit Ears to continue.",
            error?.message,
        )
        assertNull(store.token)
    }

    /**
     * A launch needs only the device, the account and the active profile: the rest takes its
     * default or is left out, and the answer that did not read is reported once.
     */
    @Test
    fun aMeWhoseOtherFieldsDoNotReadLaunchesOnItsMinimum() = runBlocking {
        ClientErrors.shared = errors
        server.on("GET /me", body = PARTLY)
        health("0.70.0")
        app.restore()
        assertEquals(Phase.Browsing, app.phase)
        assertEquals(false, app.me?.requests)
        assertNull(app.me?.household)
        assertEquals(listOf("Helga"), app.profiles.map { it.name })
        assertEquals("old", store.token)
        assertEquals(listOf("getMe"), errors.recent.map { it.context })

        app.restore()
        assertEquals(Phase.Browsing, app.phase)
        assertEquals("one report however often it recurs", 1, errors.recent.size)
    }

    @Test
    fun signingInWithAMeWhoseOtherFieldsDoNotReadSignsIn() = runBlocking {
        store.server = null
        store.token = null
        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":$PARTLY}""")
        server.on("GET /me", body = PARTLY)
        health("0.70.0")
        app.signIn("192.168.1.20", "a@example.com", "x")
        assertEquals(Phase.ChoosingProfile, app.phase)
        assertEquals(listOf("Helga"), app.profiles.map { it.name })
        assertEquals("t1", store.token)
    }

    companion object {
        /** Me as server 0.59.1 sends it, before skipSegments. */
        val ME_0591 = Json.me().replace(""""skipSegments":false,""", "")

        /** A Me this build can't read, not even the minimum a launch needs: no active profile. */
        val UNREADABLE = Json.me().replace(""""activeProfileId":1,""", "")

        /**
         * A Me whose fields past the minimum don't read: requests is gone, household has another
         * type and the second profile lacks its kind.
         */
        val PARTLY =
            Json.me(1, Json.account("1", "Helga"), Json.account("2", "Sam"))
                .replace(""""requests":false,""", "")
                .replace(Regex(""""household":\{[^}]*\}"""), """"household":"Helga's"""")
                .replace(""""kind":"adult","name":"Sam"""", """"name":"Sam"""")

        private const val TOO_OLD = """{"code":"client_too_old","message":"Update this app."}"""
    }
}

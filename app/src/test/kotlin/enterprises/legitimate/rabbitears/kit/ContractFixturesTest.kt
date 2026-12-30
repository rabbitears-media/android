package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.PlaybackRequest
import enterprises.legitimate.rabbitears.api.models.ProfilePreferences
import enterprises.legitimate.rabbitears.kit.AppModel.Phase
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * Real answers of three servers, recorded under `contract/`: the oldest this build supports, the
 * current one, and the current one with fields, enum values, a feature, a replica table and replica
 * columns no client knows. Each set decodes, launches to Browsing and gives its replica through the
 * app's own code.
 */
@RunWith(Parameterized::class)
class ContractFixturesTest(private val set: String) {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()
    private val store =
        MemoryCredentialStore().apply {
            server = BASE
            token = "tok"
        }
    private val scope = CoroutineScope(Job())
    private val errors =
        ClientErrors(
            File(Files.createTempDirectory("contract").toFile(), "queue.json"),
            "1.0.1",
            "Android 16",
            { true },
            scope,
        )
    private val entries =
        Serializer.kotlinxSerializationJson
            .parseToJsonElement(text("manifest.json"))
            .jsonObject["files"]!!
            .jsonArray
            .map { it.jsonObject }

    @After
    fun tearDown() = runBlocking {
        ClientErrors.shared = null
        scope.cancel()
        fixture.remove()
    }

    private fun text(name: String) = javaClass.getResource("/contract/$set/$name")!!.readText()

    private fun JsonObject.string(key: String) = this[key]!!.jsonPrimitive.content

    private val JsonObject.url
        get() = "$BASE${string("path")}".toHttpUrl()

    /** The snapshot as the server served it, in a file of its own the adoption may move. */
    private fun snapshot(): File =
        Files.createTempFile(fixture.directory.parentFile.toPath(), "snapshot", ".part")
            .toFile()
            .also { file ->
                javaClass.getResourceAsStream("/contract/$set/snapshot.sqlite")!!.use { input ->
                    file.outputStream().use(input::copyTo)
                }
            }

    /**
     * The set's successful answer to [request], by method and path, the query too where two answers
     * share a path; a sync with no afterVersion asks for the snapshot.
     */
    private fun answer(request: Request): Pair<Int, String>? {
        val path = request.url.encodedPath
        val changes = path.endsWith("/sync/changes")
        val matching = entries.filter {
            it.string("method") == request.method &&
                it.url.encodedPath == path &&
                it["status"]!!.jsonPrimitive.int in 200..299 &&
                it.string("file").endsWith(".json")
        }
        val entry =
            if (changes)
                matching.firstOrNull {
                    ("afterVersion" in it.url.queryParameterNames) ==
                        ("afterVersion" in request.url.queryParameterNames)
                }
            else
                matching.firstOrNull { it.url.query == request.url.query } ?: matching.firstOrNull()
        entry ?: return null
        return entry["status"]!!.jsonPrimitive.int to text(entry.string("file"))
    }

    /** Serves the set; anything it did not record is the server's not_found. */
    private fun serve() {
        server.file = { if (it.url.encodedPath.endsWith("/sync/snapshot")) snapshot() else null }
        server.respond = {
            answer(it) ?: (404 to """{"code":"not_found","message":"not recorded"}""")
        }
    }

    private val me
        get() =
            text("getMe.json").let {
                Serializer.kotlinxSerializationJson.parseToJsonElement(it).jsonObject
            }

    private val profile
        get() = me.string("activeProfileId")

    private val snapshotFacts =
        Snapshot.snapshot(
            DeviceFacts(
                listOf(CodecFacts("video/avc", true)),
                ScreenFacts(1920, 1080, 60.0),
                emptyList(),
                PathFacts(),
            ),
            ServerEndpoint(BASE),
            QualityChoice.Original,
        )

    /** The app's own call for each recorded operation it makes, by the recorded path. */
    private fun call(entry: JsonObject): Api.() -> Any {
        val url = entry.url
        val segments = url.pathSegments
        return when (val operation = entry.string("operationId")) {
            "getHealth" -> { ->
                lenient.readHealth()
            }
            "getMe" -> { ->
                lenient.readMe()
            }
            "setProfilePreferences" -> { ->
                profiles.setProfilePreferences(segments[3], ProfilePreferences())
            }
            "getHome" -> { ->
                profiles.getHome(segments[3], LocalDate.parse(url.queryParameter("date")))
            }
            "listLibraries" -> { ->
                libraries.listLibraries()
            }
            "getItem" -> { ->
                items.getItem(segments.last())
            }
            "startPlayback" -> { ->
                playback.startPlayback(PlaybackRequest(profile, uid(1), snapshotFacts))
            }
            "getSyncChanges" -> { ->
                sync.getSyncChanges(
                    1,
                    afterVersion = url.queryParameter("afterVersion")?.toLong(),
                )
            }
            else -> error("no call for $operation")
        }
    }

    @Test
    fun everyRecordedOperationIsOneThisBuildMakesOrOneItLeavesAlone() {
        val recorded = entries.map { it.string("operationId") }.toSet()
        assertEquals(emptySet<String>(), recorded - USED - UNUSED - "getSyncSnapshot")
    }

    @Test
    fun everyAnswerToAnOperationThisBuildMakesDecodes() = runBlocking {
        ClientErrors.shared = errors
        val api = server.api()
        for (entry in entries.filter { it.string("operationId") in USED }) {
            val file = entry.string("file")
            val status = entry["status"]!!.jsonPrimitive.int
            server.respond = { status to text(file) }
            val outcome = runCatching { api.call(call(entry)) }
            if (status in 200..299)
                assertTrue("$set/$file: ${outcome.exceptionOrNull()}", outcome.isSuccess)
            else {
                val code =
                    Serializer.kotlinxSerializationJson
                        .parseToJsonElement(text(file))
                        .jsonObject
                        .string("code")
                assertEquals("$set/$file", code, ApiError.from(outcome.exceptionOrNull()!!)?.code)
            }
        }
        assertEquals("nothing went unread", emptyList<Any>(), errors.recent)
    }

    @Test
    fun aLaunchReachesBrowsingWithTheReplicaAndHome() = runBlocking {
        ClientErrors.shared = errors
        serve()
        val app = AppModel(store, "Pixel 9", server.http, replicaDirectory = fixture.directory)
        app.restore()
        assertEquals(Phase.Browsing, app.phase)
        assertEquals(profile, app.activeProfile?.id)
        val sync = app.sync!!
        sync.engine.catchUp()
        assertFalse("$set: the snapshot was adopted", sync.replica.isEmpty)

        val home = HomeModel(app.signedIn(), sync.replica, profile)
        assertTrue("$set: Home's answer shows", home.load())
        assertTrue("$set: Home has rows", home.rows.isNotEmpty())
        val movies =
            CatalogModel(
                    app.signedIn(),
                    sync.replica,
                    ActionQueue(sync.replica, app.signedIn(), debounce = { awaitCancellation() }),
                    profile,
                )
                .also { it.load() }
                .catalog
                .grid(ItemKind.movie)
        assertNotEquals("$set: the replica browses", emptyList<Any>(), movies)
        app.sync!!.end(wipe = false)

        // The next launch's check of the replica keeps it.
        val again = AppModel(store, "Pixel 9", server.http, replicaDirectory = fixture.directory)
        again.restore()
        assertEquals(Phase.Browsing, again.phase)
        assertFalse("$set: the replica was not dropped", again.sync!!.outdated)
        assertFalse(again.sync!!.replica.isEmpty)
        assertEquals("$set: nothing went unread", emptyList<Any>(), errors.recent)
    }

    companion object {
        private const val BASE = "http://192.168.1.20:8477"

        /**
         * The oldest supported server's set is named for it, so a floor that rises needs its set.
         */
        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun sets() = listOf(ActionQueue.REPLAY_VERSION, "current", "future")

        /** The recorded operations this build makes. */
        val USED =
            setOf(
                "getHealth",
                "getMe",
                "setProfilePreferences",
                "getHome",
                "listLibraries",
                "getItem",
                "startPlayback",
                "getSyncChanges",
            )

        /** The recorded operations this build never makes; their answers are not read. */
        val UNUSED =
            setOf(
                "getSettings",
                "listProfiles",
                "listItems",
                "getShowProgress",
                "listWatchStates",
                "search",
                "listDevices",
            )
    }
}

package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.LibraryKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySectionsTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()
    private val store = MemoryCredentialStore()

    @After fun tearDown() = runBlocking { fixture.remove() }

    /** A launch over a replica holding a library of each of [kinds], none without a snapshot. */
    private suspend fun signedIn(
        vararg kinds: String,
        at: String = "http://192.168.1.20:8477",
        app: AppModel =
            AppModel(store, "Pixel 9", server.http, replicaDirectory = fixture.directory),
    ): AppModel {
        if (kinds.isNotEmpty())
            fixture.v1 { db -> kinds.forEachIndexed { i, kind -> db.library(i + 1, kind) } }.close()
        store.server = at
        store.token = "t1"
        server.on("GET /me", body = Json.uuidMe())
        server.error("GET /sync/changes", 500, "internal")
        app.restore()
        return app
    }

    private suspend fun AppModel.addLibrary(id: Int, kind: String) =
        sync!!.replica.write { db ->
            db.library(id, kind)
            Replica.Written(Unit, Replica.Changed.Rows(mapOf("library" to setOf(listOf(uid(id))))))
        }

    @Test
    fun everyLibraryKindTheServerHasHasOneSection() {
        assertEquals(
            LibraryKind.entries.filter { it != LibraryKind.unknown_default_open_api },
            LibrarySection.entries.map { it.kind },
        )
    }

    @Test
    fun aKindWithNoLibraryHidesItsSection() {
        assertEquals(
            setOf(LibrarySection.movies, LibrarySection.tv, LibrarySection.youtube),
            LibrarySection.visible(listOf(LibraryKind.movies, LibraryKind.tv, LibraryKind.youtube)),
        )
        assertEquals(
            setOf(LibrarySection.music),
            LibrarySection.visible(listOf(LibraryKind.music, LibraryKind.music)),
        )
        assertEquals(emptySet<LibrarySection>(), LibrarySection.visible(emptyList()))
    }

    @Test
    fun nothingKnownYetShowsEverySection() {
        assertEquals(LibrarySection.entries.toSet(), LibrarySection.visible(null))
    }

    @Test
    fun aDestinationThatDisappearsFallsBackToHome() {
        val visible = setOf(LibrarySection.movies)
        assertEquals(LibrarySection.movies, LibrarySection.stay(LibrarySection.movies, visible))
        assertNull(LibrarySection.stay(LibrarySection.music, visible))
        assertNull(LibrarySection.stay(null, visible))
    }

    @Test
    fun aServerWithoutMusicHidesItAndTheAnswerIsRememberedForTheNextLaunch() = runBlocking {
        val app = signedIn("movies", "tv", "youtube")
        assertEquals(LibrarySection.entries.toSet(), app.librarySections)
        app.loadLibrarySections()
        val expected = setOf(LibrarySection.movies, LibrarySection.tv, LibrarySection.youtube)
        assertEquals(expected, app.librarySections)
        assertEquals(
            "no request for it",
            emptyList<String>(),
            server.calls.map { it.route }.filter { "libraries" in it },
        )

        val launched = signedIn(app = AppModel(store, "Pixel 9", server.http))
        assertEquals(expected, launched.librarySections)
    }

    @Test
    fun aReplicaWithNoSnapshotKeepsTheLastKnownSet() = runBlocking {
        store.setLibraryKinds("http://192.168.1.20:8477", setOf(LibraryKind.music))
        val app = signedIn()
        app.loadLibrarySections()
        assertEquals(setOf(LibrarySection.music), app.librarySections)
    }

    @Test
    fun eachServerRemembersItsOwnAnswer() = runBlocking {
        signedIn("music").loadLibrarySections()
        val other =
            signedIn(at = "http://192.168.1.30:8477", app = AppModel(store, "Pixel 9", server.http))
        assertEquals(LibrarySection.entries.toSet(), other.librarySections)
    }

    @Test
    fun aLibraryMadeOrRemovedReachesTheSectionsThroughSync() = runBlocking {
        val app = signedIn("movies")
        app.loadLibrarySections()
        val following = launch(Dispatchers.Default) { app.followLibrarySections() }
        try {
            delay(100)
            app.addLibrary(2, "music")
            until { app.librarySections == setOf(LibrarySection.movies, LibrarySection.music) }
            assertEquals(setOf(LibrarySection.movies, LibrarySection.music), app.librarySections)
            app.sync!!.replica.write { db ->
                db.execute("DELETE FROM library WHERE kind = 'movies'")
                Replica.Written(
                    Unit,
                    Replica.Changed.Rows(mapOf("library" to setOf(listOf(uid(1))))),
                )
            }
            until { app.librarySections == setOf(LibrarySection.music) }
            assertEquals(setOf(LibrarySection.music), app.librarySections)
        } finally {
            following.cancel()
        }
    }

    @Test
    fun aPullReadsTheSectionsAndReturnsOnceTheyAreApplied() = runBlocking {
        val app = signedIn("movies")
        app.loadLibrarySections()
        app.addLibrary(2, "music")
        var read = false
        app.refresh { read = true }
        assertTrue(read)
        assertEquals(setOf(LibrarySection.movies, LibrarySection.music), app.librarySections)
    }

    private suspend fun until(done: () -> Boolean) {
        repeat(400) {
            if (done()) return
            delay(5)
        }
    }
}

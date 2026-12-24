package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.ItemKind
import java.time.LocalDate
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Server 0.58.0's snapshot ships item_shown, item_genre_shown, credit_shown and item_keyword_shown,
 * and none of the shown tables a later server stores what each item shows in. Every screen reads
 * the same rows from it as from the current server's snapshot holding the same rows.
 */
class OlderSnapshotTest {
    private val current = ReplicaFixture()
    private val older = ReplicaFixture()
    private val server = FakeServer()

    @After
    fun tearDown() = runBlocking {
        current.remove()
        older.remove()
    }

    /**
     * Over the server's sample: titles, overviews and runtimes shown, a TMDB match with art,
     * genres, a credit, a keyword, and Ada's watch states in progress and watched.
     */
    private fun rows(db: SQLiteConnection) {
        db.execute(
            "UPDATE item_metadata SET title = 'Shown ' || (SELECT i.parsed_title FROM item i " +
                "WHERE i.id = item_id), overview = 'About it', runtime_minutes = 100 " +
                "WHERE source = 'local'",
        )
        db.art(3, "p3", "b3")
        db.execute(
            "UPDATE item_metadata SET title = 'Matched', overview = 'From TMDB', " +
                "runtime_minutes = 120 WHERE item_id = ? AND source = 'remote'",
            idBytes(3),
        )
        db.execute("INSERT INTO genre(id, name) VALUES (?, 'Rock')", idBytes(2))
        db.execute(
            "INSERT INTO item_genre(item_id, genre_id, source) VALUES (?, ?, 'local')",
            idBytes(0x1f),
            idBytes(2),
        )
        db.execute(
            "INSERT INTO item_genre(item_id, genre_id, source) VALUES (?, ?, 'local')",
            idBytes(0x0e),
            idBytes(1),
        )
        db.credit(2, item = 0x0e, person = 1, kind = "crew", job = "Director")
        db.execute("INSERT INTO item_keyword(item_id, keyword_id) VALUES (?, 900)", idBytes(2))
        db.watch(2, profile = ADA, position = 1_800_000, played = "2026-02-01T00:00:00Z")
        db.watch(3, profile = ADA, watched = true, played = "2026-02-02T00:00:00Z")
        db.watch(0x0c, profile = ADA, watched = true, played = "2026-02-03T00:00:00Z")
        db.watch(0x33, profile = ADA, position = 2_000, played = "2026-02-04T00:00:00Z")
    }

    private var replicas: List<Replica>? = null

    /** The current server's replica, then server 0.58.0's, each holding the sample and [rows]. */
    private suspend fun both(): List<Replica> =
        replicas
            ?: listOf(
                    current.v1(sample = true, rows = ::rows),
                    older.v1(sample = true, schema = ReplicaFixture.SCHEMA_0_58, rows = ::rows),
                )
                .also { replicas = it }

    /** What [read] answers of each replica of [both], which is the same and not nothing. */
    private suspend fun <T> same(what: String, read: suspend (Replica) -> T) {
        val (answer, older) = both().map { read(it) }
        assertEquals(what, answer, older)
        assertNotEquals("$what answers something", nothing(answer), true)
    }

    private fun nothing(answer: Any?): Boolean =
        when (answer) {
            null -> true
            is Collection<*> -> answer.isEmpty() || answer.all(::nothing)
            is Map<*, *> -> answer.isEmpty()
            is Pair<*, *> -> nothing(answer.first) && nothing(answer.second)
            else -> false
        }

    private fun queue(replica: Replica) =
        ActionQueue(replica, server.api(), debounce = { awaitCancellation() })

    private suspend fun catalog(replica: Replica, profile: Int = ADA) =
        CatalogModel(server.api(), replica, queue(replica), uid(profile)).also { it.load() }

    @Test
    fun aReplicaOfServer058IsKeptAtLaunch() = runBlocking {
        both().forEach { it.close() }
        for (fixture in listOf(current, older)) {
            val replica = fixture.open()
            assertFalse(fixture.current(), replica.dropOutdated())
            assertFalse(replica.isEmpty)
        }
    }

    @Test
    fun theServersOwnSnapshotOf058IsAdoptedAndKept() = runBlocking {
        val replica = older.open()
        replica.adopt(older.served(ReplicaFixture.SCHEMA_0_58), ReplicaSearch::build)
        replica.close()
        val reopened = older.open()
        assertFalse(reopened.dropOutdated())
        val movies = catalog(reopened, profile = 0x65).catalog.grid(ItemKind.movie)
        assertEquals(9, movies.size)
    }

    @Test
    fun moviesAndTvListAsOnTheCurrentServer() = runBlocking {
        for (profile in listOf(ADA, CY)) {
            same("movies and shows to $profile") { replica ->
                val catalog = catalog(replica, profile).catalog
                listOf(ItemKind.movie, ItemKind.show).map { kind ->
                    catalog.grid(kind).map { item ->
                        listOf(
                            item,
                            catalog.step(item),
                            catalog.children(item.id),
                            catalog.watchState(item.id),
                        )
                    } + catalog.genres(kind)
                }
            }
        }
    }

    @Test
    fun detailsAndSearchReadAsOnTheCurrentServer() = runBlocking {
        val ids = listOf(1, 2, 3, 0x0e, 0x0c).map(::uid)
        same("credits") { replica -> ids.map { catalog(replica).credits(it) } }
        same("related") { replica -> ids.map { catalog(replica).related(it) } }
        same("editions") { replica -> ids.map { catalog(replica).editions(it) } }
        same("media") { replica ->
            ids.map { id ->
                catalog(replica).media(id)?.let {
                    listOf(it.id, it.video, it.audio, it.subtitles, it.chapterCount, it.fileLine)
                }
            }
        }
        same("libraries") { replica -> catalog(replica).libraries() }
        for (query in listOf("Shown", "Matched", "Pat", "Mo")) {
            same("search for $query") { replica -> catalog(replica).search(query) }
        }
    }

    @Test
    fun musicListsAsOnTheCurrentServer() = runBlocking {
        same("music") { replica ->
            val music = MusicModel(server.api(), replica, uid(ADA))
            music.loadAlbums()
            music.loadArtists()
            music.loadSongs()
            listOf(
                music.albums,
                music.artists,
                music.songs,
                music.genres(),
                music.album(uid(0x1f)),
                music.album(uid(0x23)),
            )
        }
    }

    @Test
    fun youTubeListsAsOnTheCurrentServer() = runBlocking {
        same("YouTube") { replica ->
            val youTube = YouTubeModel(server.api(), replica, queue(replica), uid(ADA))
            youTube.loadChannels()
            listOf(
                youTube.channels,
                youTube.steps.toList(),
                VideoSort.entries.map { youTube.videos(it) },
                youTube.channel(uid(0x32)),
                youTube.video(uid(0x33)),
                youTube.search("Video"),
            )
        }
    }

    @Test
    fun collectionsAndPlaylistsListAsOnTheCurrentServer() = runBlocking {
        same("collections") { replica ->
            val collections = CollectionsModel(replica, uid(ADA))
            collections.load()
            listOf(
                collections.collections,
                collections.movies(uid(0x191)),
                collections.ofMovie(uid(1)),
            )
        }
        same("playlists") { replica ->
            val playlists = PlaylistsModel(server.api(), replica, queue(replica), uid(ADA))
            playlists.load()
            listOf(playlists.playlists) +
                playlists.playlists.map { playlists.entries(it.id) to playlists.playOrder(it.id) }
        }
    }

    @Test
    fun downloadsExpandAsOnTheCurrentServer() = runBlocking {
        val targets =
            listOf(
                DownloadTarget(itemId = uid(3)),
                DownloadTarget(itemId = uid(0x0a)),
                DownloadTarget(itemId = uid(0x1f)),
                DownloadTarget(itemId = uid(0x32)),
                DownloadTarget(collectionId = uid(0x191)),
                DownloadTarget(playlistId = uid(0x1f5)),
            )
        same("downloads") { replica ->
            targets.map { target ->
                runCatching { replica.read { DownloadRows.expand(it, uid(ADA), target) } }
                    .getOrElse { it.toString() }
            }
        }
    }

    @Test
    fun homeAndItsOccasionsReadAsOnTheCurrentServer() = runBlocking {
        val day = LocalDate.of(2026, 1, 2)
        same("Home") { replica ->
            replica.read { db ->
                val active = OccasionsModel.active(day, uid(ADA), db)
                listOf(
                    HomeRows.read(db, uid(ADA)),
                    OccasionsModel.shelves(active, day, uid(ADA), db).map {
                        it.occasion to it.items
                    },
                )
            }
        }
        same("an occasion's own screen") { replica ->
            OccasionsModel(replica, uid(ADA)) { day }.members(uid(0x12d))
        }
    }

    private companion object {
        /** The sample's adult, Ada, and its kid of PG and TV-Y7, Cy. */
        const val ADA = 0x65
        const val CY = 0x67
    }
}

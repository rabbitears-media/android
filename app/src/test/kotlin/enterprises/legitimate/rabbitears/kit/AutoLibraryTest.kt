package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.LibraryKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android Auto's tree over Avery's replica, as CarPlay's lists: Road trip (3) is Avery's music
 * playlist holding In Rainbows (50), Movie night (4) is movies, Robin's Elsewhere (5) reaches
 * nobody here; Kitchen Radio (8) plays Paper Lanterns at 15:12 and Sunday Vinyl (9) nothing.
 */
class AutoLibraryTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()
    private val scope = CoroutineScope(Job())
    private val watching = CoroutineScope(Job() + Dispatchers.Unconfined)
    private lateinit var replica: Replica

    @After
    fun tearDown() = runBlocking {
        scope.cancel()
        watching.cancel()
        fixture.remove()
    }

    private suspend fun library(profile: Int = 1, rows: (SQLiteConnection) -> Unit = {}) =
        fixture
            .v1 { db ->
                db.account(1, "Avery")
                db.account(2, "Robin")
                db.account(3, "Sam", kind = "kid")
                db.library(3, "music")
                db.artist(40, "Radiohead")
                db.album(50, "In Rainbows", artist = 40)
                db.song(9, "Reckoner", album = 50, track = 7)
                db.song(10, "Nude", album = 50, track = 3)
                db.album(60, "Punisher", artist = 40)
                db.song(30, "Paper Lanterns", album = 60)
                db.playlist(3, "Road trip", kind = "music")
                db.entry(1, playlist = 3, item = 50, rank = "a0")
                db.playlist(4, "Movie night")
                db.playlist(5, "Elsewhere", owner = 2, kind = "music")
                db.entry(2, playlist = 5, item = 9, rank = "a0")
                db.station(8, "Kitchen Radio", kind = "music", timing = "continuous")
                db.program(
                    30,
                    station = 8,
                    item = 30,
                    edition = 30,
                    starts = "2026-11-15T15:10:00Z",
                    ends = "2026-11-15T15:14:00Z",
                )
                db.station(9, "Sunday Vinyl", kind = "music", timing = "continuous")
                rows(db)
            }
            .let {
                replica = it
                AutoLibrary(it, uid(profile), stationsModel(it, profile, server), watching)
            }

    private fun SQLiteConnection.playlistPlayed(id: Int, at: String) =
        execute("UPDATE playlist SET last_played_at = ? WHERE id = ?", ms(at), idBytes(id))

    @Test
    fun theRootOpensFourFolders() = runBlocking {
        val root = library().children(AutoLibrary.ROOT)
        assertEquals(
            listOf("Recently played", "Playlists", "Albums", "Stations"),
            root.map { it.title },
        )
        assertFalse(root.any { it.playable })
    }

    @Test
    fun recentlyPlayedIsAlbumsAndPlaylistsNewestFirstAndEachPlays() = runBlocking {
        val recent = library { db ->
            db.watch(10, 1, played = "2026-05-02T00:00:00Z")
            db.playlistPlayed(3, "2026-05-01T00:00:00Z")
            db.playlistPlayed(5, "2026-05-03T00:00:00Z")
        }
            .children(AutoLibrary.RECENT)
        assertEquals(listOf("In Rainbows", "Road trip"), recent.map { it.title })
        assertEquals(listOf("Radiohead", "Playlist · 2 songs"), recent.map { it.subtitle })
        assertTrue(recent.all { it.playable })
    }

    @Test
    fun aKidsRecentlyPlayedIsAlbumsOnly() = runBlocking {
        val recent =
            library(profile = 3) { db ->
                    db.watch(10, 3, played = "2026-05-02T00:00:00Z")
                    db.execute(
                        "UPDATE playlist SET account_id = ?1, owner_id = ?1 WHERE id = ?2",
                        idBytes(3),
                        idBytes(3),
                    )
                    db.playlistPlayed(3, "2026-05-03T00:00:00Z")
                }
                .children(AutoLibrary.RECENT)
        assertEquals(listOf("In Rainbows"), recent.map { it.title })
    }

    @Test
    fun playlistsAreTheProfilesMusicPlaylistsWithSongCounts() = runBlocking {
        val playlists = library().children(AutoLibrary.PLAYLISTS)
        assertEquals(listOf("Road trip"), playlists.map { it.title })
        assertEquals(listOf("2 songs"), playlists.map { it.subtitle })
    }

    @Test
    fun albumsAreByTitleWithTheirArtist() = runBlocking {
        val albums = library().children(AutoLibrary.ALBUMS)
        assertEquals(listOf("In Rainbows", "Punisher"), albums.map { it.title })
        assertEquals(listOf("Radiohead", "Radiohead"), albums.map { it.subtitle })
    }

    @Test
    fun stationsAreTheMusicStationsOnTheAirFromTheReplica() = runBlocking {
        val stations = library().children(AutoLibrary.STATIONS)
        assertEquals(listOf("Kitchen Radio"), stations.map { it.title })
        assertEquals(listOf("On now: Paper Lanterns · Radiohead"), stations.map { it.subtitle })
        assertTrue(stations.single().playable)
        assertTrue(server.calls.isEmpty())
    }

    @Test
    fun stationsThatCannotBeReadAreAnErrorNotAnEmptyFolder() = runBlocking {
        val library = library { it.execute("DROP TABLE station_day") }
        assertTrue(runCatching { library.children(AutoLibrary.STATIONS) }.isFailure)
    }

    @Test
    fun playingAnAlbumOrPlaylistQueuesItsSongsAndAPlaylistSendsItsId() = runBlocking {
        val library = library()
        val player =
            MusicPlayer(
                server.api(),
                uid(1),
                MusicPlayerTest.Output(),
                PlayerModelTest.Capabilities(
                    DeviceFacts(
                        emptyList(),
                        ScreenFacts(2400, 1080, 60.0),
                        emptyList(),
                        PathFacts(),
                    ),
                ),
                scope,
            )
        server.on("POST /playback/sessions", 201, MusicJson.stream(7))
        server.on("DELETE /playback/sessions/7", 204)
        val album = library.children(AutoLibrary.ALBUMS).first()
        val playlist = library.children(AutoLibrary.PLAYLISTS).single()

        assertTrue(library.play(album.id, player))
        assertEquals(listOf("Nude", "Reckoner"), player.queue.entries.map { it.song.title })
        assertEquals("In Rainbows", player.queue.source)

        assertTrue(library.play(playlist.id, player))
        assertEquals(listOf("Nude", "Reckoner"), player.queue.entries.map { it.song.title })
        assertEquals("Road trip", player.queue.source)
        assertEquals(uid(3), player.queue.playlistId)

        assertFalse(library.play("album:${uid(99)}", player))
        assertFalse(library.play(AutoLibrary.ALBUMS, player))
    }

    @Test
    fun withNothingToBrowseTheCarSaysWhatToDoOnThePhone() {
        val said = AppModel.Phase.entries.associateWith { AutoLibrary.unavailable(it) }
        assertEquals("Sign in to Rabbit Ears on your phone.", said[AppModel.Phase.SignedOut])
        assertEquals(
            "Sign in to Rabbit Ears on your phone.",
            said[AppModel.Phase.ChoosingHousehold],
        )
        assertEquals(
            "Choose who’s watching in Rabbit Ears on your phone.",
            said[AppModel.Phase.ChoosingProfile],
        )
        assertEquals("Rabbit Ears can’t reach your server.", said[AppModel.Phase.Unreachable])
        assertEquals(
            "This server needs an update. media.example.com runs Rabbit Ears 0.59.1. This app " +
                "needs ${ActionQueue.REPLAY_VERSION} or later.",
            AutoLibrary.unavailable(
                AppModel.Phase.Mismatched,
                VersionMismatch.ServerBehind("media.example.com", "0.59.1"),
            ),
        )
        assertEquals(
            "Open Rabbit Ears on your phone to load your library.",
            said[AppModel.Phase.Starting],
        )
        assertEquals(
            "Open Rabbit Ears on your phone to load your library.",
            said[AppModel.Phase.Browsing],
        )
    }

    private suspend fun write(sql: String, changed: Replica.Changed, vararg args: Any?) =
        replica.write {
            it.execute(sql, *args)
            Replica.Written(Unit, changed)
        }

    private fun changed(table: String, id: Int) =
        Replica.Changed.Rows(mapOf(table to setOf(listOf<Any>(uid(id)))))

    @Test
    fun theAlbumsAreReadAgainOnlyAfterTheLibraryChanges() = runBlocking {
        val library = library()
        assertEquals(
            listOf("In Rainbows", "Punisher"),
            library.children(AutoLibrary.ALBUMS).map { it.title },
        )

        write(
            "UPDATE item SET parsed_title = 'Zed' WHERE id = ?",
            Replica.Changed.NONE,
            idBytes(50),
        )
        assertEquals(
            "nothing told it",
            listOf("In Rainbows", "Punisher"),
            library.children(AutoLibrary.ALBUMS).map { it.title },
        )

        write("UPDATE item SET parsed_title = 'Zed' WHERE id = ?", changed("item", 50), idBytes(50))
        assertEquals(
            listOf("Punisher", "Zed"),
            library.children(AutoLibrary.ALBUMS).map { it.title },
        )
    }

    @Test
    fun thePlaylistsAreReadAgainOnlyAfterThePlaylistsChange() = runBlocking {
        val library = library()
        assertEquals(listOf("Road trip"), library.children(AutoLibrary.PLAYLISTS).map { it.title })

        write("UPDATE playlist SET name = 'Zed' WHERE id = ?", Replica.Changed.NONE, idBytes(3))
        assertEquals(listOf("Road trip"), library.children(AutoLibrary.PLAYLISTS).map { it.title })

        write("UPDATE playlist SET name = 'Zed' WHERE id = ?", changed("playlist", 3), idBytes(3))
        assertEquals(listOf("Zed"), library.children(AutoLibrary.PLAYLISTS).map { it.title })
    }

    @Test
    fun theAlbumsAreReadAgainWhenTheProfilesAccountChanges() = runBlocking {
        val library = library { db ->
            db.execute("UPDATE item SET audience = 'kids' WHERE id = ?", idBytes(40))
        }
        assertEquals(
            listOf("In Rainbows", "Punisher"),
            library.children(AutoLibrary.ALBUMS).map { it.title },
        )

        write(
            "UPDATE account SET hide_kids_content = 1 WHERE id = ?",
            changed("account", 1),
            idBytes(1),
        )
        assertEquals(emptyList<String>(), library.children(AutoLibrary.ALBUMS).map { it.title })
    }

    @Test
    fun aClosedLibraryStopsFollowingTheReplica() = runBlocking {
        val library = library()
        library.children(AutoLibrary.ALBUMS)
        library.close()

        write("UPDATE item SET parsed_title = 'Zed' WHERE id = ?", changed("item", 50), idBytes(50))

        assertEquals(
            listOf("In Rainbows", "Punisher"),
            library.children(AutoLibrary.ALBUMS).map { it.title },
        )
    }

    @Test
    fun theLeanListsHoldWhatTheFullOnesDoForEveryProfile() = runBlocking {
        library()
        for (profile in 1..3) {
            replica.profile = uid(profile)
            replica.read { db ->
                val me = ReplicaRows.id(uid(profile))
                assertEquals(
                    "playlists of $profile",
                    PlaylistRows.playlists(db, me)
                        .filter { it.kind == LibraryKind.music }
                        .map { PlaylistRows.Line(it.id, it.name, it.itemCount) },
                    PlaylistRows.musicLines(db, me),
                )
                assertEquals(
                    "albums of $profile",
                    MusicRows.albums(
                            db,
                            uid(profile),
                            MusicRows.Filter(limit = MusicRows.Filter.ALL),
                        )
                        .first
                        .map { MusicRows.AlbumLine(it.id, it.title, it.artistName) },
                    MusicRows.albumLines(db, uid(profile)),
                )
            }
        }
    }
}

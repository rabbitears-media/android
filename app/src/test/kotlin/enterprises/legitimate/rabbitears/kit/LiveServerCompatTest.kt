package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.ProfilePreferences
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * A real server of any release, older than this build or not, at RE_COMPAT_SERVER_URL, signed in to
 * as RE_COMPAT_USER with RE_COMPAT_PASSWORD; skipped unless all three are set. Its first snapshot
 * fills the replica, and TV, Movies, Music and YouTube list from it. Never point it at a server
 * whose library matters: it changes a profile's watch state, favorites and autoplay, and puts them
 * back.
 */
class LiveServerCompatTest {
    private val base = System.getenv("RE_COMPAT_SERVER_URL")
    private val user = System.getenv("RE_COMPAT_USER")
    private val password = System.getenv("RE_COMPAT_PASSWORD")

    @Test
    fun everyLibraryListsFromTheServersFirstSnapshot() = runBlocking {
        assumeTrue("needs RE_COMPAT_SERVER_URL, _USER and _PASSWORD", base != null)
        val directory = Files.createTempDirectory("compat-replica").toFile()
        try {
            val app =
                AppModel(MemoryCredentialStore(), "compat check", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, user!!, password!!)
            val session = app.sync!!
            // A device at Who's watching is locked, and the server syncs none.
            app.choose(app.profiles.first { it.id == app.me!!.account.id })
            runCatching { session.engine.catchUp() }
            session.engine.catchUp()
            val profile = app.me!!.account.id
            val api = app.api!!

            assertFalse("unsupported", session.engine.unsupported)
            assertFalse("the snapshot is in", session.replica.isEmpty)
            assertFalse("kept at the next launch", session.replica.dropOutdated())

            val catalog = CatalogModel(api, session.replica, session.queue, profile)
            catalog.load()
            assertNull(catalog.error)
            assertTrue("movies", catalog.catalog.grid(ItemKind.movie).isNotEmpty())
            assertTrue("TV", catalog.catalog.grid(ItemKind.show).isNotEmpty())

            val music = MusicModel(api, session.replica, profile)
            music.loadAlbums()
            music.loadArtists()
            music.loadSongs()
            assertNull(music.error)
            assertTrue("albums", music.albums.orEmpty().isNotEmpty())
            assertTrue("artists", music.artists.orEmpty().isNotEmpty())
            assertTrue("songs", music.songs.orEmpty().isNotEmpty())

            val youTube = YouTubeModel(api, session.replica, session.queue, profile)
            youTube.loadChannels()
            assertNull(youTube.error)
            assertTrue("channels", youTube.channels.orEmpty().isNotEmpty())
            assertTrue("videos", youTube.videos(VideoSort.Newest)!!.videos.isNotEmpty())
            assertNull(youTube.error)

            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * A watched mark, a favorite and a profile preference, each queued and flushed, are accepted:
     * the queue empties and the server holds the change. After them a favorite made on the server
     * reaches the replica. Everything changed is put back through the API at the end.
     */
    @Test
    fun queuedWritesReachTheServerAndItsChangesStillArrive() = runBlocking {
        assumeTrue("needs RE_COMPAT_SERVER_URL, _USER and _PASSWORD", base != null)
        val directory = Files.createTempDirectory("compat-replica").toFile()
        try {
            val app =
                AppModel(MemoryCredentialStore(), "compat write", replicaDirectory = directory)
            app.connectUnencrypted(app.check(base!!))
            app.signIn(base, user!!, password!!)
            val session = app.sync!!
            app.choose(app.profiles.first { it.id == app.me!!.account.id })
            runCatching { session.engine.catchUp() }
            session.engine.catchUp()
            val profile = app.me!!.account.id
            val api = app.api!!
            val queue = session.queue
            val catalog = CatalogModel(api, session.replica, queue, profile)
            catalog.load()
            val movies = catalog.catalog.grid(ItemKind.movie)
            val movie = movies.first { !catalog.catalog.isWatched(it.id) }
            val other = movies.first { it.id != movie.id }
            val autoplay = api.call { profiles.getProfile(profile) }.autoplay!!

            suspend fun accepted(step: String) {
                val flushed = queue.flush()
                val queued =
                    session.replica.read { db ->
                        db.rows("SELECT operation_id FROM queue.action") { it.getText(0) }
                    }
                println(
                    "LIVE $step: flush=$flushed queued=$queued notice=${app.live.notice} " +
                        "unsupported=${session.engine.unsupported}",
                )
                assertEquals(step, ActionQueue.Flush.Done, flushed)
                assertEquals(step, emptyList<String>(), queued)
                assertNull(step, app.live.notice)
            }
            suspend fun favorite(id: String) = runCatching {
                api.call { profiles.getFavorite(profile, id) }
            }
                .isSuccess
            suspend fun starred(id: String) =
                session.replica
                    .read { db ->
                        db.rows(
                            "SELECT 1 FROM favorite WHERE account_id = ? AND item_id = ?",
                            ReplicaRows.id(profile),
                            ReplicaRows.id(id),
                        ) {
                            it.getLong(0)
                        }
                    }
                    .isNotEmpty()

            try {
                catalog.setWatched(true, movie)
                accepted("watched ${Catalog.title(movie)}")
                assertEquals(true, api.call { profiles.getWatchState(profile, movie.id) }.watched)

                assertFalse(favorite(movie.id))
                queue.putFavorite(movie.id, profile)
                accepted("favorite ${Catalog.title(movie)}")
                assertTrue("the server holds the favorite", favorite(movie.id))

                queue.setProfilePreferences(ProfilePreferences(autoplay = !autoplay), profile)
                accepted("autoplay ${!autoplay}")
                assertEquals(!autoplay, api.call { profiles.getProfile(profile) }.autoplay)

                assertFalse(starred(other.id))
                api.call { profiles.putFavorite(profile, other.id) }
                session.engine.catchUp()
                println(
                    "LIVE server favorite ${Catalog.title(other)}: replica=${starred(other.id)}",
                )
                assertTrue("a favorite made on the server reaches the replica", starred(other.id))
                assertFalse("unsupported", session.engine.unsupported)
            } finally {
                api.call {
                    profiles.deleteWatchState(profile, movie.id)
                    profiles.deleteFavorite(profile, movie.id)
                    profiles.deleteFavorite(profile, other.id)
                    profiles.setProfilePreferences(profile, ProfilePreferences(autoplay = autoplay))
                }
            }
            session.engine.catchUp()
            assertFalse("put back", starred(other.id) || favorite(movie.id) || favorite(other.id))
            assertEquals(autoplay, api.call { profiles.getProfile(profile) }.autoplay)
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }
}

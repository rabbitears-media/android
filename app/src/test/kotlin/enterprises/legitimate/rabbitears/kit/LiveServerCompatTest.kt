package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.ItemKind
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
 * whose library matters: it marks a movie watched, and back.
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
            assertTrue("videos", youTube.videos(VideoSort.Newest).isNotEmpty())
            assertNull(youTube.error)

            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }

    /**
     * Marks an unwatched movie watched and flushes, printing what the queue answers, what is left
     * queued, the notice shown and what the server holds; then marks it unwatched again.
     */
    @Test
    fun aQueuedWriteReachesTheServerOrWaits() = runBlocking {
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
            val catalog = CatalogModel(api, session.replica, session.queue, profile)
            catalog.load()
            val movie =
                catalog.catalog.grid(ItemKind.movie).first { !catalog.catalog.isWatched(it.id) }

            suspend fun report(step: String) {
                val flushed = session.queue.flush()
                val queued =
                    session.replica.read { db ->
                        db.rows("SELECT operation_id FROM queue.action") { it.getText(0) }
                    }
                // A title with no watch state is a 404 before server 0.59.0.
                val held = runCatching {
                    api.call { profiles.getWatchState(profile, movie.id) }.watched
                }
                    .getOrElse { "unread (${ApiError.from(it)?.status})" }
                catalog.load()
                println(
                    "LIVE $step ${Catalog.title(movie)}: flush=$flushed queued=$queued " +
                        "server.watched=$held local.watched=" +
                        "${catalog.catalog.isWatched(movie.id)} error=${catalog.error} " +
                        "notice=${app.live.notice} unsupported=${session.engine.unsupported}",
                )
            }
            catalog.setWatched(true, movie)
            report("marked")
            val caught = runCatching { session.engine.catchUp() }.exceptionOrNull()
            report("after a catch-up that threw $caught")
            catalog.setWatched(false, movie)
            report("unmarked")
            assertEquals(movie.id, catalog.catalog.item(movie.id)?.id)
            app.signOut()
        } finally {
            directory.deleteRecursively()
        }
    }
}

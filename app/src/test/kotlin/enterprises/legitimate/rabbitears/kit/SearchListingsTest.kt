package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** Music and YouTube search reads their listings through the full-text index and its limit. */
class SearchListingsTest {
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    private suspend fun replica(): Replica = fixture.v1 { db ->
        db.account(1, "Avery")
        db.library(3, "music")
        db.library(4, "youtube")
        db.artist(40, "Sand Dune")
        db.album(41, "Dunes", artist = 40)
        db.song(42, "Dune Song", album = 41, track = 1)
        db.song(43, "Sandune", album = 41, track = 2)
        db.song(44, "Other \"Dune\"", album = 41, track = 3)
        db.song(45, "Nothing", album = 41, track = 4)
        for (n in 1..4) {
            db.channel(50 + n, "Dune ${'a' + n}")
            db.video(60 + n, "Clip $n", channel = 50 + n)
        }
        db.channel(55, "Aardvark")
        db.video(65, "Clip 5", channel = 55)
    }

    private suspend fun <T> Replica.rows(body: (androidx.sqlite.SQLiteConnection, String) -> T): T {
        profile = uid(1)
        return read { body(it, uid(1)) }
    }

    @Test
    fun aListingNarrowedByTheIndexFindsWhatTheSubstringTestDoes() = runBlocking {
        val replica = replica()
        for ((query, expected) in
            mapOf(
                "dune" to ids(42, 44, 43),
                "DUNE" to ids(42, 44, 43),
                "du" to ids(42, 44, 43),
                "ne\"" to ids(44),
                "zzz" to emptyList(),
            )) {
            assertEquals(
                query,
                expected.sorted(),
                replica
                    .rows { db, me ->
                        MusicRows.songs(db, me, MusicRows.Filter(query = query)).first
                    }
                    .map { it.id }
                    .sorted(),
            )
        }
    }

    @Test
    fun aLimitKeepsTheFirstChannelsOfTheBestOrder() = runBlocking {
        val replica = replica()
        val all = replica.rows { db, me ->
            YouTubeRows.channels(db, me, best = true, query = "dune")
        }
        val two = replica.rows { db, me ->
            YouTubeRows.channels(db, me, best = true, query = "dune", limit = 2)
        }

        assertEquals(4, all.size)
        assertEquals(all.take(2), two)
    }

    @Test
    fun aLimitNeedsTheBestOrder() = runBlocking {
        val replica = replica()
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { replica.rows { db, me -> YouTubeRows.channels(db, me, limit = 2) } }
        }
        Unit
    }

    private fun ids(vararg n: Int) = n.map(::uid)
}

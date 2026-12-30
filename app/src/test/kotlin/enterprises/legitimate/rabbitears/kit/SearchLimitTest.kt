package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import java.util.concurrent.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Search asks the replica for a profile's first matches of each kind, and finds the same rows the
 * whole-library search then narrowed by the profile did, for every kind of profile.
 */
class SearchLimitTest {
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    private val profiles = listOf(1, 2, 3, 4)

    private suspend fun household(): Replica = fixture.v1 { db ->
        db.account(1, "Avery")
        db.account(2, "Robin", hidingKids = true)
        db.account(3, "Kit", kind = "kid", movies = "PG", tv = "TV-Y")
        db.account(4, "Ash", kind = "kid", filter = "allow_list")
        db.allow(21, profile = 4)
        db.allow(30, profile = 4)
        db.item(20, "movie", "Dune", rating = "PG-13")
        db.item(21, "movie", "Dune Kids", rating = "G")
        db.item(22, "movie", "Dune Two", rating = "R")
        db.item(23, "movie", "The Dune Years", rating = "PG")
        db.item(24, "movie", "Dune Three", rating = "PG")
        db.item(10, "show", "Dune Show", rating = "TV-MA")
        db.item(11, "season", "Season 1", parent = 10, season = 1)
        db.item(12, "episode", "Dune Pilot", parent = 11, season = 1, episode = 1)
        db.item(13, "episode", "Dune Finale", parent = 11, season = 1, episode = 2)
        db.item(30, "show", "Dune Bluey", rating = "TV-Y")
        db.item(31, "season", "Season 1", parent = 30, season = 1)
        db.item(32, "episode", "Dune Hotel", parent = 31, season = 1, episode = 1)
        for (episode in listOf(12, 13, 32)) db.execute(
            "UPDATE item_metadata SET title = (SELECT parsed_title FROM item WHERE id = ?1) " +
                "WHERE item_id = ?1",
            idBytes(episode),
        )
        db.person(5, "Denis Dune", tmdb = 99)
        db.person(6, "Dune Extra", tmdb = 98)
        db.person(7, "Dune Local")
        db.person(8, "Sandy Dune", tmdb = 97)
        db.credit(1, item = 20, person = 5, kind = "crew")
        db.credit(2, item = 30, person = 6, kind = "cast")
        db.credit(3, item = 21, person = 8, kind = "cast")
    }

    private fun SQLiteConnection.ids(sql: String, vararg args: Any?) =
        rows(sql, *args) { Uid.text(it.getBlob(0)) }

    private fun SQLiteConnection.kinds() =
        rows("SELECT id, kind FROM item") { Uid.text(it.getBlob(0)) to it.getText(1) }.toMap()

    @Test
    fun itemsAreTheBrowsedOnesOfThoseTheWholeLibrarySearchFound() = runBlocking {
        val replica = household()
        val queries = listOf("d", "du", "dune", "DUNE kid", "pilot", "zzz", "")
        val limits = listOf(1, 2, 30)
        var some = 0
        for (profile in profiles) {
            replica.profile = uid(profile)
            replica.read { db ->
                val me = idBytes(profile)
                val browsed = db.ids("SELECT i.id FROM item i WHERE i.id $BROWSED_BY", me).toSet()
                val kinds = db.kinds()
                for (query in queries) for (limit in limits) {
                    val old =
                        ReplicaSearch.items(query, db)
                            .filter { it in browsed }
                            .groupBy { kinds.getValue(it) }
                            .mapValues { it.value.take(limit) }
                    val new =
                        ReplicaSearch.items(query, db, me, limit).groupBy { kinds.getValue(it) }
                    assertEquals("$profile $query $limit", old, new)
                    some += new.values.sumOf { it.size }
                }
            }
        }
        assertTrue("the fixture finds rows", some > 0)
    }

    @Test
    fun aKidSearchesLessThanAnAdult() = runBlocking {
        val replica = household()
        val found = mutableMapOf<Int, List<String>>()
        for (profile in profiles) {
            replica.profile = uid(profile)
            replica.read { db ->
                found[profile] = ReplicaSearch.items("dune", db, idBytes(profile), 30)
            }
        }
        assertNotEquals(found.getValue(1), found.getValue(3))
        assertNotEquals(found.getValue(3), found.getValue(4))
    }

    @Test
    fun peopleAreThoseTheProfileMeetsOfThoseTheWholeLibrarySearchFound() = runBlocking {
        val replica = household()
        var some = 0
        for (profile in profiles) {
            replica.profile = uid(profile)
            replica.read { db ->
                val me = idBytes(profile)
                val met =
                    db.ids(
                            "SELECT p.id FROM person p JOIN profile_audience a " +
                                "ON a.account_id = ? WHERE ${CatalogModel.PEOPLE_SEEN}",
                            me,
                        )
                        .toSet()
                for (query in listOf("d", "dun", "dune", "an", "sandy", "zzz")) for (limit in
                    listOf(1, 2, 30)) {
                    val old = ReplicaSearch.people(query, db).filter { it in met }.take(limit)
                    val new = ReplicaSearch.people(query, db, me, limit)
                    assertEquals("$profile $query $limit", old, new)
                    some += new.size
                }
            }
        }
        assertTrue("the fixture finds rows", some > 0)
    }

    @Test
    fun eachKindKeepsItsOwnFirstMatches() = runBlocking {
        val replica = household()
        replica.profile = uid(1)
        val found = replica.read { ReplicaSearch.items("dune", it, idBytes(1), 2) }
        val kinds = replica.read { it.kinds() }
        assertEquals(
            mapOf("movie" to 2, "show" to 2, "episode" to 2),
            found.groupingBy { kinds.getValue(it) }.eachCount(),
        )
    }

    @Test
    fun searchStopsBetweenItsReadsWhenToldTo() = runBlocking {
        val replica = household()
        replica.profile = uid(1)
        var reads = 0
        assertThrows(CancellationException::class.java) {
            runBlocking {
                replica.read {
                    CatalogModel.search("dune", 5, uid(1), it) {
                        if (++reads == 2) throw CancellationException("superseded")
                    }
                }
            }
        }
        assertEquals(2, reads)
    }

    @Test
    fun searchCountsEachKindOnceAndOnlyWhatTheProfileBrowses() = runBlocking {
        val replica = household()
        replica.profile = uid(3)
        val found = replica.read { CatalogModel.search("dune", 1, uid(3), it) {} }
        assertEquals(listOf(uid(21)), found.movies.map { it.id })
        assertEquals(listOf(uid(30)), found.shows.map { it.id })
        assertEquals(listOf(uid(6)), found.people.map { it.id })
    }
}

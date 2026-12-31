package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * A collection's counts for a profile, decided by each movie's visibility, are what the
 * whole-library visibility list gave, to every kind of profile; a collection it lists is one it
 * sees.
 */
class CollectionVisibilityTest {
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    private val profiles = listOf(1, 2, 3, 4)

    private suspend fun household(): Replica = fixture.v1 { db ->
        db.account(1, "Avery")
        db.account(2, "Robin", hidingKids = true)
        db.account(3, "Kit", kind = "kid", movies = "PG", tv = "TV-Y")
        db.account(4, "Ash", kind = "kid", filter = "allow_list")
        db.allow(21, profile = 4)
        db.item(20, "movie", "Dune", rating = "PG-13")
        db.item(21, "movie", "Dune Kids", rating = "G")
        db.item(22, "movie", "Dune Two", rating = "R")
        db.item(23, "movie", "Dune Years", rating = "PG")
        db.collection(1, "Dune")
        for (movie in 20..23) db.collect(movie, 1)
        db.collection(2, "Adults")
        db.collect(20, 2)
        db.collect(22, 2)
        for (profile in profiles) {
            db.watch(21, profile, position = 500)
            db.watch(20, profile, watched = true)
            db.watch(23, profile, watched = true)
        }
    }

    private fun Map<String, Any?>.text() = mapValues {
        (it.value as? ByteArray)?.let(Uid::text) ?: it.value
    }

    private fun browsed(me: String) =
        "FROM collection_movie cm WHERE cm.collection_id = c.id " +
            "AND cm.item_id IN (SELECT item_id FROM profile_item WHERE account_id = $me)"

    private fun before(me: String) =
        "SELECT c.id, (SELECT COUNT(*) ${browsed(me)}) AS movie_count, " +
            "(SELECT COUNT(*) ${browsed(me)} AND NOT EXISTS (SELECT 1 FROM watch_state w " +
            "WHERE w.account_id = $me AND w.item_id = cm.item_id AND w.watched = 1)) AS unwatched_count, " +
            "EXISTS (SELECT 1 ${browsed(me)} AND EXISTS (SELECT 1 FROM watch_state w " +
            "WHERE w.account_id = $me AND w.item_id = cm.item_id AND w.position_ms > 0)) AS in_progress"

    @Test
    fun theCountsAreThoseOfTheMoviesTheProfileBrowses() = runBlocking {
        val replica = household()
        val counts = mutableMapOf<Int, List<Map<String, Any?>>>()
        for (profile in profiles) {
            replica.profile = uid(profile)
            replica.read { db ->
                val me = idBytes(profile)
                val old =
                    db.rows(
                        "${before("a.account_id")} FROM collection c " +
                            "JOIN profile_audience a ON a.account_id = ? ORDER BY c.id",
                        me,
                    ) {
                        it.row().text()
                    }
                val now =
                    CollectionRows.list(db, uid(profile))
                        .sortedBy { it.id }
                        .map {
                            mapOf(
                                "id" to it.id,
                                "movie_count" to it.movieCount.toLong(),
                                "unwatched_count" to it.unwatchedCount.toLong(),
                                "in_progress" to if (it.inProgress) 1L else 0L,
                            )
                        }
                val listed = now.map { it["id"] }
                assertEquals("profile $profile", old.filter { it["id"] in listed }, now)
                counts[profile] = now
            }
        }
        assertNotEquals("a kid browses fewer", counts.getValue(1), counts.getValue(3))
        assertNotEquals(counts.getValue(3), counts.getValue(4))
    }

    @Test
    fun theListsCountTheMoviesTheProfileBrowses() = runBlocking {
        val replica = household()
        for (profile in profiles) {
            replica.profile = uid(profile)
            replica.read { db ->
                val old =
                    db.rows(
                            "${before("?1")} FROM collection c ORDER BY c.id",
                            idBytes(profile),
                        ) {
                            it.row()
                        }
                        .associate {
                            Uid.text(it["id"] as ByteArray) to
                                (it["unwatched_count"] as Long).toInt()
                        }
                for (collection in CollectionRows.list(db, uid(profile))) assertEquals(
                    "profile $profile",
                    old.getValue(collection.id),
                    collection.unwatchedCount,
                )
            }
        }
    }
}

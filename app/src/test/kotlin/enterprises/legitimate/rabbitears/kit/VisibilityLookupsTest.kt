package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import java.time.LocalDate
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lookups that decide a few items' visibility one by one answer as the whole-library ones did,
 * to every kind of profile: an adult, one hiding kids' content, a kid on ratings and a kid on an
 * allow list.
 */
class VisibilityLookupsTest {
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    private val profiles = listOf(1, 2, 3, 4)

    private val items = listOf(1, 2, 10, 11, 12, 20, 30, 31, 32)

    private val PICNIC = idBytes(40)

    private suspend fun household(): Replica = fixture.v1 { db ->
        db.account(1, "Avery")
        db.account(2, "Robin", hidingKids = true)
        db.account(3, "Kit", kind = "kid", movies = "PG", tv = "TV-Y")
        db.account(4, "Ash", kind = "kid", filter = "allow_list")
        db.allow(20, profile = 4)
        db.allow(30, profile = 4)
        db.item(20, "movie", "Dune", rating = "PG-13")
        db.item(1, "movie", "Tots", rating = "G")
        db.item(2, "movie", "Paddington", rating = "PG")
        db.item(10, "show", "Severance", rating = "TV-MA")
        db.item(11, "season", "Season 1", parent = 10, season = 1)
        db.item(12, "episode", "Good News", parent = 11, season = 1, episode = 1)
        db.item(30, "show", "Bluey", rating = "TV-Y")
        db.item(31, "season", "Season 1", parent = 30, season = 1)
        db.item(32, "episode", "Hotel", parent = 31, season = 1, episode = 1)
        for (profile in profiles) for (item in items) db.watch(item, profile, position = 1_000)
        for (profile in profiles) for (item in items) {
            db.execute(
                "INSERT INTO favorite(account_id, item_id, created_at) VALUES (?, ?, ?)",
                idBytes(profile),
                idBytes(item),
                item,
            )
        }
        db.occasion(
            PICNIC,
            "Picnic",
            month = 6,
            day = 1,
            before = 1,
            after = 1,
            members = listOf(20, 1, 2, 10, 30).map(::idBytes),
        )
    }

    private suspend fun Replica.each(check: (SQLiteConnection, Int) -> Unit) {
        for (profile in profiles) {
            this.profile = uid(profile)
            read { check(it, profile) }
        }
    }

    private fun SQLiteConnection.ids(sql: String, vararg args: Any?) =
        rows(sql, *args) { Uid.text(it.getBlob(0)) }.sorted()

    @Test
    fun theLookupsDecideEachItemAsTheViewsDo() = runBlocking {
        val replica = household()
        val browsed = mutableMapOf<Int, List<String>>()
        replica.each { db, profile ->
            val me = idBytes(profile)
            val seen = db.ids("SELECT id FROM item i WHERE i.id $SEEN_BY", me)
            assertEquals(
                "seen by $profile",
                seen,
                db.ids("SELECT id FROM item i WHERE ${seenBy("i.id")}", me),
            )
            val browse = db.ids("SELECT id FROM item i WHERE i.id $BROWSED_BY", me)
            assertEquals(
                "browsed by $profile",
                browse,
                db.ids("SELECT id FROM item i WHERE ${browsedBy("i.id")}", me),
            )
            browsed[profile] = browse
        }
        assertNotEquals("a kid browses less", browsed.getValue(1), browsed.getValue(3))
        assertNotEquals("an allow list browses less", browsed.getValue(3), browsed.getValue(4))
    }

    @Test
    fun namedWatchStatesAreTheBrowsedOnesOfThoseNamed() = runBlocking {
        val replica = household()
        var read = 0
        replica.each { db, profile ->
            val me = idBytes(profile)
            for (named in listOf(items, listOf(20, 1), listOf(30), emptyList())) {
                val old =
                    db.ids(
                        "SELECT item_id FROM ${ReplicaRows.WATCH_STATE} WHERE account_id = ? " +
                            "AND item_id $BROWSED_BY AND ${ReplicaRows.inIds("item_id", "?")}",
                        me,
                        me,
                        ReplicaRows.json(named.map(::uid)),
                    )
                val now =
                    CatalogModel.watch(uid(profile), db, named.map(::uid).toSet())
                        .map { it.itemId }
                        .sorted()
                assertEquals("profile $profile, $named", old, now)
                read += now.size
            }
        }
        assertTrue(read > 0)
    }

    @Test
    fun aSingleWatchStateIsReadWhereTheProfileMayOpenTheItem() = runBlocking {
        val replica = household()
        var read = 0
        replica.each { db, profile ->
            val me = idBytes(profile)
            for (item in items) {
                val old =
                    db.ids(
                        "SELECT item_id FROM ${ReplicaRows.WATCH_STATE} WHERE account_id = ? " +
                            "AND item_id = ? AND item_id $SEEN_BY",
                        me,
                        idBytes(item),
                        me,
                    )
                val now =
                    db.rows(CatalogModel.OPEN_WATCH, me, idBytes(item), me) {
                        ReplicaRows.watchState(it.row()).itemId
                    }
                assertEquals("profile $profile, item $item", old, now)
                read += now.size
            }
        }
        assertTrue(read > 0)
    }

    @Test
    fun aProfilesStarsAreThoseItMayOpen() = runBlocking {
        val replica = household()
        var read = 0
        replica.each { db, profile ->
            val me = idBytes(profile)
            val old =
                db.ids(
                    "SELECT f.item_id FROM favorite f JOIN item i ON i.id = f.item_id " +
                        "WHERE f.account_id = ?1 AND f.item_id $SEEN_BY",
                    me,
                    me,
                )
            val now = db.ids(FavoritesModel.STARS, me)
            assertEquals("profile $profile", old, now)
            read += now.size
        }
        assertTrue(read > 0)
    }

    @Test
    fun anOccasionsMembersAreThoseTheProfileBrowses() = runBlocking {
        val replica = household()
        var read = 0
        replica.each { db, profile ->
            val me = idBytes(profile)
            val old =
                db.ids(
                    "SELECT id FROM item WHERE id IN (${OccasionsModel.memberIds("?1")}) " +
                        "AND id $BROWSED_BY",
                    PICNIC,
                    me,
                )
            val now =
                OccasionsModel.members(Uid.text(PICNIC), uid(profile), db, limit = 50, offset = 0)
                    .map { it.id }
                    .sorted()
            assertEquals("profile $profile", old, now)
            read += now.size
        }
        assertTrue(read > 0)
    }

    @Test
    fun anOccasionIsActiveWhereTheProfileBrowsesAMember() = runBlocking {
        val replica = household()
        var held = 0
        replica.each { db, profile ->
            val me = idBytes(profile)
            for (holding in items + null) {
                val old =
                    db.rows(
                        "SELECT 1 FROM (${OccasionsModel.memberIds("?1")}) m " +
                            "WHERE (?2 IS NULL OR m.id = ?2) AND m.id $BROWSED_BY LIMIT 1",
                        PICNIC,
                        holding?.let(::idBytes),
                        me,
                    ) {}
                val now =
                    OccasionsModel.active(
                        LocalDate.of(2026, 6, 1),
                        uid(profile),
                        db,
                        holding?.let(::uid),
                    )
                assertEquals("profile $profile, item $holding", old.size, now.size)
                held += now.size
            }
        }
        assertTrue(held > 0)
    }

    private fun SQLiteConnection.plan(sql: String, vararg args: Any?): List<String> =
        rows("EXPLAIN QUERY PLAN $sql", *args) { it.getText(3) }

    @Test
    fun theNamedLookupsSearchTheItemRatherThanScanTheLibrary() = runBlocking {
        val replica = household()
        replica.profile = uid(3)
        replica.read { db ->
            val me = idBytes(3)
            val plans =
                listOf(
                    db.plan(CatalogModel.OPEN_WATCH, me, idBytes(20), me),
                    db.plan(CatalogModel.NAMED_WATCH, me, me, ReplicaRows.json(listOf(uid(20)))),
                    db.plan(
                        "SELECT 1 FROM item WHERE id = ? AND ${seenBy("item.id")}",
                        idBytes(20),
                        me,
                    ),
                )
            for (plan in plans) {
                val shown = plan.joinToString("\n")
                assertFalse(shown, plan.any { it.startsWith("SCAN item") })
                assertTrue(shown, "SEARCH item USING INDEX sqlite_autoindex_item_1 (id=?)" in plan)
            }
        }
    }

    @Test
    fun starsAndOccasionsLeaveTheViewsUndecidedWhole() = runBlocking {
        val replica = household()
        replica.profile = uid(3)
        replica.read { db ->
            val me = idBytes(3)
            val plans =
                listOf(
                    db.plan(FavoritesModel.STARS, me),
                    db.plan(OccasionsModel.HELD, PICNIC, idBytes(20), me),
                    db.plan(OccasionsModel.HELD, PICNIC, null, me),
                    db.plan(
                        "${ReplicaRows.ITEM_SQL} AND ${OccasionsModel.MEMBERS}",
                        me,
                        me,
                        PICNIC,
                        me,
                        50,
                        0,
                    ),
                )
            for (plan in plans) {
                val shown = plan.joinToString("\n")
                assertFalse(shown, "SCAN item" in plan)
                assertFalse(shown, plan.any { "item_kind_title" in it || it.startsWith("SCAN om") })
                assertTrue(shown, "SEARCH item USING INDEX sqlite_autoindex_item_1 (id=?)" in plan)
            }
        }
    }
}

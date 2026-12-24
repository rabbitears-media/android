package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The replica's people views: whom each shows is whom account_visible pairs with the active
 * profile, and nobody else's id is anywhere. Household 7 is Avery (1) and Blake (2); Charlie (30),
 * of household 9, is Avery's friend, whom Blake does not see.
 */
class PeopleViewsTest {
    private val fixture = ReplicaFixture()
    private val charlie = 30

    @After fun tearDown() = runBlocking { fixture.remove() }

    /** A profile of household 7, each member of which sees every other. */
    private fun SQLiteConnection.member(id: Int, name: String, others: List<Int>) {
        account(id, name)
        card(id, name, household = 7)
        visible(id, *others.toIntArray())
    }

    private suspend fun household(): Replica = fixture.v1 { db ->
        db.member(1, "Avery", listOf(2))
        db.member(2, "Blake", listOf(1))
        db.card(charlie, "Charlie", household = 9)
        db.visible(1, charlie)
        for ((id, name, adult) in listOf(Triple(7, "Home", 1), Triple(9, "Away", charlie))) db
            .execute(
                "INSERT INTO household(id, name, adult_id, created_at, modified_at) " +
                    "VALUES (?, ?, ?, 0, 0)",
                idBytes(id),
                name,
                idBytes(adult),
            )
        db.execute("INSERT INTO friend_card VALUES (?, 'charlie@example.com')", idBytes(charlie))
        db.friendship(1, charlie)
        db.playlist(50, "Charlie mix", owner = charlie)
        db.playlist(51, "Avery mix", owner = 1)
        db.share(50, 1, "read")
        db.share(51, charlie, "read")
        db.execute("INSERT INTO household_member VALUES (?, ?)", idBytes(9), idBytes(charlie))
        db.householdShare(51, 9, "read")
        for ((table, column, container) in
            listOf(
                Triple("playlist_progress", "playlist_id", 50),
                Triple("favorite_playlist", "playlist_id", 50),
                Triple("collection_progress", "collection_id", 60),
                Triple("favorite_collection", "collection_id", 60),
            )) db.execute(
            "INSERT INTO $table (account_id, $column) VALUES (?, ?)",
            idBytes(charlie),
            idBytes(container),
        )
        db.watch(5, charlie, position = 1000)
        db.execute(
            "INSERT INTO favorite(account_id, item_id, created_at) VALUES (?, ?, 0)",
            idBytes(charlie),
            idBytes(5),
        )
    }

    /** Each row of [sql], its values joined by spaces: a uid(n) id as its n, NULL as nil. */
    private suspend fun rows(replica: Replica, sql: String): List<String> = replica.read { db ->
        db.rows(sql) { s ->
            (0 until s.getColumnCount()).joinToString(" ") { i ->
                when (val value = s.value(i)) {
                    null -> "nil"
                    is ByteArray -> Uid.text(value).takeLast(12).toLong(16).toString()
                    else -> value.toString()
                }
            }
        }
    }

    private suspend fun expect(replica: Replica, sql: String, expected: List<String>) =
        assertEquals(sql, expected, rows(replica, sql))

    @Test
    fun switchingProfileChangesWhomTheViewsShow() = runBlocking {
        val replica = household()
        replica.profile = uid(1)
        expect(replica, "SELECT id FROM account_card ORDER BY id", listOf("1", "2", "30"))
        expect(replica, "SELECT id FROM friend_card", listOf("30"))
        expect(replica, "SELECT a_id, b_id FROM friendship", listOf("1 30"))
        expect(replica, "SELECT id, adult_id FROM household ORDER BY id", listOf("7 1", "9 30"))
        expect(
            replica,
            "SELECT owner_id, created_by FROM playlist WHERE name = 'Charlie mix'",
            listOf("30 30"),
        )
        expect(
            replica,
            "SELECT playlist_id, account_id FROM playlist_share ORDER BY playlist_id",
            listOf("50 1", "51 30"),
        )

        replica.profile = uid(2)
        expect(replica, "SELECT id FROM account_card ORDER BY id", listOf("1", "2"))
        expect(replica, "SELECT id FROM friend_card", emptyList())
        expect(replica, "SELECT a_id, b_id FROM friendship", emptyList())
        expect(replica, "SELECT profile_id, account_id FROM account_visible", listOf("2 1"))
        expect(replica, "SELECT id, adult_id FROM household ORDER BY id", listOf("7 1"))
        // An owner unseen is blanked, account_id to the nil id.
        expect(
            replica,
            "SELECT account_id, owner_id, created_by, modified_by FROM playlist " +
                "WHERE name = 'Charlie mix'",
            listOf("0 nil nil nil"),
        )
        expect(
            replica,
            "SELECT playlist_id, account_id FROM playlist_share ORDER BY playlist_id",
            listOf("50 1"),
        )
        expect(replica, "SELECT account_id FROM watch_state", emptyList())
        expect(replica, "SELECT account_id FROM favorite", emptyList())

        replica.profile = null
        // Who's watching sees the household.
        expect(replica, "SELECT id FROM account ORDER BY id", listOf("1", "2"))
        expect(replica, "SELECT id FROM account_card ORDER BY id", listOf("1", "2"))
        expect(replica, "SELECT account_id FROM account_visible", emptyList())
    }

    @Test
    fun aPersonTheActiveProfileDoesNotSeeIsInNoTableOrViewTheAppReads() = runBlocking {
        val replica = household()
        replica.profile = uid(2)
        val holding = replica.read { db ->
            val names =
                db.rows(
                    "SELECT name FROM sqlite_schema WHERE type IN ('table', 'view') " +
                        "AND name NOT LIKE 'unfiltered%' AND name NOT LIKE 'sqlite%' " +
                        "AND name NOT LIKE 'fts%'",
                ) {
                    it.getText(0)
                }
            assertTrue(names.size > 60)
            names.flatMap { name ->
                db.rows("SELECT name FROM pragma_table_info(?)", name) { it.getText(0) }
                    .filter { column ->
                        db.rows(
                                "SELECT EXISTS (SELECT 1 FROM \"$name\" WHERE \"$column\" = ?)",
                                idBytes(charlie),
                            ) {
                                it.getLong(0)
                            }
                            .single() == 1L
                    }
                    .map { "$name.$it" }
            }
        }
        assertEquals(emptyList<String>(), holding)
        replica.profile = uid(1)
        expect(
            replica,
            "SELECT COUNT(*) FROM account_card WHERE id = ${sqlId(charlie)}",
            listOf("1"),
        )
        expect(replica, "SELECT account_id FROM watch_state", listOf("30"))
    }

    @Test
    fun writesGoThroughTheViewsAndKeepWhatTheyHide() = runBlocking {
        val replica = household()
        replica.profile = uid(2)
        replica.seed { db ->
            db.execute("UPDATE playlist SET name = 'Renamed' WHERE name = 'Charlie mix'")
            db.execute(
                "INSERT INTO favorite(account_id, item_id, created_at) VALUES (?, ?, 0)",
                idBytes(2),
                idBytes(6),
            )
            db.execute("UPDATE account_card SET color = 'teal' WHERE id = ?", idBytes(1))
        }
        replica.profile = uid(1)
        // The hidden owner is kept.
        expect(
            replica,
            "SELECT name, owner_id, created_by FROM playlist WHERE id = ${sqlId(50)}",
            listOf("Renamed 30 30"),
        )
        expect(
            replica,
            "SELECT account_id, item_id FROM favorite ORDER BY account_id",
            listOf("2 6", "30 5"),
        )
        expect(replica, "SELECT color FROM account_card WHERE name = 'Avery'", listOf("teal"))
        replica.seed { db -> db.execute("DELETE FROM friendship") }
        expect(replica, "SELECT COUNT(*) FROM friendship", listOf("0"))
    }

    @Test
    fun aReopenedReplicaShowsPeopleOnlyThroughTheViews() = runBlocking {
        household().close()
        val replica = fixture.open()
        replica.profile = uid(2)
        expect(replica, "SELECT id FROM friend_card", emptyList())
        expect(replica, "SELECT id FROM account_card ORDER BY id", listOf("1", "2"))
        expect(replica, "SELECT owner_id FROM playlist WHERE id = ${sqlId(50)}", listOf("nil"))
        replica.profile = uid(1)
        expect(replica, "SELECT owner_id FROM playlist WHERE id = ${sqlId(50)}", listOf("30"))
    }

    @Test
    fun aReplicaHeldWithItsPeopleTablesUnmovedIsConvertedInPlaceOnce() = runBlocking {
        val file = fixture.v1File { db ->
            db.member(1, "Avery", emptyList())
            db.card(charlie, "Charlie", household = 9)
        }
        val tables = { db: SQLiteConnection ->
            db.rows(
                "SELECT type || ' ' || name FROM sqlite_schema WHERE name IN " +
                    "('account_card', 'unfiltered_account_card', 'active_profile') ORDER BY name",
            ) {
                it.getText(0)
            }
        }
        ReplicaFixture.driver.open(file.path).use { db ->
            assertEquals(listOf("table account_card"), tables(db))
            assertTrue(db.transaction { ReplicaPeople.install(db) })
            assertEquals(
                listOf(
                    "view account_card",
                    "table active_profile",
                    "table unfiltered_account_card",
                ),
                tables(db),
            )
            assertEquals(false, db.transaction { ReplicaPeople.install(db) })
            ReplicaPeople.show(db, idBytes(1))
            assertEquals(
                listOf(uid(1)),
                db.rows("SELECT id FROM account_card") { Uid.text(it.getBlob(0)) },
            )
        }
    }
}

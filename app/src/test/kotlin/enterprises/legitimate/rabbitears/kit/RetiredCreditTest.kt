package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A replica holds shown_credit as a table, a view of that name or not at all, by its server's age;
 * the kit reads the same credits from each and takes what an older server still sends for it.
 */
class RetiredCreditTest {
    private val fixtures = mutableListOf<ReplicaFixture>()
    private val server = FakeServer()

    @After fun tearDown() = runBlocking { fixtures.forEach { it.remove() } }

    /** The v1 schema holds shown_credit as a view, as the server at this release ships it. */
    private val shapes: Map<String, (SQLiteConnection) -> Unit> =
        mapOf(
            "a table" to
                {
                    it.execute("DROP VIEW shown_credit")
                    it.execute(
                        "CREATE TABLE shown_credit (credit_id BLOB, PRIMARY KEY (credit_id))",
                    )
                    it.execute("INSERT INTO shown_credit SELECT id FROM credit")
                },
            "a view" to {},
            "absent" to { it.execute("DROP VIEW shown_credit") },
        )

    /** Each shape's replica of Dune and Arrakis, as the next launch opens it. */
    private fun each(check: suspend (String, Replica) -> Unit) = runBlocking {
        for ((shape, make) in shapes) {
            val fixture = ReplicaFixture().also(fixtures::add)
            fixture
                .v1 { db ->
                    db.account(1, "Avery")
                    db.item(20, "movie", "Dune")
                    db.item(21, "movie", "Arrakis")
                    db.person(5, "Zendaya", tmdb = 50)
                    db.person(6, "Denis Villeneuve", tmdb = 60)
                    db.credit(1, item = 20, person = 6, kind = "crew", job = "Director")
                    db.credit(2, item = 20, person = 5, kind = "cast", character = "Chani")
                    db.credit(3, item = 21, person = 5, kind = "cast", character = "Herself")
                    make(db)
                }
                .close()
            val replica = fixture.open()
            replica.profile = uid(1)
            assertFalse("$shape is kept at launch", replica.dropOutdated())
            check(shape, replica)
        }
    }

    private fun catalog(replica: Replica) =
        CatalogModel(
            server.api(),
            replica,
            ActionQueue(replica, server.api(), debounce = { awaitCancellation() }),
            uid(1),
        )

    @Test
    fun eachShapeShowsTheSameCredits() = each { shape, replica ->
        val catalog = catalog(replica)
        val credits = catalog.credits(uid(20))!!
        assertEquals(shape, listOf("Zendaya"), credits.cast.map { it.name })
        assertEquals(shape, listOf("Denis Villeneuve"), credits.crew.map { it.name })
        assertEquals(
            shape,
            listOf(uid(21), uid(20)),
            catalog.person(uid(5))?.second?.map { it.id },
        )
        assertEquals(
            shape,
            listOf(uid(5)),
            replica.read { ReplicaSearch.people("zend", it, idBytes(1)) },
        )
    }

    private fun settings(source: String, mode: String) =
        SyncFixture.Table(
            "server_info",
            """["id","metadata_source","metadata_mode"]""",
            """[[1,"$source","$mode"]]""",
        )

    @Test
    fun anOlderServersPageIsTakenAndEachSettingsChangeShows() = each { shape, replica ->
        val pages =
            listOf(
                listOf(settings("local", "only")) to null,
                listOf(settings("local", "preferred")) to "Denis Villeneuve",
                listOf(settings("remote", "only")) to "Denis Villeneuve",
            )
        val groups = CopyOnWriteArrayList<Replica.Group>()
        val hearing =
            CoroutineScope(Dispatchers.Unconfined).launch(
                start = CoroutineStart.UNDISPATCHED,
            ) {
                replica.changes.collect { groups += it.group }
            }
        pages.forEachIndexed { i, (tables, director) ->
            val version = 2L + i
            groups.clear()
            server.on(
                "GET /sync/changes",
                body =
                    SyncFixture.diff(
                        version,
                        tables =
                            tables +
                                SyncFixture.Table(
                                    "shown_credit",
                                    """["credit_id"]""",
                                    "[[${SyncFixture.id(1)}],[${SyncFixture.id(9)}]]",
                                ),
                        tombstones = listOf("shown_credit" to "[[${SyncFixture.id(2)}]]"),
                    ),
            )

            SyncEngine(replica, server.api(), flush = {}, signOut = {}).catchUp()

            val at = "$shape after page $version"
            assertEquals(at, version, replica.stats().version)
            assertEquals(at, listOf(Replica.Group.Library), groups.toList())
            assertEquals(
                at,
                listOfNotNull(director),
                catalog(replica).credits(uid(20))!!.crew.map { it.name },
            )
        }
        hearing.cancelAndJoin()
    }

    @Test
    fun aPersonsTitlesAreFoundByTheCreditsIndexOnPerson() = each { shape, replica ->
        replica.read { db ->
            val plans =
                listOf(
                    "SELECT 1 FROM item i WHERE ${CatalogModel.CREDITING}" to idBytes(5),
                    "SELECT p.id FROM person p JOIN profile_audience a ON a.account_id = ? " +
                        "WHERE ${CatalogModel.PEOPLE_SEEN}" to idBytes(1),
                )
            for ((sql, bound) in plans) {
                val plan = db.rows("EXPLAIN QUERY PLAN $sql", bound) { it.getText(3) }
                val shown = "$shape: " + plan.joinToString("\n")
                assertTrue(shown, "SEARCH cr USING INDEX credit_person (person_id=?)" in plan)
                assertFalse(shown, plan.any { it.startsWith("SCAN cr") })
            }
        }
    }
}

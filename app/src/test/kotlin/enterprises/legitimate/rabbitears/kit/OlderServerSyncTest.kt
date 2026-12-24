package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.ItemKind
import java.io.File
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * A server older than this build, 0.58.0: its ranges end at its own version, below this build's,
 * and its snapshot ships the deprecated views in place of the shown tables. This build still takes
 * and keeps its replica, and reads it as it reads the current server's.
 */
class OlderServerSyncTest {
    private val fixture = ReplicaFixture()
    private val server = FakeServer()
    private lateinit var replica: Replica

    /** The ranges of server 0.58.0. */
    private val older = SyncFixture.ranges("0.21.0", "0.58.0")

    @Before fun setUp() = runBlocking { replica = fixture.open() }

    @After fun tearDown() = runBlocking { fixture.remove() }

    private fun engine() = SyncEngine(replica, server.api("tok"), flush = {}, signOut = {})

    /** Serves [file] as the snapshot, and snapshot mode until the replica holds a version. */
    private fun serve(file: File, ranges: String = older, diff: () -> String = { "" }) {
        server.file = { if (it.url.encodedPath.endsWith("/sync/snapshot")) file else null }
        server.respond = {
            if (!it.url.encodedPath.endsWith("/sync/changes")) null
            else if ("afterVersion=" in it.url.query.orEmpty())
                200 to diff().ifEmpty { SyncFixture.diff(1, ranges = ranges) }
            else 200 to SyncFixture.mode("snapshot", ranges)
        }
    }

    private suspend fun movies(): List<String> =
        CatalogModel(
                server.api(),
                replica,
                ActionQueue(replica, server.api(), debounce = { awaitCancellation() }),
                uid(0x65),
            )
            .also { it.load() }
            .catalog
            .grid(ItemKind.movie)
            .map { Catalog.title(it) }
            .sorted()

    private suspend fun search(query: String) = replica.read { ReplicaSearch.items(query, it) }

    @Test
    fun aServerOlderThanThisBuildStillGivesItsReplica() = runBlocking {
        serve(fixture.served(ReplicaFixture.SCHEMA_0_58))
        val engine = engine()

        engine.catchUp()

        assertFalse(engine.unsupported)
        assertFalse(replica.isEmpty)
        assertEquals(9, movies().size)
        assertFalse(replica.dropOutdated())
    }

    @Test
    fun aDiffOfTheOlderServerKeepsSearchCurrent() = runBlocking {
        serve(fixture.v1File(sample = true, schema = ReplicaFixture.SCHEMA_0_58)) {
            SyncFixture.diff(
                2,
                tables =
                    listOf(
                        SyncFixture.Table(
                            "item_metadata",
                            """["item_id","source","title"]""",
                            """[[${SyncFixture.id(1)},"local","Lantern"]]""",
                        ),
                    ),
                ranges = older,
            )
        }

        engine().catchUp()

        assertEquals(listOf(uid(1)), search("Lantern"))
        assertTrue("Lantern" in movies())
    }

    @Test
    fun aSettingsChangeOfTheOlderServerReindexesEveryTitle() = runBlocking {
        serve(
            fixture.v1File(sample = true, schema = ReplicaFixture.SCHEMA_0_58) {
                it.execute(
                    "INSERT INTO item_metadata(item_id, source, provider, status, title) " +
                        "VALUES (?, 'remote', 'tmdb', 'matched', 'Orbit')",
                    idBytes(3),
                )
                it.execute(
                    "UPDATE server_info SET metadata_source = 'local', metadata_mode = 'only'",
                )
            },
        ) {
            SyncFixture.diff(
                2,
                tables =
                    listOf(
                        SyncFixture.Table(
                            "server_info",
                            """["id","metadata_source","metadata_mode"]""",
                            """[[1,"remote","preferred"]]""",
                        ),
                    ),
                ranges = older,
            )
        }

        engine().catchUp()

        assertEquals(listOf(uid(3)), search("Orbit"))
    }

    @Test
    fun aDeviceMovesBetweenTheOlderServerAndTheCurrentOne() = runBlocking {
        val engine = engine()
        val schemas =
            listOf(
                ReplicaFixture.SCHEMA_0_58,
                ReplicaFixture.SCHEMA,
                ReplicaFixture.SCHEMA_0_58,
            )
        for (schema in schemas) {
            serve(
                fixture.v1File(sample = true, schema = schema),
                if (schema == ReplicaFixture.SCHEMA) SyncFixture.ranges() else older,
            )
            engine.reset()
            assertEquals(schema, 9, movies().size)
            assertFalse(schema, replica.dropOutdated())
            val tables = replica.read { db ->
                db.rows(
                    "SELECT type FROM sqlite_schema WHERE name = 'shown_metadata'",
                ) {
                    it.getText(0)
                }
            }
            assertEquals(
                schema,
                listOf(if (schema == ReplicaFixture.SCHEMA) "table" else "view"),
                tables,
            )
        }
    }
}

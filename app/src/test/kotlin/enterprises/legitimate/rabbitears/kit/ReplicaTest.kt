package enterprises.legitimate.rabbitears.kit

import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ReplicaTest {
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    private suspend fun titles(replica: Replica): List<String> = replica.read { db ->
        db.rows("SELECT title FROM item ORDER BY id") { it.getText(0) }
    }

    private suspend fun assertEmpty(replica: Replica) {
        assertTrue(replica.isEmpty)
        try {
            titles(replica)
            fail("read with no replica")
        } catch (e: Replica.Failure.Empty) {}
    }

    private suspend fun long(replica: Replica, sql: String): Long? = replica.read { db ->
        db.rows(sql) { if (it.isNull(0)) null else it.getLong(0) }.singleOrNull()
    }

    @Test
    fun anEmptyDirectoryOpensWithNoReplicaAndAnEmptyQueue() = runBlocking {
        val replica = fixture.open()

        assertEmpty(replica)
        assertFalse(replica.lostActions)
        assertEquals(emptyList<String>(), fixture.kept())
    }

    @Test
    fun anAdoptedSnapshotIsReadableAndKeptAcrossLaunches() = runBlocking {
        val replica = fixture.open()
        val snapshot = fixture.snapshot(version = 5, titles = listOf("Antenna", "Bunny"))

        replica.adopt(snapshot)

        assertFalse(replica.isEmpty)
        assertFalse("the download is taken, not copied", snapshot.exists())
        assertEquals(listOf("Antenna", "Bunny"), titles(replica))
        assertEquals(
            "the snapshot's views come with it",
            2L,
            long(replica, "SELECT count(*) FROM item_shown"),
        )
        assertEquals(
            "sync state starts at the snapshot's version",
            5L,
            long(replica, "SELECT version FROM sync_state WHERE cursor IS NULL"),
        )
        assertEquals(0L, long(replica, "PRAGMA foreign_keys"))
        assertEquals(
            "wal",
            replica.read { db -> db.rows("PRAGMA journal_mode") { it.getText(0) } }.single(),
        )

        replica.close()
        assertEquals(listOf("Antenna", "Bunny"), titles(fixture.open()))
    }

    /** Another connection takes the queue's write lock and keeps it a moment. */
    private fun holdTheQueue() {
        val held = Channel<Unit>(1)
        Thread {
            ReplicaFixture.driver.open(fixture.queue.path).use { db ->
                db.execute("BEGIN IMMEDIATE")
                held.trySend(Unit)
                Thread.sleep(300)
                db.execute("COMMIT")
            }
        }
            .start()
        runBlocking { held.receive() }
    }

    @Test
    fun adoptingAndWritingWaitOutAnotherWriterOfTheQueue() = runBlocking {
        val replica = fixture.open()
        replica.adopt(fixture.snapshot(version = 5))

        holdTheQueue()
        replica.adopt(fixture.snapshot(version = 6))
        holdTheQueue()
        replica.seed { it.execute("INSERT INTO queue.meta VALUES ('k', 1)") }
    }

    @Test
    fun theWriteAheadLogsShrinkBackAfterALargeWrite() = runBlocking {
        val replica = fixture.open()
        replica.adopt(fixture.snapshot(version = 5))
        val bulk =
            "WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM n WHERE i < 2000) " +
                "INSERT INTO %s SELECT zeroblob(8192) FROM n"
        replica.seed {
            it.execute("CREATE TABLE bulk (b BLOB)")
            it.execute("CREATE TABLE queue.bulk (b BLOB)")
            it.execute(bulk.format("bulk"))
            it.execute(bulk.format("queue.bulk"))
        }
        repeat(3) {
            replica.seed {
                it.execute("DELETE FROM bulk WHERE rowid IN (SELECT rowid FROM bulk LIMIT 1)")
                it.execute(
                    "DELETE FROM queue.bulk WHERE rowid IN (SELECT rowid FROM queue.bulk LIMIT 1)",
                )
            }
        }

        val limit = 4L shl 20
        for (log in
            listOf(
                File(fixture.directory, fixture.current() + "-wal"),
                File(fixture.queue.path + "-wal"),
            )) {
            assertTrue("${log.name} is ${log.length()} bytes", log.length() <= limit)
        }
    }

    private fun shownIn(fixture: ReplicaFixture): List<String> =
        ReplicaFixture.driver.open(File(fixture.directory, fixture.current()).path).use { db ->
            db.rows("SELECT id FROM ${ReplicaPeople.ACTIVE_TABLE}") { Uid.text(it.getBlob(0)) }
        }

    @Test
    fun aReopenedReplicaKeepsTheProfileItShowsThroughTheOutdatedCheck() = runBlocking {
        val replica = fixture.v1(sample = true)
        replica.profile = uid(1)
        replica.read {}
        replica.close()
        assertEquals(listOf(uid(1)), shownIn(fixture))

        val reopened = fixture.open()
        assertFalse(reopened.dropOutdated())

        assertEquals("the check reads no views", listOf(uid(1)), shownIn(fixture))
    }

    @Test
    fun aReplicaFromBeforeTheSearchKeysIsIndexedAgainWhenItOpens() = runBlocking {
        val replica = fixture.v1(sample = true)
        replica.close()
        ReplicaFixture.driver.open(File(fixture.directory, fixture.current()).path).use { db ->
            db.execute("DROP TABLE fts_item_key")
            db.execute("DROP TABLE fts_person_key")
        }

        val reopened = fixture.open()
        val keyed = reopened.read { db ->
            db.rows("SELECT count(*) FROM fts_item_key") { it.getLong(0) }.single() to
                db.rows("SELECT count(*) FROM fts_item") { it.getLong(0) }.single()
        }

        assertEquals(keyed.second, keyed.first)
        assertTrue(keyed.first > 0)
    }

    @Test
    fun aReplicaReopenedForTheProfileItShowsWritesNothingToShowIt() = runBlocking {
        val replica = fixture.v1(sample = true)
        replica.profile = uid(1)
        replica.read {}
        replica.close()

        val reopened = Replica(fixture.directory).also { it.profile = uid(1) }
        reopened.open()
        ReplicaFixture.driver.open(File(fixture.directory, fixture.current()).path).use { db ->
            fun version() = db.rows("PRAGMA data_version") { it.getLong(0) }.single()
            val before = version()
            reopened.read {}
            assertEquals("no commit by the replica", before, version())

            reopened.profile = uid(2)
            reopened.read {}
            assertEquals("another profile is written once", before + 1, version())
            assertEquals(listOf(uid(2)), shownIn(fixture))
        }
    }

    @Test
    fun adoptingReplacesTheReplicaAndDeletesTheOldFile() = runBlocking {
        val replica = fixture.open()
        replica.adopt(fixture.snapshot(version = 5, titles = listOf("Antenna")))
        val first = fixture.current()

        replica.adopt(fixture.snapshot(version = 7, titles = listOf("Bunny")))
        val second = fixture.current()
        replica.adopt(fixture.snapshot(version = 7, titles = listOf("Cable")))

        assertEquals(
            "a snapshot at the same version replaces the current one too",
            listOf("Cable"),
            titles(replica),
        )
        assertEquals(
            emptyList<String>(),
            fixture.names().filter { it.startsWith(first) || it.startsWith(second) },
        )
        assertEquals(emptyList<String>(), fixture.strays())
    }

    @Test
    fun preparationRunsInsideTheSnapshotBeforeItIsCurrent() = runBlocking {
        val replica = fixture.open()
        replica.adopt(fixture.snapshot(version = 5, titles = listOf("Antenna")))

        replica.adopt(fixture.snapshot(version = 7, titles = listOf("Bunny"))) { db ->
            assertEquals(7L, db.rows("SELECT version FROM sync_state") { it.getLong(0) }.single())
            db.execute("CREATE TABLE fts_item(id BLOB PRIMARY KEY)")
            db.execute("INSERT INTO fts_item SELECT id FROM item")
        }
        assertEquals(1L, long(replica, "SELECT count(*) FROM fts_item"))

        class Refused : Exception()
        val refused = fixture.snapshot(version = 9, titles = listOf("Cable"))
        try {
            replica.adopt(refused) { throw Refused() }
            fail("adopted")
        } catch (e: Refused) {}
        assertEquals(listOf("Bunny"), titles(replica))
        assertEquals(emptyList<String>(), fixture.strays())
    }

    @Test
    fun aCrashBeforeThePointerMovesKeepsTheOldReplica() = runBlocking {
        fixture
            .open()
            .apply { adopt(fixture.snapshot(version = 5, titles = listOf("Antenna"))) }
            .close()
        val renamed = File(fixture.directory, "replica-9-${UUID.randomUUID()}.sqlite")
        fixture.snapshot(version = 9, titles = listOf("Bunny")).renameTo(renamed)

        assertEquals(listOf("Antenna"), titles(fixture.open()))
        assertFalse(renamed.exists())
    }

    @Test
    fun aCrashAfterThePointerMovedOpensTheNewReplica() = runBlocking {
        fixture
            .open()
            .apply { adopt(fixture.snapshot(version = 5, titles = listOf("Antenna"))) }
            .close()
        val old = fixture.current()
        val name = "replica-9-${UUID.randomUUID()}.sqlite"
        fixture
            .snapshot(version = 9, titles = listOf("Bunny"))
            .renameTo(File(fixture.directory, name))
        fixture.pointer.writeText(name)

        assertEquals(listOf("Bunny"), titles(fixture.open()))
        assertEquals(emptyList<String>(), fixture.names().filter { it.startsWith(old) })
    }

    @Test
    fun strayFilesAndUnfinishedDownloadsAreDeletedAtOpen() = runBlocking {
        fixture.open().apply { adopt(fixture.snapshot(version = 5)) }.close()
        for (name in
            listOf(
                "replica-3-old.sqlite",
                "replica-3-old.sqlite-wal",
                "${UUID.randomUUID()}.part",
                "junk",
            )) {
            File(fixture.directory, name).writeText("x")
        }

        fixture.open()

        assertEquals(emptyList<String>(), fixture.strays())
        assertTrue(File(fixture.directory, fixture.current()).exists())
    }

    @Test
    fun aReplicaThatIsNotADatabaseLeavesTheStoreEmptyAndTheQueueAsItWas() = runBlocking {
        assertDamagedReplicaOpensEmpty(ReplicaFixture::breakHeader)
    }

    @Test
    fun aReplicaWithABrokenPageOpensWithoutAFullCheckAndIsDroppedWhenAReadMeetsIt() = runBlocking {
        fixture.closedWithAKeptValue()
        ReplicaFixture.breakPage(File(fixture.directory, fixture.current()))

        val reopened = fixture.open()

        assertFalse("opening reads no page it does not need", reopened.isEmpty)
        val read = runCatching {
            reopened.read { db -> db.rows("SELECT title FROM item WHERE id = ?", idBytes(1)) {} }
        }
        assertTrue("the read meets the broken page", read.isFailure)
        assertTrue(reopened.isEmpty)
        assertFalse(fixture.pointer.exists())
        assertEquals(emptyList<String>(), fixture.strays())
        assertEquals("the queue is kept", listOf("a"), fixture.kept())
        assertTrue(runCatching { reopened.read {} }.exceptionOrNull() is Replica.Failure.Empty)
    }

    @Test
    fun aWriteThatMeetsABrokenPageDropsTheReplica() = runBlocking {
        fixture.closedWithAKeptValue()
        ReplicaFixture.breakPage(File(fixture.directory, fixture.current()))
        val reopened = fixture.open()

        val write = runCatching {
            reopened.seed { db ->
                db.execute("UPDATE item SET title = 'x' WHERE id = ?", idBytes(1))
            }
        }

        assertTrue(write.isFailure)
        assertTrue(reopened.isEmpty)
        assertEquals("the queue is kept", listOf("a"), fixture.kept())
    }

    @Test
    fun anErrorThatIsNotCorruptionKeepsTheReplica() = runBlocking {
        val replica = fixture.open()
        replica.adopt(fixture.snapshot(version = 5))

        assertTrue(runCatching { replica.read { it.execute("SELECT * FROM nothing") } }.isFailure)
        assertTrue(
            runCatching {
                replica.write {
                    it.execute("INSERT INTO nothing VALUES (1)")
                    Replica.Written(Unit, Replica.Changed.NONE)
                }
            }
                .isFailure,
        )

        assertFalse(replica.isEmpty)
        assertEquals(listOf("Antenna"), titles(replica))
    }

    @Test
    fun aMissingReplicaLeavesTheStoreEmptyAndTheQueueAsItWas() = runBlocking {
        assertDamagedReplicaOpensEmpty { it.delete() }
    }

    private suspend fun assertDamagedReplicaOpensEmpty(damage: (File) -> Unit) {
        fixture.closedWithAKeptValue()
        damage(File(fixture.directory, fixture.current()))

        val reopened = fixture.open()

        assertEmpty(reopened)
        assertFalse(reopened.lostActions)
        assertTrue(reopened.unopened != null)
        assertEquals(listOf("a"), fixture.kept())
        assertFalse(fixture.pointer.exists())
        assertEquals(emptyList<String>(), fixture.strays())
    }

    @Test
    fun whatTheQueueKeepsOutlivesASwap() = runBlocking {
        val replica = fixture.open()
        replica.adopt(fixture.snapshot(version = 5))
        replica.seed { it.execute(ReplicaFixture.keep("a")) }

        replica.adopt(fixture.snapshot(version = 7))

        assertEquals(
            listOf("a"),
            replica.read { db -> db.rows("SELECT key FROM queue.meta") { it.getText(0) } },
        )
    }

    @Test
    fun unsentActionsOutliveASwap() = runBlocking {
        val replica = fixture.open()
        replica.adopt(fixture.snapshot(version = 5))
        replica.seed { it.execute(ReplicaFixture.enqueue("a")) }

        replica.adopt(fixture.snapshot(version = 7))

        assertEquals(
            listOf("a"),
            replica.read { db -> db.rows("SELECT uuid FROM queue.action") { it.getText(0) } },
        )
    }

    @Test
    fun theQueueKeepsActionsAndTheKeysTheyTouch() = runBlocking {
        val replica = fixture.open()
        replica.adopt(fixture.snapshot(version = 5))

        val touched = replica.seed { db ->
            db.execute(ReplicaFixture.enqueue("a"))
            db.execute(
                "INSERT INTO queue.action_touch(action, table_name, key1, key2) " +
                    "VALUES (last_insert_rowid(), 'watch_state', 1, 5)",
            )
            db.execute("INSERT INTO queue.meta(key, value) VALUES ('flushed', 1)")
            db.rows(
                "SELECT a.uuid, t.table_name, t.key1, t.key2, t.key3 FROM queue.action a " +
                    "JOIN queue.action_touch t ON t.action = a.seq",
            ) { s ->
                (0 until 5).map { s.value(it) }
            }
        }

        assertEquals(listOf(listOf("a", "watch_state", 1L, 5L, null)), touched)
    }

    @Test
    fun aKeptValueOutlivesEverySnapshotAndIsReadBeforeOne() = runBlocking {
        val replica = fixture.open()
        assertNull(replica.kept("me"))

        replica.keep(byteArrayOf(1, 2), "me")
        replica.adopt(fixture.snapshot(version = 5))
        replica.adopt(fixture.snapshot(version = 7))
        replica.keep(byteArrayOf(3), "me")

        assertArrayEquals(byteArrayOf(3), replica.kept("me"))
        assertArrayEquals(byteArrayOf(3), fixture.open().kept("me"))
    }

    @Test
    fun aSnapshotThisBuildCannotReadIsRefusedAndTheReplicaKept() = runBlocking {
        val replica = fixture.open()
        replica.adopt(fixture.snapshot(version = 5, titles = listOf("Antenna")))
        val newer = fixture.snapshot(version = 7, schema = Replica.SCHEMAS.last + 1)
        val broken = fixture.snapshot(version = 8).also(ReplicaFixture::breakPage)
        val garbage = fixture.snapshot(version = 9).also(ReplicaFixture::breakHeader)

        assertEquals(
            Replica.Failure.Unsupported(Replica.SCHEMAS.last + 1),
            runCatching { replica.adopt(newer) }.exceptionOrNull(),
        )
        assertEquals(
            Replica.Failure.Damaged,
            runCatching { replica.adopt(broken) }.exceptionOrNull(),
        )
        assertTrue(runCatching { replica.adopt(garbage) }.isFailure)

        assertEquals(listOf("Antenna"), titles(replica))
        assertEquals(emptyList<String>(), fixture.strays())
        assertFalse("a refused download is not kept", newer.exists())
    }

    @Test
    fun aDamagedQueueIsReplacedAndTheLossReported() = runBlocking {
        fixture.closedWithAKeptValue()
        ReplicaFixture.breakHeader(fixture.queue)

        val reopened = fixture.open()

        assertTrue(reopened.lostActions)
        assertEquals(emptyList<String>(), fixture.kept())
        assertEquals("the replica is kept", listOf("Antenna"), titles(reopened))
        reopened.close()
        assertFalse(fixture.open().lostActions)
    }

    /** Every change [replica] emits, in order, from now. */
    private fun CoroutineScope.heard(replica: Replica): Channel<Replica.Change> {
        val changes = Channel<Replica.Change>(Channel.UNLIMITED)
        launch(Dispatchers.Unconfined, CoroutineStart.UNDISPATCHED) {
            replica.changes.collect { changes.send(it) }
        }
        return changes
    }

    private fun everything(vararg groups: Replica.Group = Replica.Group.entries.toTypedArray()) =
        groups.map { Replica.Change(it) }.toSet()

    private suspend fun Channel<Replica.Change>.next() = withTimeout(5_000) { receive() }

    @Test
    fun aCommitEmitsTheRowsItsWriteReportsByGroupAndARollbackNothing() = runBlocking {
        val replica = fixture.open()
        replica.adopt(fixture.snapshot(version = 5))
        val changes = heard(replica)
        val rows =
            mapOf(
                "item" to setOf(listOf<Any>(uid(100))),
                "smart_list" to setOf(listOf<Any>(uid(3))),
                "watch_state" to setOf(listOf<Any>(uid(1), uid(100))),
            )

        replica.write {
            it.execute("INSERT INTO item VALUES (100, 'Cable')")
            Replica.Written(Unit, Replica.Changed.Rows(rows))
        }
        assertEquals(
            listOf(
                Replica.Change(Replica.Group.Library, rows - "watch_state"),
                Replica.Change(Replica.Group.Watched, rows.filterKeys { it == "watch_state" }),
                Replica.Change(Replica.Group.Playlists, rows.filterKeys { it == "smart_list" }),
            ),
            List(3) { changes.next() },
        )

        class Undone : Exception()
        runCatching {
            replica.write<Unit> { db ->
                db.execute("INSERT INTO playlist VALUES (1, 1, 'Road trip')")
                throw Undone()
            }
        }
        replica.write {
            it.execute(ReplicaFixture.keep("a"))
            Replica.Written(Unit, Replica.Changed.NONE)
        }
        replica.write {
            it.execute("INSERT INTO playlist VALUES (1, 1, 'Road trip')")
            Replica.Written(Unit, Replica.Changed.Everything)
        }
        assertEquals(
            "a rolled-back write and one that changed nothing emit nothing",
            everything(),
            List(Replica.Group.entries.size) { changes.next() }.toSet(),
        )
        assertTrue(changes.isEmpty)
        coroutineContext.cancelChildren()
    }

    @Test
    fun aSwapAndAnOpenEmitEverything() = runBlocking {
        val replica = fixture.open()
        val swapped = heard(replica)
        replica.adopt(fixture.snapshot(version = 5))
        assertEquals(everything(), List(Replica.Group.entries.size) { swapped.next() }.toSet())
        replica.close()

        val reopened = Replica(fixture.directory)
        val opened = heard(reopened)
        reopened.open()
        assertEquals(everything(), List(Replica.Group.entries.size) { opened.next() }.toSet())
        reopened.close()
        coroutineContext.cancelChildren()
    }

    @Test
    fun anotherProfileShownEmitsEveryGroupOfThePeopleViews() = runBlocking {
        val replica = fixture.v1 { db -> db.account(1, "Avery") }
        val changes = heard(replica)

        // Each group but Files holds a table that names a person: Library its allowed titles.
        val shown = everything(*(Replica.Group.entries - Replica.Group.Files).toTypedArray())
        replica.profile = uid(1)
        assertEquals(shown, List(shown.size) { changes.next() }.toSet())
        replica.profile = uid(1)
        replica.profile = null
        assertEquals(
            "the same profile again changes nothing",
            shown,
            List(shown.size) { changes.next() }.toSet(),
        )
        assertTrue(changes.isEmpty)
        coroutineContext.cancelChildren()
    }

    @Test
    fun wipingDeletesTheReplicaAndTheQueue() = runBlocking {
        val replica = fixture.open()
        replica.adopt(fixture.snapshot(version = 5))
        replica.seed { it.execute(ReplicaFixture.keep("a")) }

        replica.wipe()

        assertEmpty(replica)
        assertFalse(fixture.directory.exists())

        replica.adopt(fixture.snapshot(version = 2, titles = listOf("Bunny")))
        assertEquals(
            "signed in again, a snapshot is adopted afresh",
            listOf("Bunny"),
            titles(replica),
        )
        assertEquals(emptyList<String>(), fixture.kept())
    }

    @Test
    fun readsDuringSwapsEachSeeOneWholeReplicaNeverAnOlderOne() = runBlocking {
        val replica = fixture.open()
        replica.adopt(fixture.snapshot(version = 1, titles = listOf("T")))
        val snapshots =
            (2..6).map { fixture.snapshot(version = it.toLong(), titles = List(it) { "T" }) }

        // The item count when it is the replica's version, as each snapshot here has it; 0
        // otherwise.
        val whole =
            "SELECT CASE count(*) WHEN max(version) THEN count(*) ELSE 0 END FROM item, sync_state"

        val readers =
            List(8) {
                async(Dispatchers.Default) {
                    val seen = mutableListOf<Long>()
                    while (seen.lastOrNull() != 6L) seen += long(replica, whole) ?: 0
                    seen
                }
            }
        launch(Dispatchers.Default) { snapshots.forEach { replica.adopt(it) } }
        for (seen in readers.awaitAll()) {
            assertEquals("a reader never goes back to an older replica", seen.sorted(), seen)
            assertFalse("each read sees one whole replica", 0L in seen)
        }
    }
}

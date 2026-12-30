package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The playlist reads, each as the statements they replaced answered it, to every profile of the
 * server's seeded fixture: a kid, a filtered kid and an allow-listed one among them.
 */
class PlaylistRowsTest {
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    private val profiles = (0x65..0x6b).toList()

    /** The sample, its profiles with watch states of their own over the playlists' titles. */
    private suspend fun sample() =
        fixture.v1(sample = true) { db ->
            for ((profile, item, watched, position) in
                listOf(
                    listOf(0x65, 5, 1, 0),
                    listOf(0x65, 1, 0, 40),
                    listOf(0x66, 9, 1, 0),
                    listOf(0x67, 7, 1, 0),
                    listOf(0x67, 1, 0, 90),
                    listOf(0x6b, 5, 1, 0),
                )) db.execute(
                "INSERT OR REPLACE INTO watch_state(account_id, item_id, position_ms, watched, " +
                    "play_count, changed_at) VALUES (?, ?, ?, ?, 0, 0)",
                idBytes(profile),
                idBytes(item),
                position,
                watched,
            )
        }

    private suspend fun Replica.each(check: (SQLiteConnection, Int) -> Unit) {
        for (profile in profiles) {
            this.profile = uid(profile)
            read { check(it, profile) }
        }
    }

    /** Each playlist's totals as one correlated statement for each of them computed them. */
    private fun SQLiteConnection.oldTotals(profile: Int): Map<String, List<Long>> {
        val seen =
            "FROM ${PlaylistRows.ROW} r WHERE r.playlist_id = p.id AND r.item_id IN " +
                "(SELECT item_id FROM profile_item WHERE account_id = ?1)"
        return rows(
                "SELECT p.id, (SELECT COUNT(*) $seen), (SELECT COALESCE(SUM(r.runtime_ms), 0) $seen), " +
                    "(SELECT COUNT(*) $seen AND NOT EXISTS (SELECT 1 FROM watch_state w " +
                    "WHERE w.account_id = ?1 AND w.item_id = r.item_id AND w.watched = 1)), " +
                    "EXISTS (SELECT 1 $seen AND EXISTS (SELECT 1 FROM watch_state w " +
                    "WHERE w.account_id = ?1 AND w.item_id = r.item_id AND w.position_ms > 0)) " +
                    "FROM playlist p",
                idBytes(profile),
            ) {
                Uid.text(it.getBlob(0)) to
                    listOf(it.getLong(1), it.getLong(2), it.getLong(3), it.getLong(4))
            }
            .toMap()
    }

    @Test
    fun theListedPlaylistsTotalAsTheirOwnPassesDid() = runBlocking {
        val replica = sample()
        var counted = 0L
        replica.each { db, profile ->
            val old = db.oldTotals(profile)
            val listed = PlaylistRows.playlists(db, idBytes(profile))
            for (playlist in listed) {
                val (count, duration, unwatched, started) = old.getValue(playlist.id)
                val where = "profile $profile, ${playlist.name}"
                assertEquals(where, count.toInt(), playlist.itemCount)
                assertEquals(where, duration, playlist.durationMs)
                if (playlist.unwatchedCount != null) {
                    assertEquals(where, unwatched.toInt(), playlist.unwatchedCount)
                    assertEquals(
                        where,
                        WatchStep.container(
                                count.toInt(),
                                (count - unwatched).toInt(),
                                started == 1L,
                            )
                            .percent,
                        playlist.watchStep,
                    )
                }
                counted += count
            }
        }
        assertTrue("the fixture's playlists hold rows to count", counted > 0)
    }

    @Test
    fun onePlaylistReadAloneAnswersAsTheListHasIt() = runBlocking {
        val replica = sample()
        var compared = 0
        replica.each { db, profile ->
            for (playlist in PlaylistRows.playlists(db, idBytes(profile))) {
                val alone = PlaylistRows.playlist(db, idBytes(profile), Uid.bytes(playlist.id)!!)
                assertEquals("profile $profile, ${playlist.name}", playlist, alone)
                compared++
            }
        }
        assertTrue(compared > 0)
    }

    @Test
    fun aPlaylistsEntriesAndPlayOrderAreWhatTheWholeOrderGaveForIt() = runBlocking {
        val replica = sample()
        var rows = 0
        replica.each { db, profile ->
            val me = idBytes(profile)
            for (playlist in PlaylistRows.playlists(db, me)) {
                val id = Uid.bytes(playlist.id)!!
                val old =
                    db.rows(
                        "SELECT r.entry_id, r.item_id FROM ${PlaylistRows.ROW} r " +
                            "JOIN item i ON i.id = r.item_id WHERE r.playlist_id = ?2 " +
                            "AND r.item_id IN (SELECT item_id FROM profile_item WHERE account_id = ?1) " +
                            "ORDER BY r.seq",
                        me,
                        id,
                    ) {
                        Uid.text(it.getBlob(0)) to Uid.text(it.getBlob(1))
                    }
                val order = PlaylistRows.playOrder(db, me, id).map { it.entryId to it.itemId }
                assertEquals("profile $profile, ${playlist.name}", old, order)
                rows += order.size
                val totals =
                    db.rows(
                            "SELECT r.entry_id, COUNT(*), COALESCE(SUM(r.runtime_ms), 0) " +
                                "FROM ${PlaylistRows.ROW} r WHERE r.playlist_id = ?2 " +
                                "AND r.item_id IN (SELECT item_id FROM profile_item " +
                                "WHERE account_id = ?1) GROUP BY r.entry_id",
                            me,
                            id,
                        ) {
                            Uid.text(it.getBlob(0)) to (it.getLong(1).toInt() to it.getLong(2))
                        }
                        .toMap()
                for (entry in PlaylistRows.entries(db, me, id)) {
                    val (count, duration) = totals[entry.id] ?: (0 to 0L)
                    assertEquals("${playlist.name} entry ${entry.id}", count, entry.itemCount)
                    assertEquals(duration, entry.durationMs)
                }
            }
        }
        assertTrue("the fixture plays rows", rows > 0)
    }

    @Test
    fun stepsAreWhatTheWholeOrderGaveForTheNonMusicPlaylists() = runBlocking {
        val replica = sample()
        var steps = 0
        replica.each { db, profile ->
            val me = idBytes(profile)
            val old =
                db.rows(
                        "SELECT r.playlist_id, COUNT(*), COALESCE(SUM(w.watched = 1), 0), " +
                            "COALESCE(MAX(w.position_ms > 0), 0) FROM ${PlaylistRows.ROW} r " +
                            "LEFT JOIN watch_state w ON w.account_id = ?1 AND w.item_id = r.item_id " +
                            "WHERE r.item_id IN (SELECT item_id FROM profile_item WHERE account_id = ?1) " +
                            "AND r.playlist_id IN (SELECT p.id FROM playlist p WHERE p.kind <> 'music' " +
                            "AND p.id IN (SELECT playlist_id FROM profile_playlist WHERE account_id = ?1)) " +
                            "GROUP BY r.playlist_id",
                        me,
                    ) {
                        Uid.text(it.getBlob(0)) to
                            WatchStep.container(
                                it.getLong(1).toInt(),
                                it.getLong(2).toInt(),
                                it.getLong(3) == 1L,
                            )
                    }
                    .toMap()
            assertEquals("profile $profile", old, PlaylistRows.steps(db, me))
            steps += old.size
        }
        assertTrue(steps > 0)
    }

    private fun SQLiteConnection.plan(sql: String, vararg args: Any?): String =
        rows("EXPLAIN QUERY PLAN $sql", *args) { it.getText(3) }.joinToString("\n")

    @Test
    fun onePlaylistsRowsComeThroughItsEntryIndexAndTheItemsInTheViewAlone() = runBlocking {
        val replica = sample()
        replica.profile = uid(0x65)
        replica.read { db ->
            val plan =
                db.plan(
                    "SELECT r.entry_id, r.item_id FROM ${PlaylistRows.rowsOf("= ?2")} r " +
                        "WHERE ${PlaylistRows.seenAmong("r.item_id")} ORDER BY r.seq",
                    idBytes(0x65),
                    idBytes(0x1f5),
                )
            assertTrue(plan, "playlist_entry_order" in plan)
            assertFalse(plan, "SCAN e" in plan)
            assertTrue(plan, "SEARCH item USING INDEX sqlite_autoindex_item_1 (id=?)" in plan)
        }
    }
}

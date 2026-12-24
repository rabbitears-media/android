package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the kit computes from base tables answers as the shipped view it replaces does, to each of
 * the sample's profiles: the view is the oracle.
 */
class ReplicaViewsTest {
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    private val profiles = (0x65..0x6b).toList()

    /** The sample, with one profile's Home rows stored out of Home's order and one turned off. */
    private suspend fun sample() =
        fixture.v1(sample = true) { db ->
            db.execute(
                "INSERT INTO home_row (account_id, kind, position, enabled) VALUES " +
                    "(${sqlId(0x65)}, 'new_videos', 0, 1), (${sqlId(0x65)}, 'next_up', 1, 0)",
            )
        }

    private fun SQLiteConnection.answers(from: String, view: String): List<String> {
        val quoted = Replica.shipped.getValue(view).joinToString(" || '|' || ") { "quote($it)" }
        return rows("SELECT $quoted FROM $from") { it.getText(0) }.sorted()
    }

    private fun matches(view: String, kit: String) = runBlocking {
        val replica = sample()
        var answered = false
        for (profile in profiles) {
            replica.profile = uid(profile)
            val (shipped, computed) =
                replica.read { db -> db.answers(view, view) to db.answers(kit, view) }
            assertEquals("$view to profile $profile", shipped, computed)
            answered = answered || shipped.isNotEmpty()
        }
        assertTrue("the sample gives $view rows", answered)
    }

    @Test
    fun theKitsMetadataSettingRuleIsTheServers() =
        ReplicaFixture.driver.open(":memory:").use { db ->
            db.script(resource("v1.sql"))
            fun answers() =
                db.rows("SELECT use_remote, ${ReplicaRows.USES_REMOTE} FROM metadata_setting") {
                        it.getLong(0) to it.getLong(1)
                    }
                    .single()
            assertEquals("no settings sent", 0L to 0L, answers())
            for (source in listOf("local", "remote", null)) for (mode in
                listOf("only", "fallback", null)) {
                db.execute("DELETE FROM server_info")
                db.execute(
                    "INSERT INTO server_info (id, name, metadata_source, metadata_mode) " +
                        "VALUES (1, 'Home', ?, ?)",
                    source,
                    mode,
                )
                val (shipped, kit) = answers()
                assertEquals("$source $mode", shipped, kit)
            }
        }

    /** The real snapshot's shown tables hold what the deprecated views they replace answer. */
    @Test
    fun theShownTablesAnswerAsTheViewsTheyReplace() =
        ReplicaFixture.driver.open(fixture.served().path).use { db ->
            fun sorted(sql: String) =
                db.rows(sql) { row ->
                        (0 until row.getColumnCount()).joinToString("|") {
                            row.value(it).let { v -> (v as? ByteArray)?.contentToString() ?: "$v" }
                        }
                    }
                    .sorted()
            val columns =
                "item_id, provider, provider_id, status, title, overview, release_date, " +
                    "runtime_minutes, content_rating, poster_path, backdrop_path, external_id, " +
                    "poster_from, backdrop_from"
            for ((table, view) in
                listOf(
                    "SELECT $columns FROM shown_metadata" to "SELECT $columns FROM item_shown",
                    "SELECT item_id, genre_id FROM shown_genre" to
                        "SELECT item_id, genre_id FROM item_genre_shown",
                    "SELECT c.* FROM credit c JOIN shown_credit s ON s.credit_id = c.id" to
                        "SELECT * FROM credit_shown",
                    "SELECT item_id, keyword_id FROM shown_keyword" to
                        "SELECT item_id, keyword_id FROM item_keyword_shown",
                )) {
                val shown = sorted(table)
                assertTrue(table, shown.isNotEmpty())
                assertEquals(table, sorted(view), shown)
            }
        }

    @Test fun itemFile() = matches("item_file", ReplicaRows.ITEM_FILE)

    @Test
    fun occasionMember() =
        matches(
            "occasion_member",
            "(SELECT o.id AS occasion_id, i.id AS item_id FROM occasion o CROSS JOIN item i " +
                "WHERE i.id IN (${OccasionsModel.memberIds("o.id")}))",
        )

    @Test fun musicArtist() = matches("music_artist", MusicRows.ARTIST)

    @Test fun musicAlbum() = matches("music_album", MusicRows.ALBUM)

    @Test fun musicSong() = matches("music_song", MusicRows.SONG)

    @Test fun playlistRow() = matches("playlist_row", PlaylistRows.ROW)

    @Test
    fun profileHomeRow() = runBlocking {
        val replica = sample()
        for (profile in profiles) {
            replica.profile = uid(profile)
            for (account in profiles) {
                val (shipped, computed) =
                    replica.read { db ->
                        db.rows(
                            "SELECT kind, enabled FROM profile_home_row WHERE account_id = ? " +
                                "ORDER BY position",
                            idBytes(account),
                        ) {
                            it.getText(0) to (it.getLong(1) == 1L)
                        } to HomeRows.read(db, uid(account)).map { it.kind.value to it.enabled }
                    }
                assertEquals("profile $profile reads $account", shipped, computed)
            }
        }
    }
}

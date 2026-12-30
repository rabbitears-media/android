package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The statements a watch selection resolves its titles with, on a recorded server snapshot. */
class TargetSqlTest {
    private lateinit var file: File
    private lateinit var db: SQLiteConnection

    @Before
    fun setUp() {
        file = File.createTempFile("snapshot", ".sqlite")
        javaClass.getResourceAsStream("/contract/current/snapshot.sqlite")!!.use { input ->
            file.outputStream().use(input::copyTo)
        }
        db = ReplicaFixture.driver.open(file.path)
    }

    @After
    fun tearDown() {
        db.close()
        file.delete()
    }

    private val seen = "IN (SELECT item_id FROM profile_item_open WHERE account_id = ?2)"

    private val accounts
        get() = db.rows("SELECT id FROM account ORDER BY name") { it.getBlob(0) }

    private val items
        get() = db.rows("SELECT id FROM item") { it.getBlob(0) } + ByteArray(16)

    @Test
    fun theCorrelatedTestSelectsExactlyTheRowsTheListTestDid() {
        val kind = "SELECT kind FROM item WHERE id = ?1 AND id $seen"
        val show =
            "SELECT e.id FROM item e JOIN item s ON s.id = e.parent_id WHERE s.parent_id = ?1 " +
                "AND e.kind = 'episode' AND e.id $seen ORDER BY s.season_number, e.episode_number"
        val season =
            "SELECT i.id FROM item i WHERE i.parent_id = ?1 AND i.kind = 'episode' " +
                "AND i.id $seen ORDER BY ${ReplicaSearch.TITLE_ORDER}"
        var visible = 0
        var hidden = 0
        var listed = 0
        for (account in accounts) for (item in items) {
            val read = db.rows(TargetSql.KIND, item, account) { it.getText(0) }
            assertEquals(db.rows(kind, item, account) { it.getText(0) }, read)
            if (read.isNotEmpty()) visible++ else if (item.any { it != 0.toByte() }) hidden++
            for ((old, new) in listOf(show to TargetSql.SHOW, season to TargetSql.SEASON)) {
                val found = db.rows(new, item, account) { it.getBlob(0).toList() }
                assertEquals(db.rows(old, item, account) { it.getBlob(0).toList() }, found)
                listed += found.size
            }
        }
        assertTrue("an item one profile may open", visible > 0)
        assertTrue("a listed item one profile may not open", hidden > 0)
        assertTrue("episodes under a show and a season", listed > 0)
    }

    @Test
    fun eachStatementLooksItsRowUpAndNeverListsTheLibrarysVisibility() {
        for (sql in listOf(TargetSql.KIND, TargetSql.SHOW, TargetSql.SEASON)) {
            val plan =
                db.rows("EXPLAIN QUERY PLAN $sql", ByteArray(16), ByteArray(16)) { it.getText(3) }
            val shown = plan.joinToString("\n")
            assertTrue(shown, plan.none { it.startsWith("LIST SUBQUERY") })
            assertTrue(shown, plan.none { it.startsWith("SCAN item") })
        }
    }
}

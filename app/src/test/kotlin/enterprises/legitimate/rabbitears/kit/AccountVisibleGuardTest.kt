package enterprises.legitimate.rabbitears.kit

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The replica shows its people only through the views [ReplicaPeople] makes over them, and only
 * sync reaches the tables beneath, so no screen shows someone the active profile may not see.
 */
class AccountVisibleGuardTest {
    private val sources = File(Spec.root, "app/src/main/kotlin")

    private val writer = "ReplicaPeople.kt"

    /** The columns of shipped [table] that hold a person's id. */
    private fun personColumns(table: String, columns: Collection<String>): List<String> {
        val ids =
            setOf(
                "account_id",
                "profile_id",
                "owner_id",
                "from_id",
                "to_id",
                "a_id",
                "b_id",
                "adult_id",
            )
        val people = setOf("account", "account_card", "friend_card")
        return columns.filter { it in ids || it.endsWith("_by") || (it == "id" && table in people) }
    }

    @Test
    fun everyShippedColumnHoldingAPersonIsFilteredOrDerived() {
        val views =
            Regex("CREATE VIEW (\\w+)")
                .findAll(resource("v1.sql"))
                .map { it.groupValues[1] }
                .toSet()
        val unguarded = mutableListOf<String>()
        for ((name, columns) in Replica.shipped) {
            val people = personColumns(name, columns)
            if (people.isEmpty()) continue
            val filter = ReplicaPeople.filters[name]
            when {
                name in views -> if (name !in ReplicaPeople.derived) unguarded += name
                filter != null -> {
                    val covered = (filter.rows + filter.blank + filter.zero).toSet()
                    unguarded +=
                        people
                            .filter { it !in covered && filter.only?.startsWith("$it = ") != true }
                            .map { "$name.$it" }
                }
                else -> unguarded += name
            }
        }
        assertTrue("the shipped schema is too small to trust", Replica.shipped.size > 60)
        assertEquals(
            "these hold a person the active profile may not see",
            emptyList<String>(),
            unguarded,
        )
        val tables = Replica.shipped.keys - views
        assertEquals(
            "only a table can be moved behind a view",
            emptyList<String>(),
            ReplicaPeople.filters.keys.filter { it !in tables },
        )
        assertEquals(
            "only a view is derived",
            emptyList<String>(),
            ReplicaPeople.derived.keys.filter { it !in views },
        )
    }

    @Test
    fun onlyTheSyncWriterNamesThePrivatePeopleTables() {
        val files = sources.walk().filter { it.extension == "kt" }.toList()
        assertTrue("the scan found too few files to trust", files.size > 100)
        assertEquals(
            "these name a private people table",
            emptyList<String>(),
            files.filter { it.name != writer && "unfiltered_" in it.readText() }.map { it.name },
        )
        assertEquals(
            "only sync reaches the private names",
            listOf("SyncEngine.kt"),
            files.filter { "ReplicaPeople.stored(" in it.readText() }.map { it.name }.sorted(),
        )
        val filtered = files.single { it.name == writer }.readText()
        for (table in ReplicaPeople.filters.keys) assertTrue(table, "\"$table\"" in filtered)
    }
}

package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection

/**
 * The replica's people as the active profile may see them. Sync writes each table that names a
 * person under a private name; the app reads a view of the table's own name that holds only people
 * `account_visible` pairs with the active profile, so no query, present or future, reads anyone
 * else. This file alone names the private tables, which AccountVisibleGuardTest holds every other
 * source to.
 *
 * A row naming an unseen person in a `rows` column is left out; an unseen person in a `blank`
 * column reads NULL, in a `zero` column the nil id the server sends where schema 1 has no NULL.
 * Each view writes through to its table by INSTEAD OF triggers that keep a column's hidden value
 * unless the write changes it. SQLite has no UPSERT on a view, so a write to one inserts and
 * updates apart.
 *
 * The active profile is the one row of [ACTIVE_TABLE] in the replica file, written by [show]
 * through the replica's one writer, so every connection's views show the same profile. The views
 * live in `main`, which cannot read a TEMP table, and the driver registers no SQL functions.
 */
object ReplicaPeople {
    class Filter(
        val rows: List<String> = emptyList(),
        val blank: List<String> = emptyList(),
        val zero: List<String> = emptyList(),
        /** A further condition a row meets to show. */
        val only: String? = null,
    )

    /** The table holding the active profile's id: one row, or none with no profile active. */
    const val ACTIVE_TABLE = "active_profile"

    /** The active profile's id, or NULL with none, as Apple's `active_profile()` answers. */
    const val ACTIVE = "(SELECT id FROM $ACTIVE_TABLE)"

    /**
     * Who the active profile sees: itself and whom account_visible pairs with it; with no profile
     * active, the household's own profiles.
     */
    val seen =
        "(SELECT $ACTIVE WHERE $ACTIVE IS NOT NULL " +
            "UNION ALL SELECT account_id FROM unfiltered_account_visible WHERE profile_id = $ACTIVE " +
            "UNION ALL SELECT id FROM unfiltered_account WHERE $ACTIVE IS NULL)"

    /** The households of whom the active profile sees. */
    val households =
        "(SELECT household_id FROM unfiltered_household_member WHERE account_id IN $seen " +
            "UNION SELECT household_id FROM unfiltered_account WHERE id IN $seen " +
            "UNION SELECT household_id FROM unfiltered_account_card WHERE id IN $seen)"

    /**
     * The nil id, 00000000-0000-7000-8000-000000000000, which schema 1 sends for an owner where it
     * has none.
     */
    const val NIL_ID = "x'00000000000070008000000000000000'"

    private val editors = listOf("created_by", "modified_by")

    val filters: Map<String, Filter> =
        mapOf(
            "account" to Filter(rows = listOf("id"), blank = editors),
            "account_card" to Filter(rows = listOf("id")),
            "friend_card" to Filter(rows = listOf("id")),
            "account_visible" to
                Filter(rows = listOf("account_id"), only = "profile_id = $ACTIVE"),
            "household" to
                Filter(blank = listOf("adult_id") + editors, only = "id IN $households"),
            "household_member" to Filter(rows = listOf("account_id")),
            "adult_link" to Filter(rows = listOf("a_id", "b_id")),
            "friendship" to Filter(rows = listOf("a_id", "b_id")),
            "friend_request" to Filter(rows = listOf("from_id")),
            "friend_request_in" to Filter(rows = listOf("from_id", "to_id")),
            "friend_request_decline" to Filter(rows = listOf("account_id")),
            "profile_offer" to
                Filter(rows = listOf("profile_id", "from_id"), blank = listOf("to_id") + editors),
            "profile_offer_in" to Filter(rows = listOf("profile_id", "from_id", "to_id")),
            "profile_offer_decline" to Filter(rows = listOf("account_id")),
            "playlist_share" to Filter(rows = listOf("account_id")),
            "watch_state" to Filter(rows = listOf("account_id")),
            "favorite" to Filter(rows = listOf("account_id")),
            "favorite_playlist" to Filter(rows = listOf("account_id")),
            "favorite_collection" to Filter(rows = listOf("account_id")),
            "playlist_progress" to Filter(rows = listOf("account_id")),
            "collection_progress" to Filter(rows = listOf("account_id")),
            "home_row" to Filter(rows = listOf("account_id")),
            "account_allow" to Filter(rows = listOf("account_id")),
            "download" to Filter(blank = listOf("account_id") + editors),
            "playlist" to
                Filter(blank = listOf("owner_id") + editors, zero = listOf("account_id")),
            "playlist_entry" to Filter(blank = editors),
            "station" to Filter(blank = listOf("owner_id") + editors, zero = listOf("account_id")),
            "occasion" to Filter(blank = editors),
        )

    /**
     * Shipped views that name a person, each with the filtered views it reads its people from,
     * which the server's views name in place of their tables; so each shows only whom those show.
     */
    val derived: Map<String, String> =
        mapOf(
            "membership" to "reads account and household_member",
            "playlist_reach" to "reads playlist_share and membership",
            "profile_audience" to "reads account",
            "profile_home_row" to "reads account and home_row",
            "profile_art" to "reads profile_audience",
            "profile_collection_art" to "reads profile_audience",
            "profile_item" to "reads profile_audience and account_allow",
            "profile_item_open" to "reads profile_audience and account_allow",
            "profile_playlist" to "reads profile_audience, playlist and playlist_reach",
            "profile_station" to "reads profile_audience and station",
        )

    /** The name sync writes [table] under. */
    fun stored(table: String) = if (table in filters) "unfiltered_$table" else table

    /** Makes [profile], an id's 16 bytes or null for none, the one the views show. */
    fun show(db: SQLiteConnection, profile: ByteArray?) {
        db.execute("DELETE FROM $ACTIVE_TABLE")
        if (profile != null) db.execute("INSERT INTO $ACTIVE_TABLE VALUES (?)", profile)
    }

    /**
     * Moves each filtered table that is still a table under its private name, then makes its view
     * and triggers; a replica already moved is left as it is. The server's views name the tables,
     * and keep naming them, so they read the filtered views. True when any moved.
     */
    fun install(db: SQLiteConnection): Boolean {
        db.execute("CREATE TABLE IF NOT EXISTS $ACTIVE_TABLE (id BLOB)")
        val tables =
            db.rows("SELECT name FROM sqlite_schema WHERE type = 'table'") { it.getText(0) }.toSet()
        val moving = filters.keys.filter(tables::contains).sorted()
        if (moving.isEmpty()) return false
        db.execute("PRAGMA legacy_alter_table = ON")
        try {
            for (table in moving) db.execute("ALTER TABLE $table RENAME TO ${stored(table)}")
            for (table in moving) view(table, db)
        } finally {
            db.execute("PRAGMA legacy_alter_table = OFF")
        }
        return true
    }

    private fun view(table: String, db: SQLiteConnection) {
        val filter = filters[table] ?: Filter()
        val raw = stored(table)
        val columns =
            db.rows("SELECT name, pk FROM pragma_table_info(?, 'main') ORDER BY cid", raw) {
                it.getText(0) to it.getLong(1)
            }
        val key = columns.filter { it.second > 0 }.sortedBy { it.second }.map { it.first }
        val names = columns.map { it.first }
        val shown =
            names.map { name ->
                when (name) {
                    in filter.blank -> "CASE WHEN $name IN $seen THEN $name END AS $name"
                    in filter.zero ->
                        "CASE WHEN $name IN $seen THEN $name ELSE $NIL_ID END AS $name"
                    else -> name
                }
            }
        val conditions =
            filter.rows.filter(names::contains).map { "($it IS NULL OR $it IN $seen)" } +
                listOfNotNull(filter.only)
        val matchesOld = key.joinToString(" AND ") { "$it = OLD.$it" }
        val kept = names.map { "$it = CASE WHEN NEW.$it IS OLD.$it THEN $it ELSE NEW.$it END" }
        db.execute(
            "CREATE VIEW $table AS SELECT ${shown.joinToString(", ")} FROM $raw" +
                if (conditions.isEmpty()) "" else " WHERE " + conditions.joinToString(" AND ")
        )
        db.execute(
            "CREATE TRIGGER ${table}_insert INSTEAD OF INSERT ON $table BEGIN " +
                "INSERT INTO $raw (${names.joinToString(", ")}) " +
                "VALUES (${names.joinToString(", ") { "NEW.$it" }}); END"
        )
        db.execute(
            "CREATE TRIGGER ${table}_update INSTEAD OF UPDATE ON $table BEGIN " +
                "UPDATE $raw SET ${kept.joinToString(", ")} WHERE $matchesOld; END"
        )
        db.execute(
            "CREATE TRIGGER ${table}_delete INSTEAD OF DELETE ON $table BEGIN " +
                "DELETE FROM $raw WHERE $matchesOld; END"
        )
    }
}

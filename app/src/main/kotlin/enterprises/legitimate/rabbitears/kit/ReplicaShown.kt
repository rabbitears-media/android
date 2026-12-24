package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection

/**
 * What each item shows, under the names the kit reads. A server from 0.59.0 on ships the shown
 * tables; an older one ships only the views they replace, which still answer the same, so a replica
 * without a shown table gets a view of that name over its older view. A snapshot replaces the
 * replica file whole and every server change of release brings one, so a file holds either the
 * server's tables or these views, never a diff for them.
 */
internal object ReplicaShown {
    /**
     * Each shown table by name: the view an older server ships in its place, and a query over it.
     */
    private val over =
        mapOf(
            "shown_metadata" to
                ("item_shown" to
                    "SELECT item_id, provider, provider_id, status, title, overview, " +
                        "release_date, runtime_minutes, content_rating, poster_path, " +
                        "backdrop_path, external_id, poster_from, backdrop_from FROM item_shown"),
            "shown_genre" to
                ("item_genre_shown" to "SELECT item_id, genre_id FROM item_genre_shown"),
            "shown_credit" to ("credit_shown" to "SELECT id AS credit_id FROM credit_shown"),
            "shown_keyword" to
                ("item_keyword_shown" to "SELECT item_id, keyword_id FROM item_keyword_shown"),
        )

    /**
     * Makes each view [db] lacks the table of and holds the older view for; a name it holds, either
     * way, is left as it is, and a replica holding neither fails its launch check.
     */
    fun install(db: SQLiteConnection) {
        val held = db.rows("SELECT name FROM main.sqlite_schema") { it.getText(0) }.toSet()
        for ((name, source) in over) {
            val (older, query) = source
            if (name !in held && older in held) db.execute("CREATE VIEW $name AS $query")
        }
    }
}

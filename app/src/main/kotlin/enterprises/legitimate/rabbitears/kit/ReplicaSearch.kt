package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection

/**
 * Search over the replica as the server's search matches: a case-insensitive substring of a movie's
 * or show's parsed or shown title, or of an episode's shown title, or of a person's name; those
 * starting with the query first, then by title. The full-text tables live in the replica file only,
 * built when a snapshot is adopted and kept by each diff. They narrow the candidates; the server's
 * own `instr(lower(…))` test decides, so non-ASCII case folds as on the server. They index music's
 * and YouTube's titles too, which narrow those listings' matches.
 *
 * Each full-text row's rowid is kept against its item or person in a `…_key` table, so a diff
 * deletes a row by rowid, where its unindexed id column could only be scanned. A replica that holds
 * the full-text tables without the key tables is from a build before them, and [install] indexes it
 * again.
 */
object ReplicaSearch {
    /** Trigrams match any substring of three code points or more. */
    private const val SHORTEST = 3

    /** Changed ids re-indexed per statement. */
    private const val CHUNK = 500

    /** The kinds whose titles are searched: the catalog's, music's and YouTube's. */
    private const val KINDS =
        "('movie', 'show', 'episode', 'artist', 'album', 'song', 'video', 'channel')"

    private fun marks(ids: List<Any?>) = ids.joinToString(", ") { "?" }

    /** Keys and indexes the items of [ids], or all. */
    private fun indexItems(db: SQLiteConnection, ids: List<Any?>? = null) {
        val args = ids.orEmpty().toTypedArray()
        val and = ids?.let { " AND i.id IN (${marks(it)})" }.orEmpty()
        val where = ids?.let { " WHERE k.item_id IN (${marks(it)})" }.orEmpty()
        db.execute(
            "INSERT INTO fts_item_key(item_id) SELECT i.id FROM item i WHERE i.kind IN $KINDS$and",
            *args,
        )
        db.execute(
            "INSERT INTO fts_item(rowid, item_id, parsed_title, title) " +
                "SELECT k.fts_rowid, i.id, i.parsed_title, s.title FROM fts_item_key k " +
                "JOIN item i ON i.id = k.item_id " +
                "LEFT JOIN shown_metadata s ON s.item_id = i.id$where",
            *args,
        )
    }

    /** Keys and indexes the people of [ids], or all. */
    private fun indexPeople(db: SQLiteConnection, ids: List<Any?>? = null) {
        val args = ids.orEmpty().toTypedArray()
        val where = ids?.let { " WHERE p.id IN (${marks(it)})" }.orEmpty()
        val keyed = ids?.let { " WHERE k.person_id IN (${marks(it)})" }.orEmpty()
        db.execute("INSERT INTO fts_person_key(person_id) SELECT p.id FROM person p$where", *args)
        db.execute(
            "INSERT INTO fts_person(rowid, person_id, name) SELECT k.fts_rowid, p.id, p.name " +
                "FROM fts_person_key k JOIN person p ON p.id = k.person_id$keyed",
            *args,
        )
    }

    /** Takes [ids] out of [table] by rowid, through [keys], and out of [keys]. */
    private fun unindex(
        db: SQLiteConnection,
        table: String,
        keys: String,
        column: String,
        ids: List<Any?>,
    ) {
        val args = ids.toTypedArray()
        db.execute(
            "DELETE FROM $table WHERE rowid IN (SELECT fts_rowid FROM $keys WHERE $column IN (${marks(ids)}))",
            *args,
        )
        db.execute("DELETE FROM $keys WHERE $column IN (${marks(ids)})", *args)
    }

    /**
     * What an item sorts by: a movie or show its sort title, else, where the server sent none, the
     * title shown; anything else its parsed title.
     */
    internal const val TITLE_ORDER =
        "CASE WHEN i.kind IN ('movie', 'show') THEN COALESCE(i.sort_title, " +
            "(SELECT st.title FROM shown_metadata st WHERE st.item_id = i.id), i.parsed_title) " +
            "ELSE i.parsed_title END COLLATE NOCASE, i.season_number, i.episode_number, i.id"

    fun build(db: SQLiteConnection) {
        db.execute(
            "CREATE VIRTUAL TABLE fts_item USING fts5(item_id UNINDEXED, parsed_title, title, " +
                "tokenize = 'trigram', content = '', contentless_delete = 1, contentless_unindexed = 1)",
        )
        db.execute(
            "CREATE VIRTUAL TABLE fts_person USING fts5(person_id UNINDEXED, name, " +
                "tokenize = 'trigram', content = '', contentless_delete = 1, contentless_unindexed = 1)",
        )
        db.execute(
            "CREATE TABLE fts_item_key(fts_rowid INTEGER PRIMARY KEY, item_id BLOB NOT NULL UNIQUE)",
        )
        db.execute(
            "CREATE TABLE fts_person_key(fts_rowid INTEGER PRIMARY KEY, person_id BLOB NOT NULL UNIQUE)",
        )
        indexItems(db)
        indexPeople(db)
    }

    /**
     * Indexes a replica whose full-text tables lack their key tables again; nothing else is lost.
     */
    fun install(db: SQLiteConnection) {
        val held =
            db.rows("SELECT name, sql FROM main.sqlite_schema WHERE sql IS NOT NULL") {
                it.getText(0) to it.getText(1)
            }
        val virtual = held.any { (name, sql) ->
            name == "fts_item" && sql.startsWith("CREATE VIRTUAL")
        }
        if (!virtual || held.any { it.first == "fts_item_key" }) return
        // Dropping a contentless_delete table leaves its `_content` shadow table behind.
        for (table in listOf("fts_item", "fts_person")) {
            db.execute("DROP TABLE $table")
            db.execute("DROP TABLE IF EXISTS ${table}_content")
        }
        build(db)
    }

    /**
     * Re-indexes after a diff. [changed] holds, by table, the first key part of each row written or
     * deleted. A server from 0.59.0 on sends what an item shows as shown_metadata, and a change of
     * its metadata settings as a snapshot, which [build]s. An older one sends only item_metadata,
     * and a settings change as server_info, which can change every shown title.
     */
    fun update(db: SQLiteConnection, changed: Map<String, List<Any?>>) {
        if (changed["server_info"] != null) {
            db.execute("DELETE FROM fts_item")
            db.execute("DELETE FROM fts_item_key")
            indexItems(db)
        } else {
            val items =
                changed["item"].orEmpty() +
                    changed["item_metadata"].orEmpty() +
                    changed["shown_metadata"].orEmpty()
            for (ids in chunks(items)) {
                unindex(db, "fts_item", "fts_item_key", "item_id", ids)
                indexItems(db, ids)
            }
        }
        for (ids in chunks(changed["person"].orEmpty())) {
            unindex(db, "fts_person", "fts_person_key", "person_id", ids)
            indexPeople(db, ids)
        }
    }

    private fun chunks(ids: List<Any?>): List<List<Any?>> =
        ids.distinctBy { (it as? ByteArray)?.toList() ?: it }.chunked(CHUNK)

    /** A [limit] that keeps every match. */
    const val ALL = Int.MAX_VALUE

    /**
     * The first [limit] movies, shows and episodes each, mixed, in the server's order for search;
     * only those [profile] browses when it is given.
     */
    fun items(
        query: String,
        db: SQLiteConnection,
        profile: ByteArray? = null,
        limit: Int = ALL,
    ): List<String> {
        val browsed =
            if (profile == null) ""
            else
                "AND EXISTS (SELECT 1 FROM profile_item bv WHERE bv.account_id = ?3 " +
                    "AND bv.item_id = i.id) "
        return db.rows(
            "SELECT id FROM (SELECT i.id, ROW_NUMBER() OVER (PARTITION BY i.kind ORDER BY " +
                "NOT (instr(lower(i.parsed_title), lower(?1)) = 1 " +
                "OR instr(lower(COALESCE(s.title, '')), lower(?1)) = 1), $TITLE_ORDER) AS n " +
                "FROM item i LEFT JOIN shown_metadata s ON s.item_id = i.id " +
                "WHERE i.kind IN ('movie', 'show', 'episode') $browsed" +
                "AND ${candidates("fts_item", "item_id", "i.id", query)} (?1 = '' " +
                "OR i.kind IN ('movie', 'show') AND instr(lower(i.parsed_title), lower(?1)) > 0 " +
                "OR i.kind IN ('movie', 'show', 'episode') AND instr(lower(s.title), lower(?1)) > 0)) " +
                "WHERE n <= ?4 ORDER BY n",
            *arguments(query, profile, limit),
        ) {
            Uid.text(it.getBlob(0))
        }
    }

    /**
     * The first [limit] people matching, prefixes first; only those [profile] meets when it is
     * given.
     */
    fun people(
        query: String,
        db: SQLiteConnection,
        profile: ByteArray? = null,
        limit: Int = ALL,
    ): List<String> {
        val join = if (profile == null) "" else "JOIN profile_audience a ON a.account_id = ?3 "
        val met = if (profile == null) "" else "${CatalogModel.PEOPLE_SEEN} AND "
        return db.rows(
            "SELECT p.id FROM person p $join" +
                "WHERE $met${candidates("fts_person", "person_id", "p.id", query)} " +
                "instr(lower(p.name), lower(?1)) > 0 " +
                "ORDER BY instr(lower(p.name), lower(?1)) != 1, p.name COLLATE NOCASE, p.id " +
                "LIMIT ?4",
            *arguments(query, profile, limit),
        ) {
            Uid.text(it.getBlob(0))
        }
    }

    /**
     * The rows [table] finds for the query, as a condition on [id]; none for a query too short to
     * hold a trigram, which every row then meets.
     */
    private fun candidates(table: String, key: String, id: String, query: String) =
        if (short(query)) "" else "$id IN (SELECT $key FROM $table WHERE $table MATCH ?2) AND"

    /**
     * A condition, led by AND, narrowing [id] to the indexed items whose title may hold the query
     * bound at [param], which the server's `instr` test still decides; none for no query or one too
     * short to hold a trigram.
     */
    internal fun narrowed(id: String, query: String?, param: String) =
        if (query == null || short(query)) ""
        else
            " AND $id IN (SELECT item_id FROM fts_item WHERE fts_item MATCH " +
                "'\"' || replace($param, '\"', '\"\"') || '\"')"

    private fun short(query: String) = query.codePointCount(0, query.length) < SHORTEST

    /**
     * The query, its one FTS5 string, which a trigram table reads as a substring, the profile and
     * the limit, each bound at its number whether the statement names it or not.
     */
    private fun arguments(query: String, profile: ByteArray?, limit: Int): Array<Any?> =
        arrayOf(
            query,
            if (short(query)) null else "\"${query.replace("\"", "\"\"")}\"",
            profile,
            limit,
        )
}

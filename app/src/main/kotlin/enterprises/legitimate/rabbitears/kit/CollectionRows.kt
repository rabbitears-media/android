package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Collection
import enterprises.legitimate.rabbitears.api.models.Item

/** TMDB's movie collections as the server answers them to the active profile for the same rows. */
internal object CollectionRows {
    private const val RELEASED =
        "COALESCE((SELECT md.release_date FROM shown_metadata md WHERE md.item_id = item.id), " +
            "CAST(item.parsed_year AS TEXT))"

    /**
     * collection.Order over item: by release date (a bare year before full dates of that year,
     * undated last), then sort title.
     */
    val ORDER =
        "$RELEASED IS NULL, $RELEASED, ${ReplicaRows.sortTitle("item")} COLLATE NOCASE, item.id"

    /**
     * The [column] profile_collection_art names for collection `c` as the profile [me] is shown it.
     */
    fun art(column: String, me: String) =
        "(SELECT $column FROM profile_collection_art WHERE account_id = $me AND collection_id = c.id)"

    /**
     * `unwatched_count` and `in_progress` of collection `c` for the profile [me], as
     * collection.Repo.Watch counts them: over its movies the profile browses, those it has not
     * watched and whether any has a resume position.
     */
    fun watch(me: String): String {
        val browsed =
            "FROM collection_movie cm WHERE cm.collection_id = c.id " +
                "AND cm.item_id IN (SELECT item_id FROM profile_item WHERE account_id = $me)"
        return "(SELECT COUNT(*) $browsed AND NOT EXISTS (SELECT 1 FROM watch_state w " +
            "WHERE w.account_id = $me AND w.item_id = cm.item_id AND w.watched = 1)) AS unwatched_count, " +
            "EXISTS (SELECT 1 $browsed AND EXISTS (SELECT 1 FROM watch_state w " +
            "WHERE w.account_id = $me AND w.item_id = cm.item_id AND w.position_ms > 0)) AS in_progress"
    }

    /**
     * The collections the profile browses, by name, as listCollections: those holding two or more
     * while metadata comes from TMDB; a kid, or an adult hiding kids' content, sees none holding
     * nothing it may see. [holding] keeps those holding it, as getItem names them, for a movie the
     * profile may open.
     */
    fun list(
        db: SQLiteConnection,
        profile: String,
        only: String? = null,
        holding: String? = null,
    ): List<Collection> {
        val seen =
            "(SELECT COUNT(*) FROM collection_movie cm WHERE cm.collection_id = c.id " +
                "AND ${PlaylistRows.seen("cm.item_id")})"
        return db.rows(
                "SELECT c.*, $seen AS movie_count, ${watch("?1")}, " +
                    "${art("poster_url", "?1")} AS poster_url, ${art("backdrop_url", "?1")} AS backdrop_url " +
                    "FROM collection c, (SELECT browse_mode AS mode FROM profile_audience WHERE account_id = ?1) a " +
                    "WHERE ${ReplicaRows.USES_REMOTE} " +
                    "AND (SELECT COUNT(*) FROM collection_movie n WHERE n.collection_id = c.id) >= 2 " +
                    "AND (a.mode = 0 OR $seen > 0) " +
                    "AND (?2 IS NULL OR c.id = ?2) " +
                    "AND (?3 IS NULL OR EXISTS (SELECT 1 FROM collection_movie x " +
                    "WHERE x.collection_id = c.id AND x.item_id = ?3) " +
                    "AND EXISTS (SELECT 1 FROM profile_item_open o JOIN item om ON om.id = o.item_id " +
                    "WHERE o.account_id = ?1 AND o.item_id = ?3 AND om.kind = 'movie')) " +
                    "ORDER BY c.name COLLATE NOCASE, c.id",
                ReplicaRows.id(profile),
                only?.let(ReplicaRows::id),
                holding?.let(ReplicaRows::id),
            ) {
                it.row()
            }
            .map { collection(it, (it["movie_count"] as Long).toInt()) }
    }

    /** The [WatchStep] of the movies each collection holds that the profile browses, by id. */
    fun steps(db: SQLiteConnection, profile: String): Map<String, WatchStep> =
        db.rows(
                "SELECT cm.collection_id, COUNT(*), " +
                    "COALESCE(SUM(w.watched = 1), 0), " +
                    "COALESCE(MAX(w.position_ms > 0), 0) " +
                    "FROM collection_movie cm " +
                    "LEFT JOIN watch_state w ON w.item_id = cm.item_id AND w.account_id = ?1 " +
                    "WHERE cm.item_id $BROWSED_BY GROUP BY cm.collection_id",
                ReplicaRows.id(profile),
                ReplicaRows.id(profile),
            ) {
                Uid.text(it.getBlob(0)) to
                    WatchStep.container(
                        it.getLong(1).toInt(),
                        it.getLong(2).toInt(),
                        it.getLong(3) == 1L,
                    )
            }
            .toMap()

    /**
     * The collection's movies the profile browses, in collection order, as listCollectionMovies
     * answers.
     */
    fun movies(db: SQLiteConnection, profile: String, id: String): List<Item> {
        val ids =
            db.rows(
                "SELECT item.id FROM collection_movie cm JOIN item ON item.id = cm.item_id " +
                    "WHERE cm.collection_id = ? AND item.id $BROWSED_BY ORDER BY $ORDER",
                ReplicaRows.id(id),
                ReplicaRows.id(profile),
            ) {
                Uid.text(it.getBlob(0))
            }
        return ReplicaRows.items(db, ids, profile)
    }

    /**
     * The collections by id, whoever may see them, counting no movies, with the watch and art
     * [profile] is shown, for a playlist entry to fill in.
     */
    fun collections(
        db: SQLiteConnection,
        ids: List<ByteArray>,
        profile: ByteArray,
    ): Map<String, Collection> =
        db.rows(
                "SELECT c.*, ${watch("?1")}, ${art("poster_url", "?1")} AS poster_url, " +
                    "${art("backdrop_url", "?1")} AS backdrop_url " +
                    "FROM collection c WHERE ${ReplicaRows.inIds("c.id", "?2")}",
                profile,
                ReplicaRows.json(ids.map(Uid::text)),
            ) {
                collection(it.row(), 0)
            }
            .associateBy { it.id }

    /** A row with [watch]'s columns, holding [count] movies. */
    fun collection(row: Map<String, Any?>, count: Int) =
        Collection(
                id = Uid.text(row["id"] as ByteArray),
                tmdbId = row["tmdb_id"] as Long,
                name = row["name"] as String,
                movieCount = count,
                unwatchedCount = (row["unwatched_count"] as Long).toInt(),
                inProgress = row["in_progress"] == 1L,
                createdAt = ReplicaRows.instant(row["created_at"] as Long),
                modifiedAt = ReplicaRows.instant(row["modified_at"] as Long),
                overview = (row["overview"] as String?)?.takeIf { it.isNotEmpty() },
                posterUrl = row["poster_url"] as String?,
                backdropUrl = row["backdrop_url"] as String?,
            )
            .let { counted(it, count) }

    /**
     * [c] holding [count] movies, its step over them as the server's toCollection takes it. A
     * playlist entry counts only movies with a file, so [count] may be below the unwatched; at 0
     * with one started the rule divides by zero and the server has no answer, so neither does this.
     */
    fun counted(c: Collection, count: Int): Collection {
        val watched = count - c.unwatchedCount
        return c.copy(
            movieCount = count,
            watchStep =
                if (count == 0 && watched < 0 && c.inProgress) null
                else WatchStep.container(count, watched, c.inProgress).percent,
        )
    }
}

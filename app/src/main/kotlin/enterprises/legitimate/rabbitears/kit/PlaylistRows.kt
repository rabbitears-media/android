package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.LibraryKind
import enterprises.legitimate.rabbitears.api.models.MusicAlbum
import enterprises.legitimate.rabbitears.api.models.MusicArtist
import enterprises.legitimate.rabbitears.api.models.Playlist
import enterprises.legitimate.rabbitears.api.models.PlaylistAccess
import enterprises.legitimate.rabbitears.api.models.PlaylistEntry
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistPlayOrderItem

/**
 * Playlists, their entries and play order as the server answers them to the active profile for the
 * same rows. Totals count only the play order's rows the profile may see, as playlist.Repo's
 * visible clause does.
 */
internal object PlaylistRows {
    /** Sync schema 1's id of an owner the household may not see, which names no row. */
    const val NOBODY = "00000000-0000-7000-8000-000000000000"

    private fun edition(item: String) = ActionQueue.defaultEdition(item)

    /** A song's keys within its album: disc, numbered tracks first by number, then title. */
    private const val TRACK =
        "COALESCE(s.disc_number, 1), s.track_number IS NULL, s.track_number, " +
            "COALESCE(s.sort_title, s.parsed_title)"

    /** An artist's song's keys: its album newest first, the undated last, then [TRACK]. */
    private const val ALBUM_TRACK =
        "al.parsed_year IS NULL, -al.parsed_year, COALESCE(al.sort_title, al.parsed_title), al.id, " +
            TRACK

    /**
     * Each playlist's play order, a row per item each entry stands for, as `playlist_id`, `seq`
     * from 0, `entry_id`, `item_id`, `edition_id` and `runtime_ms`: entries by rank, and within one
     * a show's episodes by season, specials last, a season's by number, a channel's videos by
     * publish date, the unpublished last, an album's songs by track, an artist's albums' songs then
     * its songs on others' albums, newest album first, and a collection's movies by release. An
     * item plays its entry's edition, else its default one; a row whose edition has no file is left
     * out.
     */
    private fun row(entries: String) =
        "(SELECT pe.playlist_id, ROW_NUMBER() OVER (PARTITION BY pe.playlist_id ORDER BY x.pos, " +
            "x.entry_id, x.k1, x.k2, x.k3 COLLATE NOCASE, x.k4, x.k5, x.k6, x.k7, " +
            "x.k8 COLLATE NOCASE, x.item_id) - 1 AS seq, x.entry_id, x.item_id, x.edition_id, " +
            "${ActionQueue.runtimeOf("x.edition_id")} AS runtime_ms FROM (" +
            "SELECT e.id AS entry_id, e.rank AS pos, i.id AS item_id, " +
            "COALESCE(e.edition_id, ${edition("i.id")}) AS edition_id, 0 AS k1, 0 AS k2, '' AS k3, " +
            "0 AS k4, 0 AS k5, 0 AS k6, 0 AS k7, '' AS k8 FROM $entries e " +
            "CROSS JOIN item i ON i.id = e.item_id " +
            "WHERE i.kind IN ('movie', 'episode', 'song', 'video') " +
            "UNION ALL SELECT e.id, e.rank, v.id, ${edition("v.id")}, yv.published_at IS NULL, " +
            "COALESCE(yv.published_at, 0), '', v.added_at, 0, 0, 0, '' FROM $entries e " +
            "CROSS JOIN item v ON v.parent_id = e.item_id AND v.kind = 'video' " +
            "LEFT JOIN item_metadata yv ON yv.item_id = v.id " +
            "UNION ALL SELECT e.id, e.rank, ep.id, ${edition("ep.id")}, " +
            "COALESCE(se.season_number, 0) = 0, se.season_number, '', se.id, 0, 0, " +
            "ep.episode_number, '' FROM $entries e " +
            "CROSS JOIN item se ON se.parent_id = e.item_id AND se.kind = 'season' " +
            "CROSS JOIN item ep ON ep.parent_id = se.id AND ep.kind = 'episode' " +
            "UNION ALL SELECT e.id, e.rank, ep.id, ${edition("ep.id")}, 0, 0, '', 0, 0, 0, " +
            "ep.episode_number, '' FROM $entries e " +
            "CROSS JOIN item ep ON ep.parent_id = e.item_id AND ep.kind = 'episode' " +
            "UNION ALL SELECT e.id, e.rank, s.id, ${edition("s.id")}, 0, 0, '', 0, $TRACK " +
            "FROM $entries e CROSS JOIN item s ON s.parent_id = e.item_id AND s.kind = 'song' " +
            "UNION ALL SELECT e.id, e.rank, s.id, ${edition("s.id")}, $ALBUM_TRACK " +
            "FROM $entries e " +
            "CROSS JOIN item al ON al.parent_id = e.item_id AND al.kind = 'album' " +
            "CROSS JOIN item s ON s.parent_id = al.id AND s.kind = 'song' " +
            "UNION ALL SELECT e.id, e.rank, s.id, ${edition("s.id")}, $ALBUM_TRACK " +
            "FROM $entries e CROSS JOIN item s ON s.artist_id = e.item_id AND +s.kind = 'song' " +
            "CROSS JOIN item al ON al.id = s.parent_id AND al.parent_id != e.item_id " +
            "UNION ALL SELECT e.id, e.rank, item.id, ${edition("item.id")}, 0, 0, " +
            "COALESCE(COALESCE((SELECT md.release_date FROM shown_metadata md " +
            "WHERE md.item_id = item.id), CAST(item.parsed_year AS TEXT)), '~'), 0, 0, 0, 0, " +
            "item.sort_title FROM $entries e " +
            "CROSS JOIN collection_movie cm ON cm.collection_id = e.collection_id " +
            "CROSS JOIN item ON item.id = cm.item_id" +
            ") x CROSS JOIN playlist_entry pe ON pe.id = x.entry_id WHERE (x.edition_id IS NULL " +
            "OR EXISTS (SELECT 1 FROM edition_file vf WHERE vf.edition_id = x.edition_id)))"

    val ROW = row("playlist_entry")

    /**
     * [ROW] of the playlists whose id satisfies [playlists], a predicate such as `= ?2`, which the
     * entries are cut to before they expand, so a playlist's index finds them and no other
     * playlist's rows are made.
     */
    internal fun rowsOf(playlists: String) =
        row("(SELECT * FROM playlist_entry WHERE playlist_id $playlists)")

    /** Whether the item in [column] is one the profile bound at ?1 may see. */
    fun seen(column: String) = "$column IN (SELECT item_id FROM profile_item WHERE account_id = ?1)"

    /**
     * [seen], for the few rows of one playlist: the view decides each item alone, where [seen]
     * decides every item of the library first.
     */
    internal fun seenAmong(column: String) =
        "EXISTS (SELECT 1 FROM profile_item sv WHERE sv.account_id = ?1 AND sv.item_id = $column)"

    /**
     * Whether the profile bound at [me] may open playlist `p`, as playlist access decides: one
     * profile_playlist lists, or a station's own that it owns or that reaches it.
     */
    fun opens(me: String) =
        "(p.id IN (SELECT playlist_id FROM profile_playlist WHERE account_id = $me) " +
            "OR p.station_owned AND (p.owner_id = $me " +
            "OR p.id IN (SELECT playlist_id FROM playlist_reach WHERE account_id = $me)))"

    /** The playlists profile_playlist lists for the profile, by name, as listPlaylists answers. */
    fun playlists(db: SQLiteConnection, profile: ByteArray): List<Playlist> =
        playlists(
            db,
            profile,
            null,
            "p.id IN (SELECT playlist_id FROM profile_playlist WHERE account_id = ?1)",
        )

    /** A music playlist's id and name, and how many of its rows the profile may see. */
    data class Line(val id: String, val name: String, val count: Int)

    /** [playlists]' music ones, by name, with only what a list of them shows. */
    fun musicLines(db: SQLiteConnection, profile: ByteArray): List<Line> {
        val music =
            "p.kind = 'music' AND p.id IN (SELECT playlist_id FROM profile_playlist " +
                "WHERE account_id = ?1)"
        return db.rows(
            "SELECT p.id, p.name, COALESCE(t.item_count, 0) FROM playlist p LEFT JOIN " +
                "(SELECT r.playlist_id, COUNT(*) AS item_count FROM " +
                "${rowsOf("IN (SELECT p.id FROM playlist p WHERE $music)")} r " +
                "WHERE ${seen("r.item_id")} GROUP BY r.playlist_id) t ON t.playlist_id = p.id " +
                "WHERE $music ORDER BY p.name COLLATE NOCASE, p.id",
            profile,
        ) {
            Line(Uid.text(it.getBlob(0)), it.getText(1), it.getLong(2).toInt())
        }
    }

    /**
     * The [WatchStep] of each playlist profile_playlist lists for the profile but a music one, by
     * id: its play order's rows the profile may see, a title listed twice counted twice. One with
     * no such row is absent.
     */
    fun steps(db: SQLiteConnection, profile: ByteArray): Map<String, WatchStep> =
        db.rows(
                "SELECT r.playlist_id, COUNT(*), COALESCE(SUM(w.watched = 1), 0), " +
                    "COALESCE(MAX(w.position_ms > 0), 0) FROM ${rowsOf("IN (SELECT p.id FROM playlist p " +
                        "WHERE p.kind <> 'music' " +
                        "AND p.id IN (SELECT playlist_id FROM profile_playlist WHERE account_id = ?1))",)} r " +
                    "LEFT JOIN watch_state w ON w.account_id = ?1 AND w.item_id = r.item_id " +
                    "WHERE ${seen("r.item_id")} GROUP BY r.playlist_id",
                profile,
            ) {
                Uid.text(it.getBlob(0)) to
                    WatchStep.container(
                        it.getLong(1).toInt(),
                        it.getLong(2).toInt(),
                        it.getLong(3) == 1L,
                    )
            }
            .toMap()

    /** One playlist the profile may open, as getPlaylist answers; null when it may not. */
    fun playlist(db: SQLiteConnection, profile: ByteArray, id: ByteArray): Playlist? =
        playlists(db, profile, id, "p.id = ?2 AND ${opens("?1")}").firstOrNull()

    private fun playlists(
        db: SQLiteConnection,
        profile: ByteArray,
        id: ByteArray?,
        condition: String,
    ): List<Playlist> {
        val me = Uid.text(profile)
        val seen = if (id == null) ::seen else ::seenAmong
        val rows =
            if (id == null) rowsOf("IN (SELECT p.id FROM playlist p WHERE $condition)")
            else rowsOf("= ?2")
        // One pass over every row, not one for each playlist.
        val totals =
            "SELECT r.playlist_id, COUNT(*) AS item_count, COALESCE(SUM(r.runtime_ms), 0) AS duration_ms, " +
                "COALESCE(SUM(NOT EXISTS (SELECT 1 FROM watch_state w WHERE w.account_id = ?1 " +
                "AND w.item_id = r.item_id AND w.watched = 1)), 0) AS unwatched_count, " +
                "COALESCE(MAX(EXISTS (SELECT 1 FROM watch_state w WHERE w.account_id = ?1 " +
                "AND w.item_id = r.item_id AND w.position_ms > 0)), 0) AS started " +
                "FROM $rows r WHERE ${seen("r.item_id")} GROUP BY r.playlist_id"
        return db.rows(
                "SELECT q.*, ${ReplicaRows.art("poster_url", "q.art_item_id", "?1")} AS poster_url FROM (" +
                    "SELECT p.id, p.owner_id, p.name, p.kind, p.last_played_at, p.created_at, " +
                    "p.modified_at, p.created_by, p.modified_by, " +
                    "CASE WHEN p.owner_id = ?1 THEN 'owner' " +
                    "WHEN (SELECT MAX(ra.access = 'write') FROM playlist_reach ra " +
                    "WHERE ra.playlist_id = p.id AND ra.account_id = ?1) " +
                    "AND (SELECT kind FROM account WHERE id = ?1) <> 'kid' THEN 'write' " +
                    "ELSE 'read' END AS access, " +
                    "EXISTS (SELECT 1 FROM playlist_share s WHERE s.playlist_id = p.id) " +
                    "OR EXISTS (SELECT 1 FROM playlist_household_share s WHERE s.playlist_id = p.id) " +
                    "AS any_share, " +
                    "COALESCE(t.item_count, 0) AS item_count, " +
                    "COALESCE(t.duration_ms, 0) AS duration_ms, " +
                    "COALESCE(t.unwatched_count, 0) AS unwatched_count, " +
                    "COALESCE(t.started, 0) AS started, " +
                    "(SELECT a FROM (SELECT f.rank, f.id, " +
                    "COALESCE(CASE WHEN ${seen("f.item_id")} THEN f.item_id END, " +
                    "(SELECT item.id FROM collection_movie cm JOIN item ON item.id = cm.item_id " +
                    "WHERE cm.collection_id = f.collection_id AND ${seen("item.id")} " +
                    "ORDER BY ${CollectionRows.ORDER} LIMIT 1)) AS a " +
                    "FROM playlist_entry f WHERE f.playlist_id = p.id) " +
                    "WHERE a IS NOT NULL ORDER BY rank, id LIMIT 1) AS art_item_id, " +
                    "(SELECT c.id FROM cover c WHERE c.playlist_id = p.id AND (c.item_id IS NULL " +
                    "OR EXISTS (SELECT 1 FROM playlist_entry ce " +
                    "WHERE ce.playlist_id = p.id AND ce.item_id = c.item_id) " +
                    "AND ${seen("c.item_id")})) AS cover_id, " +
                    "(SELECT c.name FROM ${ReplicaRows.visibleCard("?1", "p.owner_id")}) AS owner_name, " +
                    "EXISTS (SELECT 1 FROM smart_list l WHERE l.playlist_id = p.id) AS smart " +
                    "FROM playlist p LEFT JOIN ($totals) t ON t.playlist_id = p.id " +
                    "WHERE $condition) q " +
                    "ORDER BY q.name COLLATE NOCASE, q.id",
                *listOfNotNull(profile, id).toTypedArray(),
            ) {
                it.row()
            }
            .mapNotNull { row ->
                val kind =
                    LibraryKind.entries.firstOrNull { it.value == row["kind"] }
                        ?: return@mapNotNull null
                val access =
                    PlaylistAccess.entries.firstOrNull { it.value == row["access"] }
                        ?: return@mapNotNull null
                val owned = access == PlaylistAccess.owner
                val playlistId = Uid.text(row["id"] as ByteArray)
                val count = (row["item_count"] as Long).toInt()
                val unwatched =
                    (row["unwatched_count"] as Long).toInt().takeIf { kind != LibraryKind.music }
                Playlist(
                    id = playlistId,
                    profileId = (row["owner_id"] as ByteArray?)?.let(Uid::text) ?: NOBODY,
                    name = row["name"] as String,
                    access = access,
                    kind = kind,
                    itemCount = count,
                    durationMs = row["duration_ms"] as Long,
                    createdAt = ReplicaRows.instant(row["created_at"] as Long),
                    modifiedAt = ReplicaRows.instant(row["modified_at"] as Long),
                    shared = !owned || row["any_share"] == 1L,
                    smart = row["smart"] == 1L,
                    unwatchedCount = unwatched,
                    watchStep =
                        unwatched?.let {
                            WatchStep.container(count, count - it, row["started"] == 1L).percent
                        },
                    ownerName = if (owned) null else row["owner_name"] as String?,
                    artItemId = (row["art_item_id"] as ByteArray?)?.let(Uid::text),
                    lastPlayedAt = (row["last_played_at"] as Long?)?.let(ReplicaRows::instant),
                    posterUrl = row["poster_url"] as String?,
                    imageUrl =
                        (row["cover_id"] as ByteArray?)?.let {
                            "/api/v2/profiles/$me/playlists/$playlistId/image?v=${Uid.text(it)}"
                        },
                    createdBy = (row["created_by"] as ByteArray?)?.let(Uid::text),
                    modifiedBy = (row["modified_by"] as ByteArray?)?.let(Uid::text),
                )
            }
    }

    /**
     * The playlist's entries in rank order, as listPlaylistEntries answers: positions count every
     * entry, and a kid, or an adult hiding kids' content, gets only those standing for a row it may
     * see.
     */
    fun entries(
        db: SQLiteConnection,
        profile: ByteArray,
        playlist: ByteArray,
    ): List<PlaylistEntry> {
        val totals =
            db.rows(
                    "SELECT r.entry_id, COUNT(*), COALESCE(SUM(r.runtime_ms), 0), " +
                        "COALESCE(SUM(w.watched), 0), COALESCE(MAX(w.position_ms > 0), 0), " +
                        "COALESCE(MAX(w.position_ms), 0), " +
                        "MAX(${ActionQueue.runtimeOf("COALESCE(w.edition_id, ${edition("r.item_id")})")}) " +
                        "FROM ${rowsOf("= ?2")} r LEFT JOIN watch_state w ON w.account_id = ?1 " +
                        "AND w.item_id = r.item_id " +
                        "WHERE ${seenAmong("r.item_id")} GROUP BY r.entry_id",
                    profile,
                    playlist,
                ) {
                    Uid.text(it.getBlob(0)) to
                        EntryRows(
                            count = it.getLong(1).toInt(),
                            durationMs = it.getLong(2),
                            watched = it.getLong(3).toInt(),
                            started = it.getLong(4) == 1L,
                            positionMs = it.getLong(5),
                            runtimeMs = if (it.isNull(6)) null else it.getLong(6),
                        )
                }
                .toMap()
        val narrowed =
            db.rows("SELECT browse_mode FROM profile_audience WHERE account_id = ?", profile) {
                    it.getLong(0)
                }
                .firstOrNull() != 0L
        val rows =
            db.rows(
                    "SELECT e.id, e.playlist_id, e.item_id, e.collection_id, e.edition_id, e.rank, " +
                        "e.added_at, e.created_at, e.modified_at, e.created_by, e.modified_by, i.kind, " +
                        "ROW_NUMBER() OVER (ORDER BY e.rank, e.id) - 1 AS position " +
                        "FROM playlist_entry e LEFT JOIN item i ON i.id = e.item_id " +
                        "WHERE e.playlist_id = ? ORDER BY e.rank, e.id",
                    playlist,
                ) {
                    it.row()
                }
                .filter { !narrowed || totals[Uid.text(it["id"] as ByteArray)] != null }
        val itemIds = rows.mapNotNull { it["item_id"] as ByteArray? }
        val items = catalogItems(db, profile, itemIds)
        val songs = MusicRows.songsById(db, Uid.text(profile), itemIds.map(Uid::text))
        val albums = albums(db, profile, itemIds)
        val artists = artists(db, profile, itemIds)
        val videos = YouTubeRows.videos(db, Uid.text(profile), itemIds.map(Uid::text))
        val collections =
            CollectionRows.collections(
                db,
                rows.mapNotNull { it["collection_id"] as ByteArray? },
                profile,
            )
        return rows.mapNotNull { row ->
            val id = Uid.text(row["id"] as ByteArray)
            val total = totals[id] ?: EntryRows()
            val entry =
                PlaylistEntry(
                    id = id,
                    playlistId = Uid.text(row["playlist_id"] as ByteArray),
                    position = (row["position"] as Long).toInt(),
                    kind = PlaylistEntryKind.movie,
                    itemCount = total.count,
                    durationMs = total.durationMs,
                    addedAt = ReplicaRows.instant(row["added_at"] as Long),
                    createdAt = ReplicaRows.instant(row["created_at"] as Long),
                    modifiedAt = ReplicaRows.instant(row["modified_at"] as Long),
                    rank = row["rank"] as String?,
                    createdBy = (row["created_by"] as ByteArray?)?.let(Uid::text),
                    modifiedBy = (row["modified_by"] as ByteArray?)?.let(Uid::text),
                )
            (row["collection_id"] as ByteArray?)?.let { collectionId ->
                // One the replica lacks is gone, and the server's cascade takes its entries.
                val collection = collections[Uid.text(collectionId)] ?: return@mapNotNull null
                return@mapNotNull entry.copy(
                    kind = PlaylistEntryKind.collection,
                    collectionId = collection.id,
                    collection = CollectionRows.counted(collection, total.count),
                    watchStep = total.step(PlaylistEntryKind.collection),
                )
            }
            val itemBytes = row["item_id"] as ByteArray? ?: return@mapNotNull null
            val kind =
                PlaylistEntryKind.entries.firstOrNull { it.value == row["kind"] }
                    ?: return@mapNotNull null
            val itemId = Uid.text(itemBytes)
            val edition = row["edition_id"] as ByteArray?
            val named =
                entry.copy(
                    itemId = itemId,
                    kind = kind,
                    editionId = edition?.let(Uid::text),
                    editionName = edition?.let { Editions.name(it, itemBytes, db) },
                    watchStep = total.step(kind),
                )
            when (kind) {
                PlaylistEntryKind.song -> named.copy(song = songs[itemId])
                PlaylistEntryKind.album -> named.copy(album = albums[itemId])
                PlaylistEntryKind.artist -> named.copy(artist = artists[itemId])
                PlaylistEntryKind.video -> named.copy(video = videos[itemId])
                PlaylistEntryKind.channel ->
                    named.copy(
                        channel =
                            YouTubeRows.channels(db, Uid.text(profile), id = itemId).firstOrNull(),
                    )
                PlaylistEntryKind.unknown_default_open_api -> named
                else -> named.copy(item = items[itemId]?.first, show = items[itemId]?.second)
            }
        }
    }

    /**
     * An entry's rows of the play order the profile may see and its watch state of them: how many
     * are watched, whether any has a resume position, and the furthest position with the runtime it
     * is a share of, which describe a lone row.
     */
    private data class EntryRows(
        val count: Int = 0,
        val durationMs: Long = 0,
        val watched: Int = 0,
        val started: Boolean = false,
        val positionMs: Long = 0,
        val runtimeMs: Long? = null,
    ) {
        /**
         * The step of an entry of [kind], as the server's entryStep: none for music, a title's own,
         * else a container's over its rows, watched with none.
         */
        fun step(kind: PlaylistEntryKind): Int? =
            when {
                kind in MUSIC -> null
                kind in TITLES && count > 0 ->
                    WatchStep.title(watched > 0, positionMs, runtimeMs).percent
                else -> WatchStep.container(count, watched, started).percent
            }
    }

    private val MUSIC =
        setOf(PlaylistEntryKind.song, PlaylistEntryKind.album, PlaylistEntryKind.artist)
    private val TITLES =
        setOf(PlaylistEntryKind.movie, PlaylistEntryKind.episode, PlaylistEntryKind.video)

    /** What playing the playlist plays to the profile, as listPlaylistPlayOrder answers. */
    fun playOrder(
        db: SQLiteConnection,
        profile: ByteArray,
        playlist: ByteArray,
    ): List<PlaylistPlayOrderItem> {
        val rows =
            db.rows(
                "SELECT r.entry_id, r.item_id, i.kind, r.edition_id, r.runtime_ms FROM ${rowsOf("= ?2")} r " +
                    "JOIN item i ON i.id = r.item_id " +
                    "WHERE ${seenAmong("r.item_id")} ORDER BY r.seq",
                profile,
                playlist,
            ) {
                it.row()
            }
        val ids = rows.map { it["item_id"] as ByteArray }
        val songs = MusicRows.songsById(db, Uid.text(profile), ids.map(Uid::text))
        val items = catalogItems(db, profile, ids)
        val videos = YouTubeRows.videos(db, Uid.text(profile), ids.map(Uid::text))
        val names = mutableMapOf<String, String?>()
        return rows.mapNotNull { row ->
            val itemBytes = row["item_id"] as ByteArray
            val itemId = Uid.text(itemBytes)
            val kind =
                PlaylistEntryKind.entries.firstOrNull { it.value == row["kind"] }
                    ?: return@mapNotNull null
            val edition = (row["edition_id"] as ByteArray?)
            val editionId = edition?.let(Uid::text)
            val editionName = edition?.let { e ->
                names.getOrPut(Uid.text(e)) { Editions.name(e, itemBytes, db) }
            }
            val song = songs[itemId]
            val video = videos[itemId]
            val film = song == null && video == null
            PlaylistPlayOrderItem(
                entryId = Uid.text(row["entry_id"] as ByteArray),
                itemId = itemId,
                kind = kind,
                editionId = editionId,
                editionName = editionName,
                durationMs = if (song != null) song.durationMs else row["runtime_ms"] as Long?,
                item = if (film) items[itemId]?.first else null,
                show = if (film) items[itemId]?.second else null,
                song = song,
                video = video,
            )
        }
    }

    /** Movies, shows, seasons and episodes by id, each with the show above a season or episode. */
    private fun catalogItems(
        db: SQLiteConnection,
        profile: ByteArray,
        ids: List<ByteArray>,
    ): Map<String, Pair<Item, Item?>> {
        val shows =
            db.rows(
                    "SELECT i.id, COALESCE((SELECT p.parent_id FROM item p " +
                        "WHERE p.id = i.parent_id AND p.kind = 'season'), i.parent_id) AS show_id " +
                        "FROM item i WHERE i.kind IN ('season', 'episode') " +
                        "AND ${ReplicaRows.inIds("i.id", "?")}",
                    ReplicaRows.json(ids.map(Uid::text)),
                ) {
                    if (it.isNull(1)) null else Uid.text(it.getBlob(0)) to Uid.text(it.getBlob(1))
                }
                .filterNotNull()
                .toMap()
        val items =
            ReplicaRows.items(db, ids.map(Uid::text) + shows.values, Uid.text(profile))
                .associateBy { it.id }
        return items.mapValues { (id, item) -> item to shows[id]?.let(items::get) }
    }

    /** Albums by id, counting every song. */
    fun albums(
        db: SQLiteConnection,
        profile: ByteArray,
        ids: List<ByteArray>,
    ): Map<String, MusicAlbum> {
        val rows =
            db.rows(
                "SELECT al.id, al.library_id, al.parent_id, al.parsed_title, al.parsed_year, " +
                    "al.added_at, ma.artist_name, ma.song_count, ma.duration_ms, ma.lossless, " +
                    "${MusicRows.lastPlayed("al.id", "?1")}, " +
                    "${ReplicaRows.art("poster_url", "al.id", "?1")} AS poster_url " +
                    "FROM ${MusicRows.ALBUM} ma JOIN item al ON al.id = ma.item_id " +
                    "WHERE ${ReplicaRows.inIds("ma.item_id", "?2")}",
                profile,
                ReplicaRows.json(ids.map(Uid::text)),
            ) {
                it.row()
            }
        val extras = MusicRows.extras(db, rows)
        return rows
            .map { MusicRows.album(it, extras[Uid.text(it["id"] as ByteArray)]) }
            .associateBy { it.id }
    }

    /** Artists by id, counting every album and song. */
    fun artists(
        db: SQLiteConnection,
        profile: ByteArray,
        ids: List<ByteArray>,
    ): Map<String, MusicArtist> {
        val rows =
            db.rows(
                "SELECT a.id, a.library_id, a.parsed_title, a.sort_title, a.added_at, " +
                    "mr.album_count, mr.song_count, " +
                    "${ReplicaRows.art("poster_url", "a.id", "?1")} AS poster_url " +
                    "FROM ${MusicRows.ARTIST} mr JOIN item a ON a.id = mr.item_id " +
                    "WHERE ${ReplicaRows.inIds("mr.item_id", "?2")}",
                profile,
                ReplicaRows.json(ids.map(Uid::text)),
            ) {
                it.row()
            }
        val extras = MusicRows.extras(db, rows)
        return rows
            .map { MusicRows.artist(it, extras[Uid.text(it["id"] as ByteArray)]) }
            .associateBy { it.id }
    }
}

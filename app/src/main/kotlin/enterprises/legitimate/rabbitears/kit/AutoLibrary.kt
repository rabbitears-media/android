package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.LibraryKind
import enterprises.legitimate.rabbitears.api.models.StationStatus
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/**
 * Android Auto's browse tree for one profile, read from the replica as CarPlay's lists are:
 * Recently played, Playlists, Albums and the music stations on the air. A folder opens; an album or
 * playlist plays and a station tunes in.
 */
class AutoLibrary(
    private val replica: Replica,
    private val profileId: String,
    private val stations: StationsModel,
    scope: CoroutineScope,
) {
    /**
     * Moves with each commit to the library, the playlists or the household, whose account rows say
     * what the profile may open; each ends what [kept] holds.
     */
    private val moves = AtomicInteger()

    private val kept = ConcurrentHashMap<String, Pair<Int, List<Node>>>()

    private val watching =
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            replica.changes.collect { if (it.group in WATCHED) moves.incrementAndGet() }
        }

    /** Stops following the replica, once this library is replaced. */
    fun close() = watching.cancel()

    /** The nodes of [parent], read again only after the library or the playlists changed. */
    private suspend fun kept(parent: String, read: suspend () -> List<Node>): List<Node> {
        val at = moves.get()
        kept[parent]?.let { (movedAt, nodes) -> if (movedAt == at) return nodes }
        return read().also { kept[parent] = at to it }
    }

    /** A folder's [id] is one of the constants here; a playable one is `kind:uuid`. */
    data class Node(val id: String, val title: String, val subtitle: String? = null) {
        val playable
            get() = ':' in id
    }

    suspend fun children(parent: String): List<Node> =
        when (parent) {
            ROOT -> FOLDERS
            RECENT ->
                replica.read { db ->
                    MusicRows.recent(db, profileId, RECENT_LIMIT).mapNotNull { recent ->
                        recent.album?.let { album(it.id, it.title, it.artistName) }
                            ?: recent.playlist?.let {
                                Node(
                                    "$PLAYLIST:${it.id}",
                                    it.name,
                                    "Playlist · ${Format.plural(it.itemCount, "song")}",
                                )
                            }
                    }
                }
            PLAYLISTS ->
                kept(PLAYLISTS) {
                    replica.read { db ->
                        PlaylistRows.musicLines(db, ReplicaRows.id(profileId)).map {
                            Node("$PLAYLIST:${it.id}", it.name, Format.plural(it.count, "song"))
                        }
                    }
                }
            ALBUMS ->
                kept(ALBUMS) {
                    replica.read { db ->
                        MusicRows.albumLines(db, profileId).map {
                            album(it.id, it.title, it.artistName)
                        }
                    }
                }
            STATIONS -> {
                // Unread is an error in the car, as for the other folders, not an empty list.
                if (!stations.load(LibraryKind.music))
                    throw stations.error?.let(::AppError) ?: Replica.Failure.Empty
                stations
                    .of(LibraryKind.music)
                    .filter { it.onAir.status == StationStatus.on_air }
                    .map {
                        // On the air, a music station's caption names no time, so no zone shows.
                        val caption = Stations.caption(it.onAir, it.kind, ZoneId.systemDefault())
                        Node("$STATION:${it.id}", it.name, caption.first())
                    }
            }
            else -> emptyList()
        }

    /**
     * Plays [id]'s album or playlist, or tunes in to its station; false when it is none of those.
     */
    suspend fun play(id: String, player: MusicPlayer): Boolean {
        val kind = id.substringBefore(':', "")
        val key = id.substringAfter(':')
        val bytes = runCatching { ReplicaRows.id(key) }.getOrNull() ?: return false
        when (kind) {
            ALBUM -> {
                val (album, songs) =
                    replica.read { db ->
                        val filter = MusicRows.Filter(id = key)
                        MusicRows.albums(db, profileId, filter).first.firstOrNull() to
                            MusicRows.songs(
                                    db,
                                    profileId,
                                    MusicRows.Filter(albumId = key, limit = MusicRows.Filter.ALL),
                                )
                                .first
                    }
                if (album == null || songs.isEmpty()) return false
                player.play(songs, source = album.title)
            }
            PLAYLIST -> {
                val me = ReplicaRows.id(profileId)
                val (playlist, songs) =
                    replica.read { db ->
                        PlaylistRows.playlist(db, me, bytes) to
                            PlaylistRows.playOrder(db, me, bytes).mapNotNull { it.song }
                    }
                if (playlist == null || songs.isEmpty()) return false
                player.play(songs, source = playlist.name, playlistId = playlist.id)
            }
            STATION -> {
                val station = stations.get(key) ?: return false
                val tuner =
                    StationTuner(player.api, station, player.scope, { stations.get(key)?.onAir })
                player.tune(station, tuner)
            }
            else -> return false
        }
        return true
    }

    private fun album(id: String, title: String, artist: String) = Node("$ALBUM:$id", title, artist)

    companion object {
        const val ROOT = "root"
        const val RECENT = "recent"
        const val PLAYLISTS = "playlists"
        const val ALBUMS = "albums"
        const val STATIONS = "stations"

        /**
         * What the car shows in place of the tree when the app at [phase] has none to browse;
         * [mismatch] is the app model's.
         */
        fun unavailable(phase: AppModel.Phase, mismatch: VersionMismatch? = null): String =
            when (phase) {
                AppModel.Phase.SignedOut,
                AppModel.Phase.ChoosingHousehold -> "Sign in to Rabbit Ears on your phone."
                AppModel.Phase.ChoosingProfile ->
                    "Choose who’s watching in Rabbit Ears on your phone."
                AppModel.Phase.Unreachable -> "Rabbit Ears can’t reach your server."
                AppModel.Phase.Mismatched ->
                    mismatch?.let { "${it.title}. ${it.detail}" }
                        ?: "Open Rabbit Ears on your phone to load your library."
                AppModel.Phase.Starting,
                AppModel.Phase.Browsing -> "Open Rabbit Ears on your phone to load your library."
            }

        private const val ALBUM = "album"
        private const val PLAYLIST = "playlist"
        private const val STATION = "station"
        private const val RECENT_LIMIT = 20

        private val WATCHED =
            setOf(Replica.Group.Library, Replica.Group.Playlists, Replica.Group.Household)

        private val FOLDERS =
            listOf(
                Node(RECENT, "Recently played"),
                Node(PLAYLISTS, "Playlists"),
                Node(ALBUMS, "Albums"),
                Node(STATIONS, "Stations"),
            )
    }
}

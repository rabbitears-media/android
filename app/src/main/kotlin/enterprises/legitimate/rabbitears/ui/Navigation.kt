package enterprises.legitimate.rabbitears.ui

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.CatalogModel
import enterprises.legitimate.rabbitears.kit.CollectionsModel
import enterprises.legitimate.rabbitears.kit.DiscoverModel
import enterprises.legitimate.rabbitears.kit.DownloadedFilter
import enterprises.legitimate.rabbitears.kit.Downloads
import enterprises.legitimate.rabbitears.kit.FavoritesModel
import enterprises.legitimate.rabbitears.kit.Filters
import enterprises.legitimate.rabbitears.kit.FriendsModel
import enterprises.legitimate.rabbitears.kit.HomeModel
import enterprises.legitimate.rabbitears.kit.HomeRowsModel
import enterprises.legitimate.rabbitears.kit.MusicModel
import enterprises.legitimate.rabbitears.kit.MusicPlayer
import enterprises.legitimate.rabbitears.kit.MyRequestsModel
import enterprises.legitimate.rabbitears.kit.OccasionsModel
import enterprises.legitimate.rabbitears.kit.PlaylistRun
import enterprises.legitimate.rabbitears.kit.PlaylistsModel
import enterprises.legitimate.rabbitears.kit.ProgressModel
import enterprises.legitimate.rabbitears.kit.Requests
import enterprises.legitimate.rabbitears.kit.RequestsServer
import enterprises.legitimate.rabbitears.kit.StationsModel
import enterprises.legitimate.rabbitears.kit.WatchTogetherInvites
import enterprises.legitimate.rabbitears.kit.WatchTogetherModel
import enterprises.legitimate.rabbitears.kit.YouTubeModel
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/** A screen pushed over the current tab. */
sealed interface Route {
    data class Details(val id: String) : Route

    data object Search : Route

    /** Search over YouTube's video titles, which the YouTube tab's Search opens. */
    data object YouTubeSearch : Route

    /**
     * [audioTrackId] is the details screen's pick. [title] names a video, which the catalog does
     * not hold. [run] is the playlist or Shuffle being played, which goes on to its next row and
     * names each row's edition. [editionId] is the edition picked in details; none plays the
     * default. [alone] plays it with nothing after it, as Search does.
     */
    data class Player(
        val itemId: String,
        val startMs: Long = 0,
        val audioTrackId: String? = null,
        val title: String? = null,
        val run: PlaylistRun? = null,
        val editionId: String? = null,
        val alone: Boolean = false,
    ) : Route

    data class Person(val id: String) : Route

    data class Artist(val id: String) : Route

    data class Album(val id: String) : Route

    data class Playlist(val id: String) : Route

    data class Collection(val id: String) : Route

    /** An occasion in season; carries it whole, as its screen shows its name and colors. */
    data class Occasion(val occasion: enterprises.legitimate.rabbitears.api.models.ActiveOccasion) :
        Route

    /** Now playing over everything, with Up next open when [queue]. */
    data class NowPlaying(val queue: Boolean = false) : Route

    data class Channel(val id: String) : Route

    data class Station(val id: String) : Route

    /** A new station starts as [kind], the list it was made from. */
    data class StationEditor(
        val stationId: String? = null,
        val kind: enterprises.legitimate.rabbitears.api.models.LibraryKind? = null,
    ) : Route

    /** Settings' list of sections, or with [section] that section's page. */
    data class Preferences(val section: PreferenceSection? = null) : Route

    /** Account's Password and PIN pages. */
    data object Password : Route

    data object Pin : Route

    data object Friends : Route

    /** Requests' Browse. */
    data object RequestsBrowse : Route

    data object MyRequests : Route

    /** A TMDB title's page in Requests. */
    data class RequestTitle(
        val kind: enterprises.legitimate.rabbitears.api.models.TitleKind,
        val tmdbId: Long,
    ) : Route

    /** This phone's Link a TV. */
    data object LinkTV : Route

    /** Settings' What's new. */
    data object WhatsNew : Route

    /** Settings' Credits. */
    data object Credits : Route

    /** One open-source package's license, which Credits lists; carries it whole. */
    data class License(val library: enterprises.legitimate.rabbitears.kit.OpenSourcePackage) : Route

    /** Settings' Troubleshooting. */
    data object Troubleshooting : Route

    /** Tuned in to a movies or TV station; a music station plays in the music player. */
    data class Tune(val station: enterprises.legitimate.rabbitears.api.models.Station) : Route

    data class Video(val id: String) : Route
}

/** The video player, Now playing and the station player, which show over the tabs. */
val Route.isPlayer: Boolean
    get() = this is Route.Player || this is Route.NowPlaying || this is Route.Tune

/** The screens of Requests, which leave together when Requests turns off. */
val Route.isRequests: Boolean
    get() = this is Route.RequestsBrowse || this is Route.MyRequests || this is Route.RequestTitle

/** The screen shown under a player, or in its place: the top one not a player; null for a tab. */
fun List<Route>.beneathPlayer(): Route? = lastOrNull { !it.isPlayer }

/**
 * Whether a television never shows [this]: the screens of editing stations, friends, the account's
 * password and PIN, linking a TV, and a section's page of Settings, which a television's Settings
 * shows in place.
 */
val Route.hiddenOnTv: Boolean
    get() =
        when (this) {
            is Route.StationEditor,
            Route.Friends,
            Route.LinkTV,
            Route.Password,
            Route.Pin -> true
            is Route.Preferences -> section != null
            else -> false
        }

/**
 * The browsing state of one profile: its catalog, music, YouTube, playlists, collections and
 * stations, and the screens pushed over the tabs. [music] is the process's player. [tab] holds the
 * tab shown, so a holder that outlives this navigator opens the next one on it.
 */
class Navigator(
    val app: AppModel,
    val catalog: CatalogModel,
    val music: MusicPlayer? = null,
    downloads: Downloads? = null,
    tab: MutableState<Tab> = mutableStateOf(Tab.Home),
    /** On a television: no downloads, and [open] drops the screens [hiddenOnTv] names. */
    val tv: Boolean = false,
) {
    val downloads = downloads.takeIf { !tv }
    private val offline = catalog.offline
    val downloadedFilter = DownloadedFilter()

    /** Each list's filters by its name, kept while the app runs and gone on the next launch. */
    val listFilters = mutableStateMapOf<String, Filters>()
    private var playableIds by mutableStateOf(emptySet<String>())

    /** What this device can play, as [readPlayable] last read it, for a composable to follow. */
    fun playable(): Set<String>? = playableIds.takeIf { offline != null }

    /** Reads again what this device can play, as on each change to the downloads. */
    suspend fun readPlayable() {
        playableIds = offline?.playableIds().orEmpty()
    }

    /** Whether [itemId] plays now: from the server, or from this device while the server is out. */
    fun canPlay(itemId: String) = !app.offline || playable()?.contains(itemId) == true

    /**
     * Whether [itemId] shows gray: it does not play from this device, and the server is out of
     * reach or has yet to answer since the launch.
     */
    fun dims(itemId: String) =
        (app.offline || !app.confirmed) && playable()?.contains(itemId) != true

    var tab by tab
        private set

    private val stacks = Tab.entries.associateWith { mutableStateListOf<Route>() }

    /** The id of what the screen shown is about, whose own Go to a menu leaves out. */
    val page: String?
        get() =
            when (val route = stack.lastOrNull()) {
                is Route.Details -> route.id
                is Route.Video -> route.id
                is Route.Channel -> route.id
                is Route.Artist -> route.id
                is Route.Album -> route.id
                is Route.Playlist -> route.id
                is Route.Collection -> route.id
                else -> null
            }

    /** The screens over the shown tab's own, kept while another tab shows. */
    val stack: SnapshotStateList<Route>
        get() = stacks.getValue(tab)

    val musicLibrary by lazy { MusicModel(catalog.api, catalog.replica, catalog.profileId) }
    val youtube by lazy {
        YouTubeModel(catalog.api, catalog.replica, catalog.queue, catalog.profileId)
    }
    val playlists by lazy {
        PlaylistsModel(
            catalog.api,
            catalog.replica,
            catalog.queue,
            catalog.profileId,
            adult = !app.isKid,
        )
    }
    val collections by lazy { CollectionsModel(catalog.replica, catalog.profileId) }
    val progress by lazy {
        ProgressModel(
            catalog.api,
            catalog.replica,
            catalog.queue,
            catalog.profileId,
            playlists,
            collections,
        )
    }
    val stations by lazy {
        StationsModel(
            catalog.api,
            catalog.replica,
            catalog.queue,
            catalog.profileId,
            zone = { app.serverZone },
        )
    }
    val occasions by lazy { OccasionsModel(catalog.replica, catalog.profileId) }
    val home by lazy { HomeModel(catalog.api, catalog.replica, catalog.profileId) }
    val homeRows by lazy { HomeRowsModel(catalog.replica, catalog.queue, catalog.profileId) }
    val favorites by lazy { FavoritesModel(catalog.replica, catalog.queue, catalog.profileId) }
    val friends by lazy {
        FriendsModel(
            catalog.api,
            catalog.replica,
            catalog.queue,
            app.sync?.engine,
            catalog.profileId,
            adult = !app.isKid,
        )
    }
    private val requestsServer by lazy {
        RequestsServer(catalog.api, { app.offline }, app::reload, catalog::holds)
    }

    /** Requests' Browse, kept while its title pages are over it. */
    val discover by lazy { DiscoverModel(requestsServer) }
    val myRequests by lazy { MyRequestsModel(requestsServer) }

    /** A Requests title page's model. */
    fun requestTitle(route: Route.RequestTitle) =
        enterprises.legitimate.rabbitears.kit.RequestTitleModel(
            requestsServer,
            route.kind,
            route.tmdbId,
        )

    /**
     * Opens a title of Requests: the library's page when the replica holds the item the server
     * matched to it, else its request page, which says Available for one the replica lacks.
     */
    suspend fun openTitle(
        itemId: String?,
        kind: enterprises.legitimate.rabbitears.api.models.TitleKind,
        tmdbId: Long,
    ) =
        open(
            if (Requests.opensLibrary(itemId, catalog::holds)) Route.Details(itemId!!)
            else Route.RequestTitle(kind, tmdbId),
        )

    /** Takes every Requests screen off every tab, as when Requests turns off. */
    fun leaveRequests() {
        stacks.values.forEach { it.removeAll(Route::isRequests) }
    }

    private val togethers = mutableMapOf<String, WatchTogetherModel>()

    /** Watch Together on a title, kept from details into the player. */
    fun together(itemId: String): WatchTogetherModel? =
        togethers.getOrPut(itemId) { WatchTogetherModel(catalog.api, catalog.profileId, itemId) }

    /**
     * Runs Watch Together's requests, which outlive the menu or banner that asked: the answer can
     * take either away mid-request.
     */
    val togetherScope = MainScope()

    /**
     * Tells every Watch Together whether [route] is a screen of its title, so one leaves when the
     * screens give way to anything else.
     */
    fun shown(route: Route?) {
        val id =
            when (route) {
                is Route.Details -> route.id
                is Route.Video -> route.id
                is Route.Player -> route.itemId
                else -> null
            }
        togethers.forEach { (item, t) -> togetherScope.launch { t.shown(item == id) } }
    }

    /** The open Watch Togethers of any title, for the banner. */
    val invites by lazy { WatchTogetherInvites(catalog.api) }

    fun open(route: Route) {
        if (tv && route.hiddenOnTv) return
        stack += route
    }

    /** Shows [route] in place of the top screen, so Back goes where that screen's would. */
    fun replace(route: Route) {
        stack.removeLastOrNull()
        stack += route
    }

    fun back() {
        stack.removeLastOrNull()
    }

    /** Shows [to] as it was left; the tab already shown goes back to its own screen. */
    fun select(to: Tab) {
        if (to == tab) stack.clear() else tab = to
    }

    /** Home, with every tab's screens gone, as when a tab's library goes away. */
    fun home() {
        stacks.values.forEach { it.clear() }
        tab = Tab.Home
    }

    fun play(
        itemId: String,
        startMs: Long = 0,
        audioTrackId: String? = null,
        title: String? = null,
        run: PlaylistRun? = null,
        editionId: String? = null,
        alone: Boolean = false,
    ) = open(Route.Player(itemId, startMs, audioTrackId, title, run, editionId, alone))

    suspend fun switchProfile() = app.switchProfile()
}

val LocalNav = compositionLocalOf<Navigator> { error("no navigator") }

val LocalWidth = compositionLocalOf { WidthClass.Compact }

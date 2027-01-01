package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.DiscoverRow
import enterprises.legitimate.rabbitears.api.models.DiscoverTitle
import enterprises.legitimate.rabbitears.api.models.DiscoverTitleRequest
import enterprises.legitimate.rabbitears.api.models.MediaRequest
import enterprises.legitimate.rabbitears.api.models.MediaRequestStatus
import enterprises.legitimate.rabbitears.api.models.TitleKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Requests' words and rules, which are the web client's. Everything of it is live: nothing is
 * stored or replicated, and no write is queued.
 */
object Requests {
    /** Shown where a server that was reachable no longer is, as the app words what needs it. */
    const val NEEDS_SERVER = "Needs the server"
    const val OFF = "Requests are turned off."
    const val SEARCH_HINT = "Search movies and TV to request"
    const val NONE_YET = "You have not requested anything yet."
    const val SEARCH_UNAVAILABLE = "Search is unavailable right now. Try again in a moment."
    const val AVAILABLE = "This title is already in the library."
    const val DECLINED = "This title’s request was declined."

    private val ROWS =
        mapOf(
            "trending" to "Trending",
            "popular_movies" to "Popular movies",
            "popular_shows" to "Popular shows",
            "upcoming_movies" to "Upcoming movies",
            "upcoming_shows" to "Upcoming shows",
        )

    /** A row's title; a row this build lacks is named by its id. */
    fun rowTitle(id: String) = ROWS[id] ?: id

    /** A status in words; null for one this build lacks, which shows no badge. */
    fun label(status: MediaRequestStatus): String? =
        when (status) {
            MediaRequestStatus.pending -> "Requested"
            MediaRequestStatus.approved -> "Approved"
            MediaRequestStatus.processing -> "Processing"
            MediaRequestStatus.failed -> "Failed"
            MediaRequestStatus.declined -> "Declined"
            MediaRequestStatus.available -> "Available"
            MediaRequestStatus.unknown_default_open_api -> null
        }

    /** What a page shows of a title's state: in the library, else its request's status. */
    fun stateOf(itemId: String?, request: DiscoverTitleRequest?): MediaRequestStatus? =
        if (itemId != null) MediaRequestStatus.available else request?.status

    fun stateOf(title: DiscoverTitle) = stateOf(title.itemId, title.request)

    fun kindLabel(kind: TitleKind) = if (kind == TitleKind.movie) "Movie" else "TV"

    /** The year of a TMDB date, `YYYY-MM-DD`. */
    fun year(date: String?): String? =
        date?.take(4)?.takeIf { it.length == 4 && it.all(Char::isDigit) }

    /** `Movie · 2024`. */
    fun caption(kind: TitleKind, releaseDate: String?) =
        Subline.join(kindLabel(kind), year(releaseDate))

    /** `1 of 3 seasons available`; null for a request with no seasons. */
    fun seasonsLine(request: MediaRequest): String? =
        request.seasons
            .takeIf { it.isNotEmpty() }
            ?.let { seasons ->
                "${seasons.count { it.available }} of ${Format.plural(seasons.size, "season")} " +
                    "available"
            }

    /** Whether the library's own page opens for [itemId]: the replica holds it. */
    suspend fun opensLibrary(itemId: String?, held: suspend (String) -> Boolean) =
        itemId != null && held(itemId)

    /** A request's failure in words, for a send. */
    fun sendWords(e: Throwable): String =
        when (ApiError.from(e)?.code) {
            "available" -> AVAILABLE
            "request_declined" -> DECLINED
            else -> words(e)
        }

    fun searchWords(e: Throwable): String =
        if (ApiError.from(e)?.code == "upstream_unavailable") SEARCH_UNAVAILABLE else words(e)

    /** A conflict or a missing title has a flow of its own, so it is never reported. */
    fun words(e: Throwable): String {
        val api = ApiError.from(e)
        return if (api != null && api.status in setOf(404, 409)) api.message
        else AppError.from(e, AppError.SignedOut).message
    }
}

/**
 * What the Requests models ask of the app: the server, whether it is out of reach, and what to do
 * when it says requests are off, which is to read Me again, so the screens go.
 */
class RequestsServer(
    val api: Api,
    private val unreachable: () -> Boolean = { false },
    private val off: suspend () -> Unit = {},
    /** Whether the library's replica holds the item, for a title the server matched to one. */
    private val holding: suspend (String) -> Boolean = { false },
) {
    fun offline() = unreachable()

    suspend fun held(itemId: String) = holding(itemId)

    suspend fun <T> ask(call: Api.() -> T): T =
        try {
            api.call(call)
        } catch (e: Exception) {
            if (ApiError.from(e)?.code != "requests_off") throw e
            off()
            throw AppError(Requests.OFF)
        }
}

/** Browse: TMDB's rows of titles, or what a typed query finds. */
class DiscoverModel(
    private val server: RequestsServer,
    private val pauseMs: Long = CatalogModel.SEARCH_PAUSE_MS,
) {
    /** The rows with titles, in the server's order; null until read. */
    var rows by mutableStateOf<List<DiscoverRow>?>(null)
        private set

    var rowsError by mutableStateOf<String?>(null)
        private set

    /** What the search box holds, kept while a title's page is over Browse. */
    var text by mutableStateOf("")

    /** The query [found] answers; empty while the rows show. */
    var query by mutableStateOf("")
        private set

    var found by mutableStateOf<List<DiscoverTitle>?>(null)
        private set

    var searchError by mutableStateOf<String?>(null)
        private set

    private var latest = 0

    /** Reads the rows; one that fails keeps what is shown. */
    suspend fun load() {
        if (server.offline()) return
        try {
            val read = server.ask { discover.getDiscover() }
            rows = read.rows.filter { it.titles.isNotEmpty() }
            rowsError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (rows == null) rowsError = Requests.words(e)
        }
    }

    /** [search] once typing pauses. */
    suspend fun typed(text: String) {
        delay(pauseMs)
        search(text)
    }

    /**
     * Shows the titles TMDB finds for [text], or the rows again for none. What shows stays until
     * the answer comes, and an answer to an earlier query never replaces a later one's.
     */
    suspend fun search(text: String) {
        val q = text.trim()
        val ticket = ++latest
        if (q.isEmpty()) {
            query = ""
            found = null
            searchError = null
            return
        }
        if (server.offline()) return
        try {
            val page = server.ask { discover.searchDiscover(q) }
            if (ticket != latest) return
            found = page.titles
            query = q
            searchError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (ticket != latest) return
            found = null
            query = q
            searchError = Requests.searchWords(e)
        }
    }

    /** The titles found, Movies then TV, each only when it has any. */
    fun groups(): List<Pair<String, List<DiscoverTitle>>> =
        listOf("Movies" to TitleKind.movie, "TV" to TitleKind.show).mapNotNull { (label, kind) ->
            found
                .orEmpty()
                .filter { it.kind == kind }
                .takeIf { it.isNotEmpty() }
                ?.let { label to it }
        }
}

/** The active profile's own requests, newest first, each withdrawable. */
class MyRequestsModel(private val server: RequestsServer) {
    var items by mutableStateOf<List<MediaRequest>?>(null)
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** What a failed withdrawal said. */
    var notice by mutableStateOf<String?>(null)
        private set

    private val withdrawing = mutableSetOf<String>()

    suspend fun load() {
        if (server.offline()) return
        try {
            items = server.ask { requests.listRequests(mine = true) }.items
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (items == null) error = Requests.words(e)
        }
    }

    /**
     * Takes back the active profile's own ask, and drops the row. A refusal is said, and the list
     * read again. A second press while one is out does nothing.
     */
    suspend fun withdraw(request: MediaRequest) {
        if (server.offline() || !withdrawing.add(request.id)) return
        try {
            server.ask { requests.deleteRequest(request.id, withdraw = true) }
            items = items?.filter { it.id != request.id }
            notice = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notice = Requests.words(e)
            load()
        } finally {
            withdrawing.remove(request.id)
        }
    }
}

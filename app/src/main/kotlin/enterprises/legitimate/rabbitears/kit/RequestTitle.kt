package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.models.DiscoverDetails
import enterprises.legitimate.rabbitears.api.models.DiscoverSeason
import enterprises.legitimate.rabbitears.api.models.DiscoverTitle
import enterprises.legitimate.rabbitears.api.models.DiscoverTitleRequest
import enterprises.legitimate.rabbitears.api.models.MediaRequest
import enterprises.legitimate.rabbitears.api.models.MediaRequestInput
import enterprises.legitimate.rabbitears.api.models.MediaRequestStatus
import enterprises.legitimate.rabbitears.api.models.TitleKind
import kotlinx.coroutines.CancellationException

/**
 * A TMDB title's page in Requests: what it is, its state, and Request: one for a movie, with a
 * checklist of its collection's movies when it has one, and a checklist of the seasons not yet in
 * the library or requested for a show.
 */
class RequestTitleModel(
    private val server: RequestsServer,
    val kind: TitleKind,
    val tmdbId: Long,
) {
    /** The page as the server last gave it, with each request sent since put on it. */
    var details by mutableStateOf<DiscoverDetails?>(null)
        private set

    /** Why a declined or failed request was, for a reader who may see it. */
    var reason by mutableStateOf<String?>(null)
        private set

    var loadError by mutableStateOf<String?>(null)
        private set

    /** The refusal of the last Request of this title or its seasons. */
    var sendError by mutableStateOf<String?>(null)
        private set

    /** The first refusal of the last Request of the collection's movies. */
    var partsError by mutableStateOf<String?>(null)
        private set

    var sending by mutableStateOf(false)
        private set

    var sendingParts by mutableStateOf(false)
        private set

    var pickedSeasons by mutableStateOf<Set<Int>>(emptySet())
        private set

    var pickedParts by mutableStateOf<Set<Long>>(emptySet())
        private set

    /** Reads the page; one that fails keeps what is shown. */
    suspend fun load() {
        if (server.offline()) return
        try {
            val read = server.ask {
                if (kind == TitleKind.movie) discover.getDiscoverMovie(tmdbId)
                else discover.getDiscoverShow(tmdbId)
            }
            val status = read.request?.status
            // The request's own page holds the reason; a reader who may not see it goes without.
            reason =
                if (
                    read.request != null &&
                        (status == MediaRequestStatus.declined ||
                            status == MediaRequestStatus.failed)
                )
                    try {
                        server.ask { requests.getRequest(read.request!!.id) }.reason
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                else null
            details = read
            loadError = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (details == null) loadError = Requests.words(e)
        }
    }

    val status: MediaRequestStatus?
        get() = details?.request?.status

    /** A declined request closes the seasons' list. */
    val closed: Boolean
        get() = status == MediaRequestStatus.declined

    /** What the page leads with, before Request: the library's page, else the state that holds. */
    val held: MediaRequestStatus?
        get() {
            val d = details ?: return null
            if (d.itemId != null) return MediaRequestStatus.available
            val s = status ?: return null
            // A movie shows any request that still holds it; a show, whose seasons say the rest,
            // only a dead end.
            val shows =
                if (kind == TitleKind.movie) s != MediaRequestStatus.available
                else s == MediaRequestStatus.declined || s == MediaRequestStatus.failed
            return s.takeIf { shows }
        }

    /** A movie asks from the lead; a show asks for seasons. */
    val asksAtLead: Boolean
        get() = kind == TitleKind.movie && held == null

    val seasons: List<DiscoverSeason>
        get() = details?.seasons.orEmpty()

    /** The seasons neither the library nor a request holds. */
    val openSeasons: List<DiscoverSeason>
        get() = seasons.filter { !it.available && !it.requested }

    /** The open seasons picked. */
    val fresh: List<DiscoverSeason>
        get() = openSeasons.filter { it.number in pickedSeasons }

    fun toggleSeason(number: Int) {
        pickedSeasons =
            if (number in pickedSeasons) pickedSeasons - number else pickedSeasons + number
    }

    fun selectSeasons(all: Boolean) {
        pickedSeasons = if (all) openSeasons.map { it.number }.toSet() else emptySet()
    }

    val parts: List<DiscoverTitle>
        get() = details?.collection?.parts.orEmpty()

    /** A collection movie the library has or a request holds; one whose request left is open. */
    fun heldPart(part: DiscoverTitle) =
        part.itemId != null ||
            (part.request != null && part.request?.status != MediaRequestStatus.available)

    val openParts: List<DiscoverTitle>
        get() = parts.filter { !heldPart(it) }

    val freshParts: List<DiscoverTitle>
        get() = openParts.filter { it.tmdbId in pickedParts }

    fun togglePart(id: Long) {
        pickedParts = if (id in pickedParts) pickedParts - id else pickedParts + id
    }

    fun selectParts(all: Boolean) {
        pickedParts = if (all) openParts.map { it.tmdbId }.toSet() else emptySet()
    }

    /**
     * Asks for the movie, or the picked seasons of the show. A second press while it is out does
     * nothing; a conflict means the title's state changed under the page, which is read again.
     */
    suspend fun request() {
        if (server.offline() || sending) return
        val seasons = if (kind == TitleKind.show) fresh.map { it.number }.sorted() else null
        if (seasons != null && seasons.isEmpty()) return
        sending = true
        sendError = null
        try {
            record(server.ask { requests.createRequest(MediaRequestInput(kind, tmdbId, seasons)) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            sendError = Requests.sendWords(e)
            conflict(e)
        } finally {
            sending = false
        }
    }

    /**
     * Asks for each picked collection movie in turn, each success shown at once; the first refusal
     * is said after the rest are tried.
     */
    suspend fun requestParts() {
        if (server.offline() || sendingParts) return
        val ids = freshParts.map { it.tmdbId }
        if (ids.isEmpty()) return
        sendingParts = true
        var failed: Exception? = null
        try {
            for (id in ids) try {
                record(
                    server.ask { requests.createRequest(MediaRequestInput(TitleKind.movie, id)) },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = failed ?: e
            }
            partsError = failed?.let(Requests::sendWords)
            if (failed == null) pickedParts = emptySet() else conflict(failed)
        } finally {
            sendingParts = false
        }
    }

    private suspend fun conflict(e: Exception) {
        if (ApiError.from(e)?.status == 409) load()
    }

    /** Puts a new request on the page: on the title, its seasons, and its row in the collection. */
    private fun record(r: MediaRequest) {
        val old = details ?: return
        val held = DiscoverTitleRequest(r.id, r.status, mine = true)
        val self = r.tmdbId == old.tmdbId
        details =
            old.copy(
                request = if (self) held else old.request,
                seasons =
                    if (self)
                        old.seasons.map { s ->
                            s.copy(requested = r.seasons.any { it.number == s.number })
                        }
                    else old.seasons,
                collection =
                    old.collection?.let { c ->
                        c.copy(
                            parts =
                                c.parts.map {
                                    if (it.tmdbId == r.tmdbId) it.copy(request = held) else it
                                },
                        )
                    },
            )
    }
}

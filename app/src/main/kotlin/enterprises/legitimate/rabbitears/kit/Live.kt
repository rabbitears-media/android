package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import enterprises.legitimate.rabbitears.api.apis.PlaybackApi
import enterprises.legitimate.rabbitears.api.models.Event
import enterprises.legitimate.rabbitears.api.models.EventKind
import enterprises.legitimate.rabbitears.api.models.EventPage
import enterprises.legitimate.rabbitears.api.models.PlaybackSession
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * What the server says has changed while this device is signed in and in view. An event names a
 * kind and ids; what changed is read again through the ordinary operations.
 */
class LiveFeed(private val now: () -> Long = System::currentTimeMillis) {
    /**
     * Each counts the changes to what it names; a screen showing it loads again when it moves.
     * Stations moves too as a program starts or ends.
     */
    var stations by mutableIntStateOf(0)
        private set

    /** The commits to the stations' rows and the server's say of them, not the clock's. */
    var lineup by mutableIntStateOf(0)
        private set

    var playlists by mutableIntStateOf(0)
        private set

    var together by mutableIntStateOf(0)
        private set

    /** Offers to and memberships of the device's household. */
    var household by mutableIntStateOf(0)
        private set

    var library by mutableIntStateOf(0)
        private set

    /** Changes to the requests of the profile, which a Requests screen reads again for. */
    var requests by mutableIntStateOf(0)
        private set

    /** The Requests screens shown; the request kind is followed only while there are any. */
    private val watching = MutableStateFlow(0)

    /** The tracks and chapters of the files. */
    var files by mutableIntStateOf(0)
        private set

    var favorites by mutableIntStateOf(0)
        private set

    /** Moves of the profile's place in a playlist or collection. */
    var progress by mutableIntStateOf(0)
        private set

    /**
     * The active profile, the only one whose rows of [OWN] are heard; none at Who's watching.
     * Another one changes all of them.
     */
    @Volatile
    var profile: String? = null
        set(value) {
            if (field == value) return
            field = value
            watches.tryEmit(null)
            progress++
        }

    private val watches = MutableSharedFlow<Set<String>?>(extraBufferCapacity = Channel.UNLIMITED)

    /**
     * The items whose watch state changed for [profile], or null for every item. The reports of the
     * item playing on this device come back as changes to it, held by [playing].
     */
    val watchChanges: SharedFlow<Set<String>?> = watches

    private val echo = PlaybackEcho(now)

    /**
     * The item playing on this device now, or none: the watch changes naming it alone are held, and
     * come as one change once another plays or none does.
     */
    fun playing(item: String?) {
        echo.play(item)?.let { watches.tryEmit(it) }
    }

    /**
     * A Requests screen is shown until the function this returns is called; while any is, request
     * events are followed, and [requests] moves on each.
     */
    fun watchRequests(): () -> Unit {
        watching.update { it + 1 }
        var released = false
        return {
            if (!released) {
                released = true
                watching.update { it - 1 }
            }
        }
    }

    /** A line shown for a few seconds over whatever is up, as "Moved to Living Room". */
    var notice by mutableStateOf<String?>(null)

    private val batches = MutableSharedFlow<List<Event>>(extraBufferCapacity = 64)

    /** Every batch, for what acts on single events; an empty one says to load everything. */
    val events: SharedFlow<List<Event>> = batches

    /** Where the stream stood at its last answer, and for which session, so following resumes. */
    private var cursor: String? = null
    private var cursorFor: Api? = null

    fun tell(batch: List<Event>) {
        val kinds = batch.map { it.kind }.toSet()
        // The replica's commit tells each watch-state change, so only a resync does here.
        if (batch.isEmpty()) watches.tryEmit(null)
        if (batch.isEmpty() || EventKind.station in kinds) {
            stations++
            lineup++
        }
        if (batch.isEmpty() || EventKind.playlist in kinds) playlists++
        if (batch.isEmpty() || EventKind.watch_together in kinds) together++
        if (batch.isEmpty() || EventKind.household in kinds) household++
        if (batch.isEmpty() || EventKind.progress in kinds) progress++
        if (batch.isEmpty() || EventKind.request in kinds) requests++
        batches.tryEmit(batch)
    }

    /** A commit to the replica, which moves the count of its group or tells its watch changes. */
    fun changed(change: Replica.Change) {
        val rows =
            change.rows?.mapValues { (table, keys) ->
                if (table in OWN) keys.filter { it[0] == profile } else keys
            }
        if (rows != null && rows.values.all { it.isEmpty() }) return
        when (change.group) {
            Replica.Group.Library -> library++
            Replica.Group.Files -> files++
            Replica.Group.Watched -> {
                val ids = rows?.get("watch_state")?.map { it[1] as String }?.toSet()
                if (echo.passes(ids)) watches.tryEmit(ids)
            }
            Replica.Group.Playlists -> playlists++
            Replica.Group.Stations -> {
                stations++
                if (!change.clock) lineup++
            }
            Replica.Group.Household -> household++
            Replica.Group.Favorites -> favorites++
            Replica.Group.Progress -> progress++
        }
    }

    /**
     * Follows the stream until cancelled. A failed poll is tried again after a growing wait, except
     * a 401 or a locked device, which is not asked again. Following again resumes from the last
     * answer, which the server says it can no longer continue with a resync. True says the server
     * no longer knows this device.
     */
    suspend fun follow(api: Api, sleep: suspend (Long) -> Unit = { delay(it) }): Boolean {
        if (cursorFor !== api) {
            cursor = null
            cursorFor = api
        }
        var wait = Backoff.FIRST
        while (true) {
            try {
                val page = poll(api) ?: continue
                if (page.resync) tell(emptyList())
                else if (page.events.isNotEmpty()) tell(page.events)
                cursor = page.cursor
                wait = Backoff.FIRST
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = ApiError.from(e)
                if (error != null && (error.status == 401 || error.code == "device_locked"))
                    return error.code == "unauthorized"
                sleep(wait)
                wait = Backoff.next(wait)
            }
        }
    }

    /**
     * One long poll, asking for request events only while a Requests screen is shown. Null when the
     * wish changed during it, which ends the poll unanswered so the next asks as now wished; the
     * cursor has not moved, so no event is lost.
     */
    private suspend fun poll(api: Api): EventPage? = coroutineScope {
        val asked = watching.value > 0
        val kinds = if (asked) FOLLOWED + EventKind.request else FOLLOWED
        val read = async { api.call { events.listEvents(after = cursor, kinds = kinds) } }
        val changed = launch {
            watching.first { (it > 0) != asked }
            read.cancel()
        }
        try {
            read.await()
        } catch (e: CancellationException) {
            if (isActive) null else throw e
        } finally {
            changed.cancel()
        }
    }

    private companion object {
        /** The tables keyed first by the profile whose row it is. */
        val OWN =
            setOf(
                "watch_state",
                "playlist_progress",
                "collection_progress",
                "favorite",
                "favorite_playlist",
                "favorite_collection",
                "home_row",
                "account_allow",
            )

        /** The kinds followed besides the first five, which the server sends only when named. */
        val FOLLOWED = listOf(EventKind.library, EventKind.household, EventKind.progress)
    }
}

/**
 * Which watch changes pass while an item plays on this device. Its reports come back as changes
 * naming its watch state alone, which every screen showing it would read again for. One heard
 * within [SETTLE_MS] of it starting passes, as does the first heard after that, which carries the
 * position a report first keeps; the rest wait, and come back as one change once the item no longer
 * plays here. Every other change passes.
 */
internal class PlaybackEcho(private val now: () -> Long) {
    private var item: String? = null
    private var since = 0L
    private var settled = false
    private var held = false

    /** [item] plays here from now, or nothing does: the item held comes back as its own change. */
    @Synchronized
    fun play(item: String?): Set<String>? {
        if (item == this.item) return null
        val back = this.item?.takeIf { held }?.let(::setOf)
        this.item = item
        since = now()
        settled = false
        held = false
        return back
    }

    /** Whether the watch change of [ids], null for every item, passes now. */
    @Synchronized
    fun passes(ids: Set<String>?): Boolean {
        val playing = item ?: return true
        if (ids == null || ids.size != 1 || playing !in ids) return true
        if (now() - since < SETTLE_MS) return true
        if (!settled) {
            settled = true
            return true
        }
        held = true
        return false
    }

    companion object {
        /** Where a position is first kept, and a report past it that keeps it. */
        const val SETTLE_MS = MIN_RESUME_MS + PlayerModel.REPORT_MS
    }
}

/**
 * A title still playing on another device of the profile is asked about before it plays here: Move
 * here, Watch Together or Cancel.
 */
object Handoff {
    /**
     * The profile's session on the title on another device, playing now. Null when there is none,
     * and when the server has not answered within [limitMs]: the check is called off, so the title
     * plays unasked.
     */
    suspend fun elsewhere(api: Api, itemId: String, limitMs: Long = 3_000): PlaybackSession? {
        val quick = api.http.newBuilder().callTimeout(limitMs, TimeUnit.MILLISECONDS).build()
        return suspendRunCatching {
            api.call { PlaybackApi(endpoint.api, quick).listPlaybackSessions(itemId = itemId) }
        }
            .getOrNull()
            ?.items
            ?.firstOrNull { !it.thisDevice }
    }

    fun title(there: PlaybackSession) =
        "Playing on ${there.deviceName} at ${Format.clock(there.positionMs / 1000)}"

    /** Ends the session there; the position to play from here, or null if the server would not. */
    suspend fun move(api: Api, there: PlaybackSession): Long? = suspendRunCatching {
        api.call { playback.movePlaybackSession(there.id) }
    }
        .getOrNull()
        ?.positionMs

    /** Whether another device took the player's session with Move here. */
    fun moved(batch: List<Event>, sessionId: String) = batch.any {
        it.kind == EventKind.playback && it.change == "moved" && it.sessionId == sessionId
    }

    /** The Watch Together another device opened from the player's session, for it to join. */
    fun asked(batch: List<Event>, sessionId: String): String? =
        batch
            .firstOrNull {
                it.kind == EventKind.watch_together &&
                    it.change == "opened" &&
                    it.sessionId == sessionId
            }
            ?.watchTogetherId

    /** The device that took the session, as in "Moved to Living Room". */
    suspend fun movedTo(api: Api, sessionId: String): String =
        suspendRunCatching { api.call { playback.getPlaybackSession(sessionId) } }
            .getOrNull()
            ?.movedToDeviceName ?: "another device"
}

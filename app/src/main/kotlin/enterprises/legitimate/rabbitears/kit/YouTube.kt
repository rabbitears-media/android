package enterprises.legitimate.rabbitears.kit

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.WatchState
import enterprises.legitimate.rabbitears.api.models.YouTubeChannel
import enterprises.legitimate.rabbitears.api.models.YouTubeChannelSort
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import enterprises.legitimate.rabbitears.api.models.YouTubeVideoSort
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** One read of the Videos list: its first rows, whether more match, and how many match in all. */
data class VideoPage(val videos: List<YouTubeVideo>, val more: Boolean, val total: Int)

/** Channel: the header and every video newest first. */
data class ChannelDetail(val channel: YouTubeChannel, val videos: List<YouTubeVideo>) {
    val step
        get() = videos.step()
}

enum class VideoSort(val label: String, val api: YouTubeVideoSort) {
    Newest("Newest", YouTubeVideoSort.newest),
    Oldest("Oldest", YouTubeVideoSort.oldest),
    Title("Title", YouTubeVideoSort.title),
    Channel("Channel", YouTubeVideoSort.channel),
    Length("Length", YouTubeVideoSort.length),
    Played("Recently played", YouTubeVideoSort.played),
}

enum class ChannelSort(val label: String, val api: YouTubeChannelSort) {
    Title("Title", YouTubeChannelSort.title),
    Latest("Latest video", YouTubeChannelSort.latest),
}

/**
 * The active profile's YouTube, read from the replica as the server's views let it see, and its
 * watch state, queued. Watch state is the profile's, written per video or per channel.
 */
class YouTubeModel(
    val api: Api,
    val replica: Replica,
    val queue: ActionQueue,
    val profileId: String,
) {
    var channels by mutableStateOf<List<YouTubeChannel>?>(null)
        private set

    /** Each channel's watch step, by id; one with no video the profile browses is absent. */
    var steps by mutableStateOf<Map<String, WatchStep>>(emptyMap())
        private set

    var error by mutableStateOf<String?>(null)
        private set

    /** The first [limit] videos of the list in view, as filtered; null after an error. */
    suspend fun videos(
        sort: VideoSort,
        reversed: Boolean = false,
        unwatched: Boolean = false,
        channelId: String? = null,
        favorites: Boolean = false,
        onDevice: Set<String>? = null,
        limit: Int = Paging.PAGE,
    ): VideoPage? =
        page(
            YouTubeRows.VideoFilter(
                channelId = channelId,
                unwatched = unwatched,
                favorites = favorites,
                onDevice = onDevice,
                sort = sort.api,
                reversed = reversed,
                limit = limit,
            ),
        )

    /**
     * The first [limit] videos whose title holds [query], newest first; null after an error. A
     * blank query asks nothing.
     */
    suspend fun search(query: String, limit: Int = Paging.PAGE): VideoPage? {
        val q =
            query.trim().take(QUERY).ifEmpty {
                return VideoPage(emptyList(), false, 0)
            }
        return page(YouTubeRows.VideoFilter(query = q, limit = limit))
    }

    private suspend fun page(filter: YouTubeRows.VideoFilter): VideoPage? = read { db, me ->
        val (rows, next) = YouTubeRows.videos(db, me, filter)
        VideoPage(rows, next != null, YouTubeRows.countVideos(db, me, filter))
    }

    suspend fun loadChannels(sort: ChannelSort = ChannelSort.Title, reversed: Boolean = false) {
        read { db, me ->
            YouTubeRows.channels(db, me, sort = sort.api, reversed = reversed)
        }
            ?.let { found ->
                channels = found
                steps = found.mapNotNull { c -> c.watchStep?.let { c.id to WatchStep(it) } }.toMap()
            }
    }

    suspend fun channel(id: String): ChannelDetail? = read { db, me ->
        val channel =
            found(YouTubeRows.channels(db, me, id = id, audience = YouTubeRows.Audience.Open))
        val videos =
            YouTubeRows.videos(
                    db,
                    me,
                    YouTubeRows.VideoFilter(channelId = id, limit = ALL),
                )
                .first
        ChannelDetail(channel, videos)
    }

    /** What [channelTarget] picks of the channel's videos, read without the rest; null for none. */
    suspend fun target(channelId: String): YouTubeVideo? = read { db, me ->
        fun first(inProgress: Boolean) =
            YouTubeRows.videos(
                    db,
                    me,
                    YouTubeRows.VideoFilter(
                        channelId = channelId,
                        inProgress = inProgress,
                        limit = 1,
                    ),
                )
                .first
                .firstOrNull()
        first(inProgress = true) ?: first(inProgress = false)
    }

    /** Up to [limit] of the channel's newest videos other than [except]. */
    suspend fun moreFrom(channelId: String, except: String, limit: Int): List<YouTubeVideo> =
        read { db, me ->
            YouTubeRows.videos(
                    db,
                    me,
                    YouTubeRows.VideoFilter(channelId = channelId, limit = limit + 1),
                )
                .first
                .filter { it.id != except }
                .take(limit)
        }
        .orEmpty()

    suspend fun video(id: String): YouTubeVideo? = read { db, me ->
        found(
            YouTubeRows.videos(
                    db,
                    me,
                    YouTubeRows.VideoFilter(id = id, audience = YouTubeRows.Audience.Open),
                )
                .first,
        )
    }

    /** The videos of its channel published just before and just after [id]. */
    suspend fun neighbors(id: String): Pair<YouTubeVideo?, YouTubeVideo?> =
        read { db, me ->
            val (previous, next) = ReplicaRows.neighbors(db, CHANNEL_VIDEOS, VIDEO_ORDER, id, me)
            fun video(of: String) =
                YouTubeRows.videos(
                        db,
                        me,
                        YouTubeRows.VideoFilter(id = of, audience = YouTubeRows.Audience.Open),
                    )
                    .first
                    .firstOrNull()
            previous?.let(::video) to next?.let(::video)
        } ?: (null to null)

    /** Who the channel is for, as its page shows; null when it can't be read. */
    suspend fun audience(channelId: String): Audience? = read { db, me ->
        found(YouTubeRows.channels(db, me, id = channelId, audience = YouTubeRows.Audience.Open))
            .shownAudience
    }

    /** Who the channel is for, any adult's to set; false when it was refused. */
    suspend fun setAudience(channelId: String, audience: Audience): Boolean = call {
        queue.setAudience(audience, channelId, profileId)
    }

    /** Marks a selection of channels and videos, queued; a channel marks each video. */
    suspend fun setWatched(ids: List<String>, watched: Boolean): Boolean = call {
        queue.putWatchStates(watched, ids, profileId, replica)
    }

    /** Marks a selection of channels for [audience], queued. */
    suspend fun setAudience(ids: List<String>, audience: Audience): Boolean = call {
        queue.setAudiences(audience, ids, profileId)
    }

    /** Mark all watched, or unwatched, on Channel, queued. */
    suspend fun setWatched(channelId: String, watched: Boolean): Boolean = call {
        markChannel(channelId, watched)
    }

    /** Watched on Video, queued; either way the resume position is forgotten. */
    suspend fun setWatched(video: YouTubeVideo, watched: Boolean): Boolean = call {
        queue.putWatchState(watched, item = video.id, profileId = profileId)
    }

    /** Dismiss on Video, queued: it leaves In progress, still watched or not as it was. */
    suspend fun dismiss(video: YouTubeVideo): Boolean = call {
        queue.dismissWatchState(video.id, profileId)
    }

    /** Null after an error, which [error] names. */
    private suspend fun <T> read(body: (SQLiteConnection, String) -> T): T? =
        attempt({ error = it }) { replica.read { body(it, profileId) } }

    /** False after an error, which [error] names. */
    private suspend fun call(block: suspend () -> Unit): Boolean =
        attempt({ error = it }, block = block) != null

    companion object {
        const val ALL = Int.MAX_VALUE - 1
        /** The longest search sent; the rest is cut. */
        const val QUERY = 200
    }
}

/** The video with the watch state [state], none being unwatched and never played. */
fun YouTubeVideo.watching(state: WatchState?): YouTubeVideo =
    copy(
        watched = state?.watched == true,
        positionMs = state?.positionMs ?: 0,
        lastPlayedAt = state?.lastPlayedAt,
    )

/** The watched fraction Play resumes the video at; null when Play starts it from the top. */
fun YouTubeVideo.resumeProgress(): Double? =
    durationMs?.takeIf { it > 0 && positionMs > 0 }?.let { minOf(1.0, positionMs.toDouble() / it) }

/**
 * The video a channel's Play or Resume plays, whatever order [videos] are in: the newest in
 * progress, else the newest. Newest is the server's: by publish date, the undated last, then the
 * later added.
 */
fun channelTarget(videos: List<YouTubeVideo>): YouTubeVideo? {
    val newest =
        videos.sortedWith(
            compareBy<YouTubeVideo> { it.publishedOn == null }
                .thenByDescending { it.publishedOn }
                .thenByDescending { it.addedAt }
                .thenByDescending { it.id },
        )
    return newest.firstOrNull { it.positionMs > 0 && !it.watched } ?: newest.firstOrNull()
}

/** Videos as a container: their watched share, started by any with a position. */
fun List<YouTubeVideo>.step() =
    WatchStep.container(size, count { it.watched }, any { it.positionMs > 0 })

fun YouTubeVideo.step() = WatchStep.title(watched, positionMs, durationMs)

/** When a video came out: `today`, `3 days ago`, `last month`. */
fun Format.published(day: LocalDate, today: LocalDate = LocalDate.now()): String {
    val days = ChronoUnit.DAYS.between(day, today)
    fun ago(count: Long, unit: String) = if (count == 1L) "last $unit" else "$count ${unit}s ago"
    return when {
        days < 1 -> "today"
        days == 1L -> "yesterday"
        days < 7 -> "$days days ago"
        days < 30 -> ago(days / 7, "week")
        days < 365 -> ago(days / 30, "month")
        else -> ago(days / 365, "year")
    }
}

/** A channel's caption: `214 videos 12 unwatched Last video today`, as separate parts. */
fun Format.channelParts(channel: YouTubeChannel, today: LocalDate = LocalDate.now()) =
    listOfNotNull(
        plural(channel.videoCount, "video"),
        "${channel.unwatchedCount} unwatched".takeIf { channel.unwatchedCount > 0 },
        channel.lastVideoOn?.let { "Last video ${published(it, today)}" },
    )

/** The [Subline] of a video's tile; [showChannel] is false on that channel's own page. */
fun YouTubeVideo.caption(showChannel: Boolean = true, today: LocalDate = LocalDate.now()) =
    Subline.video(durationMs, publishedOn, channelTitle.takeIf { showChannel }, today)

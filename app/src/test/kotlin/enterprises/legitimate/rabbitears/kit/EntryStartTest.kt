package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.PlaylistEntry
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistPlayOrderItem
import enterprises.legitimate.rabbitears.api.models.WatchState
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import java.time.OffsetDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EntryStartTest {
    private fun item(json: String) =
        Serializer.kotlinxSerializationJson.decodeFromString(Item.serializer(), json)

    private fun watch(json: String) =
        Serializer.kotlinxSerializationJson.decodeFromString(WatchState.serializer(), json)

    private val t = OffsetDateTime.parse(Json.T)

    /**
     * Arrival (1), and Severance (10) with season 1 (11) of Good News (101) and Half Loop (102).
     */
    private val items =
        listOf(
                Json.item("1", "movie", "Arrival"),
                Json.item("2", "movie", "Contact"),
                Json.item("10", "show", "Severance"),
                Json.item("11", "season", "Season 1", parent = 10, season = 1),
                Json.item("101", "episode", "Good News", parent = 11, season = 1, episode = 1),
                Json.item("102", "episode", "Half Loop", parent = 11, season = 1, episode = 2),
            )
            .map(::item)

    private fun catalog(vararg watch: String) = Catalog(items, watch.map(::watch))

    private fun entry(id: String, kind: PlaylistEntryKind, itemId: String? = null) =
        PlaylistEntry(id, "60", 0, kind, 1, 0, t, t, t, itemId = itemId)

    private fun row(
        entry: String,
        item: String,
        kind: PlaylistEntryKind,
        video: YouTubeVideo? = null,
    ) = PlaylistPlayOrderItem(entry, item, kind, video = video)

    private fun video(id: String, positionMs: Long, watched: Boolean = false) =
        YouTubeVideo(
            id = id,
            libraryId = "library",
            channelId = "channel",
            channelTitle = "Workbench Weekly",
            title = "Video $id",
            watched = watched,
            positionMs = positionMs,
            addedAt = t,
        )

    /** Arrival (entry 71), Severance (72) as its two episodes, then Contact (73). */
    private val rows =
        listOf(
            row("71", "1", PlaylistEntryKind.movie),
            row("72", "101", PlaylistEntryKind.show),
            row("72", "102", PlaylistEntryKind.show),
            row("73", "2", PlaylistEntryKind.movie),
        )

    @Test
    fun aMovieStartsAtItsRowFromTheStartOrResumesItsPosition() {
        val arrival = entry("71", PlaylistEntryKind.movie, "1")
        assertEquals(IndexedValue(0, Start("1", 0)), catalog().entryStart(rows, arrival))
        assertEquals(
            IndexedValue(0, Start("1", 600_000)),
            catalog(Json.watch(1, position = 600_000)).entryStart(rows, arrival),
        )
        assertEquals(
            IndexedValue(3, Start("2", 0)),
            catalog().entryStart(rows, entry("73", PlaylistEntryKind.movie, "2")),
        )
    }

    @Test
    fun aShowStartsAtTheEpisodeItsOwnPlayOrResumeWould() {
        val show = entry("72", PlaylistEntryKind.show, "10")
        assertEquals(IndexedValue(1, Start("101", 0)), catalog().entryStart(rows, show))
        assertEquals(
            "after the last episode watched",
            IndexedValue(2, Start("102", 0)),
            catalog(Json.watch(101, watched = true)).entryStart(rows, show),
        )
        assertEquals(
            "resuming the episode in progress",
            IndexedValue(2, Start("102", 60_000)),
            catalog(Json.watch(102, position = 60_000)).entryStart(rows, show),
        )
    }

    @Test
    fun anEntryWithoutATitleResumesItsFirstRowInProgressElseStartsItsFirst() {
        val videos =
            listOf(
                row("71", "1", PlaylistEntryKind.movie),
                row("74", "v1", PlaylistEntryKind.channel, video("v1", 30_000, watched = true)),
                row("74", "v2", PlaylistEntryKind.channel, video("v2", 90_000)),
                row("75", "v3", PlaylistEntryKind.video, video("v3", 0)),
            )
        val channel = entry("74", PlaylistEntryKind.channel, "channel")
        assertEquals(IndexedValue(2, Start("v2", 90_000)), catalog().entryStart(videos, channel))
        assertEquals(
            IndexedValue(3, Start("v3", 0)),
            catalog().entryStart(videos, entry("75", PlaylistEntryKind.video, "v3")),
        )
    }

    @Test
    fun aCollectionResumesItsMovieInProgress() {
        val movies =
            listOf(
                row("76", "1", PlaylistEntryKind.collection),
                row("76", "2", PlaylistEntryKind.collection),
            )
        val collection = entry("76", PlaylistEntryKind.collection)
        assertEquals(IndexedValue(0, Start("1", 0)), catalog().entryStart(movies, collection))
        assertEquals(
            IndexedValue(1, Start("2", 120_000)),
            catalog(Json.watch(2, position = 120_000)).entryStart(movies, collection),
        )
    }

    @Test
    fun aCollectionsRowRunsTheCollectionFromItsRowResumingItsMovieInProgress() {
        val movies = collectionRows(listOf(items[0], items[1]))
        val (run, start) = catalog().collectionFrom("c", "Sci-fi", movies, 1)
        assertEquals(PlaylistRun(null, movies, 1, collectionId = "c", name = "Sci-fi"), run)
        assertEquals(Start("2", 0), start)
        assertEquals(
            Start("2", 120_000),
            catalog(Json.watch(2, position = 120_000))
                .collectionFrom("c", "Sci-fi", movies, 1)
                .second,
        )
        assertEquals(
            "a movie's progress leaves another row's start alone",
            Start("1", 0),
            catalog(Json.watch(2, position = 120_000))
                .collectionFrom("c", "Sci-fi", movies, 0)
                .second,
        )
    }

    @Test
    fun anEntryWithNoRowsHasNoStart() {
        assertNull(catalog().entryStart(rows, entry("99", PlaylistEntryKind.movie, "1")))
    }
}

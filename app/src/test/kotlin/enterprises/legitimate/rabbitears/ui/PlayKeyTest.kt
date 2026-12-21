package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.ItemKind
import enterprises.legitimate.rabbitears.api.models.MusicSong
import enterprises.legitimate.rabbitears.api.models.Station
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import enterprises.legitimate.rabbitears.kit.ActionQueue
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.CatalogModel
import enterprises.legitimate.rabbitears.kit.FakeServer
import enterprises.legitimate.rabbitears.kit.MemoryCredentialStore
import enterprises.legitimate.rabbitears.kit.Replica
import enterprises.legitimate.rabbitears.kit.StationJson
import java.nio.file.Files
import java.time.OffsetDateTime
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayKeyTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val playKeys = listOf(Key.MediaPlay, Key.MediaPlayPause)

    private fun tv(content: @Composable () -> Unit): Navigator {
        val server = FakeServer()
        val replica = Replica(Files.createTempDirectory("play-key").toFile())
        val catalog = CatalogModel(server.api(), replica, ActionQueue(replica, server.api()), "1")
        val nav =
            Navigator(AppModel(MemoryCredentialStore(), "TV", server.http), catalog, tv = true)
        rule.setContent {
            val input = LocalInputModeManager.current
            SideEffect { input.requestInputMode(InputMode.Keyboard) }
            CompositionLocalProvider(LocalTv provides true, LocalNav provides nav) { content() }
        }
        return nav
    }

    /** Presses each Play key once on the focused control, counting [runs] after each. */
    private fun pressEachPlayKey(label: String, runs: () -> Int): List<Int> {
        val control = rule.onNode(hasClickAction() and hasText(label))
        control.requestFocus()
        control.assertIsFocused()
        return playKeys.map {
            control.performKeyInput { pressKey(it) }
            rule.waitForIdle()
            runs()
        }
    }

    @Test
    fun eachPlayKeyPressesAPlayButtonOnce() {
        var runs = 0
        tv { TvButton("Play now", { runs++ }, playKey = true) }
        assertEquals(listOf(1, 2), pressEachPlayKey("Play now") { runs })
    }

    @Test
    fun aPlayKeyLeavesASavePill() {
        var runs = 0
        tv { Pill("Save", { runs++ }, primary = true) }
        assertEquals(listOf(0, 0), pressEachPlayKey("Save") { runs })
    }

    @Test
    fun eachPlayKeyPlaysATileWhoseTapPlays() {
        var runs = 0
        tv {
            WideTile(
                Held.Artist("artist", "Artist"),
                null,
                "Artist",
                null,
                { runs++ },
                plays = "Play",
                details = {},
            )
        }
        assertEquals(listOf(1, 2), pressEachPlayKey("Artist") { runs })
    }

    private fun item(id: String, kind: ItemKind) =
        Item(
            id = id,
            libraryId = "library",
            kind = kind,
            parsedTitle = id,
            addedAt = OffsetDateTime.parse("2026-11-20T00:00:00Z"),
            createdAt = OffsetDateTime.parse("2026-11-20T00:00:00Z"),
            modifiedAt = OffsetDateTime.parse("2026-11-20T00:00:00Z"),
        )

    @Test
    fun aPlayKeyPlaysATileWithNoProgressFromTheStartWhoseCenterOpensDetails() {
        var details = 0
        val nav = tv {
            WideTile(
                Held.Title(item("Arrival", ItemKind.movie)),
                null,
                "Arrival",
                null,
                { details++ },
            )
        }
        val tile = rule.onNode(hasClickAction() and hasText("Arrival"))
        tile.requestFocus()
        tile.performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()
        assertEquals(1, details)
        assertEquals(emptyList<Route>(), nav.stack.toList())
        assertEquals(listOf(1, 1), pressEachPlayKey("Arrival") { details })
        val start = Route.Player("Arrival", 0)
        assertEquals(listOf(start, start), nav.stack.toList())
    }

    @Test
    fun aPlayKeyLeavesATileWhoseMenuHasNoPlay() {
        var details = 0
        // A show with no episodes the catalog knows has nothing to play.
        val nav = tv {
            WideTile(
                Held.Title(item("Severance", ItemKind.show)),
                null,
                "Severance",
                null,
                { details++ },
            )
        }
        assertEquals(listOf(0, 0), pressEachPlayKey("Severance") { details })
        assertEquals(emptyList<Route>(), nav.stack.toList())
    }

    @Test
    fun aPlayKeyResumesAnInProgressTileWhoseCenterOpensDetails() {
        val video =
            YouTubeVideo(
                id = "video",
                libraryId = "library",
                channelId = "channel",
                channelTitle = "Workbench Weekly",
                title = "The dishwasher video",
                watched = false,
                positionMs = 60_000,
                addedAt = OffsetDateTime.parse("2026-11-20T00:00:00Z"),
                durationMs = 2_520_000,
            )
        var details = 0
        val nav = tv { WideTile(Held.Video(video), null, video.title, null, { details++ }) }
        val resume = Route.Player("video", 60_000, title = "The dishwasher video")
        val tile = rule.onNode(hasClickAction() and hasText(video.title))
        tile.requestFocus()
        tile.performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()
        assertEquals(1, details)
        assertEquals(emptyList<Route>(), nav.stack.toList())
        assertEquals(listOf(1, 1), pressEachPlayKey(video.title) { details })
        assertEquals(listOf(resume, resume), nav.stack.toList())
    }

    @Test
    fun aPlayKeyTunesInToAStationTileAsItsCenterDoes() {
        val station =
            StationJson.decode<Station>(
                StationJson.station("3", StationJson.onAir("off_schedule"), name = "Lantern TV"),
            )
        val nav = tv { StationTile(station) }
        val tile = rule.onNode(hasClickAction() and hasText("Lantern TV"))
        tile.requestFocus()
        tile.performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()
        assertEquals(listOf(Route.Tune(station)), nav.stack.toList())
        nav.back()
        pressEachPlayKey("Lantern TV") { nav.stack.size }
        assertEquals(listOf(Route.Tune(station), Route.Tune(station)), nav.stack.toList())
    }

    @Test
    fun aStationsPauseShowsButCannotBePressed() {
        tv { TvStationPause() }
        rule.onNodeWithContentDescription("Pause").assertIsDisplayed().assertIsNotEnabled()
    }

    private fun pressCenter(label: String) {
        val control = rule.onNode(hasClickAction() and hasText(label))
        control.requestFocus()
        control.performKeyInput { pressKey(Key.DirectionCenter) }
        rule.waitForIdle()
    }

    @Test
    fun centerOnATileWhoseTapPlaysOpensItsDetailsAndOnlyThePlayKeyPlays() {
        var plays = 0
        var details = 0
        tv {
            WideTile(
                Held.Artist("artist", "Artist"),
                null,
                "Artist",
                null,
                { plays++ },
                plays = "Play",
                details = { details++ },
            )
        }
        pressCenter("Artist")
        assertEquals(1, details)
        assertEquals(0, plays)
        assertEquals(listOf(1, 2), pressEachPlayKey("Artist") { plays })
        assertEquals(1, details)
    }

    @Test
    fun aPlayKeyOnAPlaylistsTitleRowRunsTheRowsPlayKeyInPlaceOfTheTitlesPlay() {
        var opens = 0
        var plays = 0
        val nav = tv {
            MediaRow(
                "Arrival",
                "Movie",
                { opens++ },
                {},
                held = Held.Title(item("Arrival", ItemKind.movie)),
                playKey = { plays++ },
            )
        }
        assertEquals(listOf(1, 2), pressEachPlayKey("Arrival") { plays })
        assertEquals("the title alone never plays", emptyList<Route>(), nav.stack.toList())
        pressCenter("Arrival")
        assertEquals(1, opens)
        assertEquals(2, plays)
    }

    @Test
    fun aPlayKeyOnAPlaylistsSongRowRunsTheRowsPlayKey() {
        var plays = 0
        tv { MediaRow("Blackbird", "The Beatles", { plays++ }, {}, playKey = { plays += 10 }) }
        assertEquals(listOf(10, 20), pressEachPlayKey("Blackbird") { plays })
    }

    @Test
    fun aPlayKeyOnARoundRunsItsPlayKeyAndCenterOpensIt() {
        var opens = 0
        var plays = 0
        tv { Round(null, "artist", "Artist", false, playKey = { plays++ }) { opens++ } }
        assertEquals(listOf(1, 2), pressEachPlayKey("Artist") { plays })
        pressCenter("Artist")
        assertEquals(1, opens)
        assertEquals(2, plays)
    }

    @Test
    fun aPlayKeyLeavesARoundWithNothingToPlay() {
        var opens = 0
        tv { Round(null, "person", "Person", false) { opens++ } }
        assertEquals(listOf(0, 0), pressEachPlayKey("Person") { opens })
    }

    @Test
    fun aPlayKeyOnASongRowPlaysOnAsItsCenterDoesNotTheSongAlone() {
        var plays = 0
        val song =
            MusicSong(
                id = "song",
                libraryId = "library",
                albumId = "album",
                albumTitle = "In Rainbows",
                albumArtistId = "artist",
                artistId = "artist",
                artistName = "Radiohead",
                title = "Nude",
                lossless = false,
            )
        tv { SongRow(song, 3, false) { plays++ } }
        assertEquals(listOf(1, 2), pressEachPlayKey("Nude") { plays })
        pressCenter("Nude")
        assertEquals(3, plays)
    }

    @Test
    fun aPlayKeyInSearchPlaysTheTileAloneAndElsewhereLetsItGoOn() {
        val video =
            YouTubeVideo(
                id = "video",
                libraryId = "library",
                channelId = "channel",
                channelTitle = "Workbench Weekly",
                title = "The dishwasher video",
                watched = false,
                positionMs = 60_000,
                addedAt = OffsetDateTime.parse("2026-11-20T00:00:00Z"),
            )
        val nav = tv {
            PlaysAlone {
                WideTile(Held.Video(video), null, video.title, null, {})
                WideTile(Held.Title(item("Arrival", ItemKind.movie)), null, "Arrival", null, {})
            }
        }
        pressEachPlayKey(video.title) { 0 }
        pressEachPlayKey("Arrival") { 0 }
        val alone = Route.Player("video", 60_000, title = video.title, alone = true)
        val arrival = Route.Player("Arrival", 0, alone = true)
        assertEquals(listOf(alone, alone, arrival, arrival), nav.stack.toList())
    }
}

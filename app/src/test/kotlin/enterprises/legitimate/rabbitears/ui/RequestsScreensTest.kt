package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.requestFocus
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.DownloadTitle
import enterprises.legitimate.rabbitears.api.models.TitleKind
import enterprises.legitimate.rabbitears.kit.ActionQueue
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.CatalogModel
import enterprises.legitimate.rabbitears.kit.DownloadStore
import enterprises.legitimate.rabbitears.kit.FakeServer
import enterprises.legitimate.rabbitears.kit.Json
import enterprises.legitimate.rabbitears.kit.MemoryCredentialStore
import enterprises.legitimate.rabbitears.kit.ProfileMemory
import enterprises.legitimate.rabbitears.kit.Replica
import enterprises.legitimate.rabbitears.kit.ServerRoute
import enterprises.legitimate.rabbitears.kit.TitleState
import enterprises.legitimate.rabbitears.kit.uid
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/** Requests' screens on a phone and, by remote, a television. */
@OptIn(ExperimentalTestApi::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h1600dp")
class RequestsScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val server = FakeServer()

    /** A session leaves its route where the next test would find it. */
    @After
    fun tearDown() {
        ServerRoute.current = null
    }

    private val address = "http://192.168.1.20:8477"
    private val store =
        MemoryCredentialStore().apply {
            server = address
            token = "t1"
            setProfileMemory("$address/1", ProfileMemory())
        }

    private fun title(kind: String, id: Int, name: String, extra: String = "") =
        """{"kind":"$kind","tmdbId":$id,"title":"$name","releaseDate":"2021-10-22"$extra}"""

    private fun downloaded(): DownloadStore {
        val downloads = DownloadStore(Files.createTempDirectory("screens").toFile())
        val dune =
            DownloadTitle(
                "1",
                DownloadTitle.Kind.movie,
                "1",
                available = true,
                watched = false,
                positionMs = 0,
                runtimeMs = 1,
            )
        downloads.put("1", DownloadTarget(itemId = "1"), "Dune", listOf(dune))
        downloads.setTitle("1") { it.copy(state = TitleState.OnDevice, file = "1.mp4") }
        return downloads
    }

    private fun navigator(offline: Boolean = false): Navigator = runBlocking {
        server.on("GET /me", body = Json.me(requests = true))
        val app = AppModel(store, "Pixel", server.http, downloaded())
        app.restore()
        if (offline) goOffline(app)
        val replica = Replica(Files.createTempDirectory("screens").toFile())
        Navigator(app, CatalogModel(server.api(), replica, ActionQueue(replica, server.api()), "1"))
    }

    /** The server stops answering, which a device with something downloaded browses offline. */
    private fun goOffline(app: AppModel) = runBlocking {
        server.before = { throw IOException("no route to host") }
        runCatching { app.api!!.call { libraries.listLibraries(limit = 1, offset = 0) } }
        assertTrue(app.offline)
    }

    private fun show(nav: Navigator, tv: Boolean, content: @Composable () -> Unit) {
        rule.setContent {
            CompositionLocalProvider(LocalNav provides nav, LocalTv provides tv) { content() }
        }
        rule.waitForIdle()
    }

    private fun await(text: String) = waitFor(text) { has(text) }

    /**
     * Waits for [until], moving the test clock on, which the search pause runs by, and idling the
     * main looper, which the answers of the server's threads come back on; else fails with what the
     * screen showed.
     */
    private fun waitFor(what: String, until: () -> Boolean) {
        val end = System.nanoTime() + 30_000_000_000L
        while (true) {
            rule.mainClock.advanceTimeBy(50)
            rule.runOnIdle { Snapshot.sendApplyNotifications() }
            rule.waitForIdle()
            if (until()) return
            if (System.nanoTime() > end)
                throw AssertionError("Never: $what\n" + rule.onRoot().printToString())
            Thread.sleep(50)
        }
    }

    private fun has(text: String) =
        rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()

    private val rows =
        """{"rows":[""" +
            """{"id":"trending","titles":[${title("movie", 1, "Dune", ""","request":{"id":"r1","status":"pending","mine":true}""")},""" +
            """${title("show", 2, "Andor")}]},""" +
            """{"id":"popular_movies","titles":[]},""" +
            """{"id":"staff_picks","titles":[${title("movie", 3, "Arrival", ""","itemId":"40"""")}]}]}"""

    @Test
    fun browseShowsEachRowWithItsTitlesCaptionsAndStatusAndLeavesEmptyRowsOut() {
        server.on("GET /discover", body = rows)
        val nav = navigator()
        runBlocking { nav.discover.load() }
        show(nav, tv = false) { RequestsBrowse() }
        await("Trending")
        await("Dune")
        listOf("staff_picks", "Andor", "Arrival", "Requested", "Available").forEach {
            assertTrue(it, has(it))
        }
        assertTrue(has("Movie · 2021"))
        assertTrue(has("TV · 2021"))
        assertTrue("an empty row is left out", !has("Popular movies"))
        rule.onNodeWithText("Search movies and TV to request").assertExists()
    }

    @Test
    fun aRemoteOpensATitleAndASearchGroupsMoviesThenTv() {
        server.on("GET /discover", body = rows)
        server.on(
            "GET /discover/search",
            body =
                """{"titles":[${title("show", 2, "Andor")},${title("movie", 1, "Dune")}],""" +
                    """"page":1,"pages":1}""",
        )
        val nav = navigator()
        runBlocking { nav.discover.load() }
        show(nav, tv = true) { RequestsBrowse() }
        await("Dune")
        rule.onNode(hasText("Dune") and hasClickAction()).requestFocus()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        waitFor("a page opened") { nav.stack.isNotEmpty() }
        assertEquals(listOf<Route>(Route.RequestTitle(TitleKind.movie, 1)), nav.stack.toList())
    }

    @Test
    fun aQueryShowsItsTitlesMoviesThenTvAndSaysWhenNothingMatches() {
        server.on("GET /discover", body = rows)
        server.on(
            "GET /discover/search",
            body =
                """{"titles":[${title("show", 2, "Andor")},${title("movie", 1, "Dune")}],""" +
                    """"page":1,"pages":1}""",
        )
        val nav = navigator()
        runBlocking { nav.discover.load() }
        show(nav, tv = false) { RequestsBrowse() }
        await("Dune")
        rule.onNodeWithContentDescription("Search Requests").performTextInput("a")
        waitFor("the Movies and TV groups") { has("Movies") && has("TV") }
        assertTrue(!has("Trending"))
        server.on("GET /discover/search", body = """{"titles":[],"page":1,"pages":1}""")
        rule.onNodeWithContentDescription("Search Requests").performTextInput("zz")
        await("Nothing matches “azz”.")
    }

    @Test
    fun offlineBrowseIsDimmedAndSaysItNeedsTheServer() {
        show(navigator(offline = true), tv = false) { RequestsBrowse() }
        assertTrue(has("Needs the server"))
        rule.onNodeWithContentDescription("Search Requests").assertIsNotEnabled()
    }

    private fun mine(vararg requests: String) =
        server.on("GET /requests", body = """{"items":[${requests.joinToString(",")}]}""")

    private fun request(id: String, name: String, status: String = "pending", extra: String = "") =
        """{"id":"$id","kind":"movie","tmdbId":5,"title":"$name","status":"$status","seasons":[],""" +
            """"mine":true,"createdAt":"${Json.T}","modifiedAt":"${Json.T}"$extra}"""

    @Test
    fun myRequestsListsEachWithItsReasonAndWithdrawRemovesTheRow() {
        mine(
            request("r1", "Dune", "declined", ""","reason":"Too long""""),
            request("r2", "Arrival"),
        )
        server.on("DELETE /requests/r1", 204)
        val nav = navigator()
        runBlocking { nav.myRequests.load() }
        show(nav, tv = true) { MyRequests() }
        await("Dune")
        assertTrue(has("Declined"))
        assertTrue(has("Reason Too long"))
        rule.onNodeWithContentDescription("Withdraw Dune").requestFocus()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        waitFor("Dune withdrawn") { nav.myRequests.items?.map { it.id } == listOf("r2") }
        assertTrue(has("Arrival"))
        assertEquals("withdraw=true", server.called("DELETE /requests/r1").single().query)
    }

    @Test
    fun myRequestsSaysWhenThereAreNone() {
        mine()
        show(navigator(), tv = false) { MyRequests() }
        await("You have not requested anything yet.")
    }

    @Test
    fun aServerThatGoesOutOfReachDimsWithdrawAndSaysItNeedsTheServer() {
        val nav = navigator()
        mine(request("r1", "Dune"))
        runBlocking { nav.myRequests.load() }
        show(nav, tv = false) { MyRequests() }
        await("Dune")
        rule.onNodeWithContentDescription("Withdraw Dune").assertIsEnabled()
        goOffline(nav.app)
        await("Needs the server")
        rule.onNodeWithContentDescription("Withdraw Dune").assertIsNotEnabled()
        assertTrue("what was read stays", has("Dune"))
    }

    private fun details(
        kind: String,
        id: Int,
        name: String,
        seasons: String = "[]",
        extra: String = "",
    ) =
        """{"kind":"$kind","tmdbId":$id,"title":"$name","genres":["Drama"],"seasons":$seasons,""" +
            """"overview":"About it.","releaseDate":"2021-10-22","runtimeMinutes":155$extra}"""

    @Test
    fun aMoviePageAsksOnceAndThenShowsItsState() {
        server.on("GET /discover/movies/1", body = details("movie", 1, "Dune"))
        server.on(
            "POST /requests",
            201,
            request("r1", "Dune").replace("\"tmdbId\":5", "\"tmdbId\":1"),
        )
        show(navigator(), tv = false) { RequestTitleScreen(Route.RequestTitle(TitleKind.movie, 1)) }
        await("Dune (2021)")
        assertTrue(has("2h 35m · Drama · Released Oct 22, 2021"))
        rule.onNode(hasText("Request") and hasClickAction()).performClick()
        await("Requested")
        assertEquals(1, server.called("POST /requests").size)
    }

    @Test
    fun aTitleTheLibraryHasButTheReplicaLacksOpensAPageThatSaysAvailable() {
        server.on(
            "GET /discover/movies/1",
            body = details("movie", 1, "Dune", extra = ""","itemId":"${uid(40)}""""),
        )
        val nav = navigator()
        show(nav, tv = false) { RequestTitleScreen(Route.RequestTitle(TitleKind.movie, 1)) }
        await("Dune (2021)")
        await("Available")
        rule.onNode(hasText("Available") and hasClickAction()).assertDoesNotExist()
        rule.onNode(hasText("Request") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun aShowPageLocksHeldSeasonsAndSendsThePickedOnes() {
        val seasons =
            """[{"number":1,"name":"Season 1","episodes":8,"available":true,"requested":false},""" +
                """{"number":2,"name":"Season 2","episodes":8,"available":false,"requested":false}]"""
        server.on("GET /discover/shows/2", body = details("show", 2, "Andor", seasons))
        server.on(
            "POST /requests",
            201,
            """{"id":"r1","kind":"show","tmdbId":2,"title":"Andor","status":"pending",""" +
                """"seasons":[{"number":2,"available":false}],"mine":true,""" +
                """"createdAt":"${Json.T}","modifiedAt":"${Json.T}"}""",
        )
        show(navigator(), tv = true) { RequestTitleScreen(Route.RequestTitle(TitleKind.show, 2)) }
        await("Season 2")
        rule.onNode(hasText("Season 1") and hasClickAction()).assertIsOn().assertIsNotEnabled()
        rule.onNode(hasText("Season 2") and hasClickAction()).assertIsOff().assertIsEnabled()
        assertTrue(has("Nothing new to request"))
        rule.onNode(hasText("Request") and hasClickAction()).assertIsNotEnabled()
        rule.onNode(hasText("Season 2") and hasClickAction()).requestFocus()
        rule.onRoot().performKeyInput { pressKey(Key.DirectionCenter) }
        waitFor("one season picked") { has("1 season selected") }
        rule.onNode(hasText("Request") and hasClickAction()).assertIsEnabled().performClick()
        waitFor("the request sent") { server.called("POST /requests").isNotEmpty() }
        assertTrue(server.called("POST /requests").single().body.contains("\"seasons\":[2]"))
    }

    @Test
    fun offlineAMoviePageCannotAskAndSaysItNeedsTheServer() {
        server.on("GET /discover/movies/1", body = details("movie", 1, "Dune"))
        val nav = navigator()
        show(nav, tv = false) { RequestTitleScreen(Route.RequestTitle(TitleKind.movie, 1)) }
        await("Dune (2021)")
        rule.onNode(hasText("Request") and hasClickAction()).assertIsEnabled()
        goOffline(nav.app)
        await("Needs the server")
        rule.onNode(hasText("Request") and hasClickAction()).assertIsNotEnabled()
    }

    @Test
    fun aPageReachedOfflineWithNothingReadSaysItNeedsTheServer() {
        show(navigator(offline = true), tv = false) {
            RequestTitleScreen(Route.RequestTitle(TitleKind.movie, 1))
        }
        assertTrue(has("Needs the server"))
    }
}

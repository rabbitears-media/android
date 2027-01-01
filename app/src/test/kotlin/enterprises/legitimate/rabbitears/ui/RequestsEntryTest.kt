package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.DownloadTitle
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

/** The profile menu's Requests, the web client's account menu's nearest equivalent. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RequestsEntryTest {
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

    /** A device with Dune downloaded, so a server out of reach is offline. */
    private fun downloaded(): DownloadStore {
        val downloads = DownloadStore(Files.createTempDirectory("entry").toFile())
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

    /** Helga browsing, with Me's requests as [requests] and the server's features as [features]. */
    private fun navigator(
        requests: Boolean,
        features: String = """["request-withdraw"]""",
        offline: Boolean = false,
    ): Navigator = runBlocking {
        server.on(
            "GET /health",
            200,
            """{"status":"ok","version":"0.64.0","setupRequired":false,"passwordReset":false,""" +
                """"features":$features}""",
        )
        server.on("GET /me", body = Json.me(requests = requests))
        val app = AppModel(store, "Pixel", server.http, downloaded())
        app.restore()
        if (offline) {
            server.before = { throw IOException("no route to host") }
            runCatching { app.api!!.call { libraries.listLibraries(limit = 1, offset = 0) } }
            assertTrue(app.offline)
        }
        val replica = Replica(Files.createTempDirectory("entry").toFile())
        Navigator(app, CatalogModel(server.api(), replica, ActionQueue(replica, server.api()), "1"))
    }

    private fun openMenu(nav: Navigator) {
        rule.setContent { CompositionLocalProvider(LocalNav provides nav) { ProfileButton() } }
        rule.onNodeWithContentDescription("Profile: Helga").performClick()
    }

    @Test
    fun theProfileMenuOffersRequestsAndItOpensBrowse() {
        val nav = navigator(requests = true)
        openMenu(nav)
        rule.onNodeWithText("Requests").assertIsEnabled().performClick()
        rule.waitForIdle()
        assertEquals(listOf<Route>(Route.RequestsBrowse), nav.stack.toList())
    }

    @Test
    fun itIsNotOfferedWhileMeSaysRequestsAreOff() {
        openMenu(navigator(requests = false))
        rule.onNodeWithText("Settings").assertExists()
        rule.onNodeWithText("Requests").assertDoesNotExist()
    }

    @Test
    fun itIsNotOfferedByAServerThatDoesNotListWithdrawing() {
        openMenu(navigator(requests = true, features = "[]"))
        rule.onNodeWithText("Settings").assertExists()
        rule.onNodeWithText("Requests").assertDoesNotExist()
    }

    @Test
    fun offlineItIsDimmedAndSaysItNeedsTheServer() {
        val nav = navigator(requests = true, offline = true)
        openMenu(nav)
        rule.onNodeWithText("Needs the server").assertExists()
        rule.onNodeWithText("Requests").assertIsNotEnabled().performClick()
        rule.waitForIdle()
        assertEquals(emptyList<Route>(), nav.stack.toList())
    }
}

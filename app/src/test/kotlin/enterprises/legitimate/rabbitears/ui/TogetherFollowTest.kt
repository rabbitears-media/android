package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import enterprises.legitimate.rabbitears.kit.ActionQueue
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.CatalogModel
import enterprises.legitimate.rabbitears.kit.FakeServer
import enterprises.legitimate.rabbitears.kit.Json
import enterprises.legitimate.rabbitears.kit.MemoryCredentialStore
import enterprises.legitimate.rabbitears.kit.Replica
import enterprises.legitimate.rabbitears.kit.uid
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TogetherFollowTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val server = FakeServer().apply { on("GET /watch-together", body = Json.page()) }
    private var shown by mutableStateOf(true)

    private fun asks() = server.called("GET /watch-together").size

    /** The asks go out on another dispatcher, which waiting for idle does not cover. */
    private fun waitForAsks(count: Int) = rule.waitUntil(10_000) { asks() == count }

    @Test
    fun aTitlesPageUnderAPlayerAsksNothingAndAsksOnceAsItShowsAgain() {
        val replica = Replica(Files.createTempDirectory("together-follow").toFile())
        val catalog =
            CatalogModel(server.api(), replica, ActionQueue(replica, server.api()), uid(1))
        val nav = Navigator(AppModel(MemoryCredentialStore(), "Pixel", server.http), catalog)
        rule.setContent {
            CompositionLocalProvider(LocalNav provides nav, LocalTabShown provides shown) {
                rememberTogether(uid(20))
            }
        }
        waitForAsks(1)

        shown = false
        rule.waitForIdle()
        rule.runOnUiThread { nav.app.live.tell(emptyList()) }
        rule.waitForIdle()
        Thread.sleep(WAIT_MS)
        assertEquals("covered, it neither polls nor hears the server's events", 1, asks())

        shown = true
        rule.waitForIdle()
        waitForAsks(2)
        Thread.sleep(WAIT_MS)
        assertEquals("one ask for what was missed", 2, asks())
    }

    private companion object {
        /** How long an ask that must not come is waited for. */
        const val WAIT_MS = 1_000L
    }
}

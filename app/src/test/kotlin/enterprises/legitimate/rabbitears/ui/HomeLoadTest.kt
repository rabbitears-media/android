package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import enterprises.legitimate.rabbitears.kit.ActionQueue
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.CatalogModel
import enterprises.legitimate.rabbitears.kit.FakeServer
import enterprises.legitimate.rabbitears.kit.MemoryCredentialStore
import enterprises.legitimate.rabbitears.kit.Replica
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HomeLoadTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val server = FakeServer().apply { on("GET /profiles/1/home", body = """{"rows":[]}""") }
    private var shown by mutableStateOf(true)

    private fun asks() = server.called("GET /profiles/1/home").size

    private fun show(on: Boolean) {
        shown = on
        rule.waitForIdle()
    }

    /** As under the player, whose progress keeps moving what Home is asked again for. */
    @Test
    fun homeOutOfViewAsksNothingAndAsksOnceAsItShowsAgain() {
        val replica = Replica(Files.createTempDirectory("home-load").toFile())
        val catalog = CatalogModel(server.api(), replica, ActionQueue(replica, server.api()), "1")
        val nav = Navigator(AppModel(MemoryCredentialStore(), "Pixel", server.http), catalog)
        rule.setContent {
            CompositionLocalProvider(LocalNav provides nav, LocalTabShown provides shown) {
                HomeLoad(nav)
            }
        }
        // The ask goes out on the IO dispatcher, which waiting for idle does not cover.
        rule.waitUntil(ASK_MS) { asks() == 1 }
        show(false)
        rule.runOnUiThread { nav.app.live.tell(emptyList()) }
        rule.waitForIdle()
        Thread.sleep(WAIT_MS)
        assertEquals(1, asks())
        show(true)
        rule.waitUntil(ASK_MS) { asks() == 2 }
        show(false)
        show(true)
        Thread.sleep(WAIT_MS)
        assertEquals("nothing moved while out of view", 2, asks())
    }

    @Test
    fun homeAsksOnceAsItShowsAndAgainEachTimeTheAppComesBack() {
        val replica = Replica(Files.createTempDirectory("home-load").toFile())
        val catalog = CatalogModel(server.api(), replica, ActionQueue(replica, server.api()), "1")
        val nav = Navigator(AppModel(MemoryCredentialStore(), "Pixel", server.http), catalog)
        rule.setContent {
            CompositionLocalProvider(LocalNav provides nav, LocalTabShown provides shown) {
                HomeLoad(nav)
            }
        }
        rule.waitUntil(ASK_MS) { asks() == 1 }
        Thread.sleep(WAIT_MS)
        assertEquals("the first start is the showing's own", 1, asks())
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        rule.waitUntil(ASK_MS) { asks() == 2 }
    }

    private companion object {
        /** How long an ask may take to arrive. */
        const val ASK_MS = 10_000L

        /** How long an ask that must not come is waited for. */
        const val WAIT_MS = 1_000L
    }
}

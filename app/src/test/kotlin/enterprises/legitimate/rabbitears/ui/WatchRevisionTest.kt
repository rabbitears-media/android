package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import enterprises.legitimate.rabbitears.kit.ActionQueue
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.CatalogModel
import enterprises.legitimate.rabbitears.kit.FakeServer
import enterprises.legitimate.rabbitears.kit.MemoryCredentialStore
import enterprises.legitimate.rabbitears.kit.Replica
import enterprises.legitimate.rabbitears.kit.uid
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WatchRevisionTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val server = FakeServer()
    private var shown by mutableStateOf(true)
    private var compositions = 0
    private val revisions = mutableListOf<Int>()
    private lateinit var nav: Navigator

    @Before
    fun setUp() {
        val replica = Replica(Files.createTempDirectory("watch-revision").toFile())
        val catalog =
            CatalogModel(server.api(), replica, ActionQueue(replica, server.api()), uid(1))
        nav = Navigator(AppModel(MemoryCredentialStore(), "Pixel", server.http), catalog)
        nav.app.live.profile = uid(1)
    }

    private fun show(aggregate: Boolean = false) = rule.setContent {
        CompositionLocalProvider(LocalNav provides nav, LocalTabShown provides shown) {
            val revision =
                rememberWatchRevision({ setOf(uid(20)) }, aggregate = aggregate, key = "list")
            compositions++
            SideEffect { revisions += revision }
        }
    }

    private fun watched(item: Int) {
        val rows = mapOf("watch_state" to setOf(listOf<Any>(uid(1), uid(item))))
        rule.runOnUiThread { nav.app.live.changed(Replica.Change(Replica.Group.Watched, rows)) }
        rule.waitForIdle()
    }

    private fun showing(on: Boolean) {
        shown = on
        rule.waitForIdle()
    }

    @Test
    fun aChangeToWhatItShowsMovesTheRevisionAtOnce() {
        show()
        assertEquals(0, revisions.last())
        watched(20)
        assertEquals(1, revisions.last())
    }

    @Test
    fun aChangeHeardOutOfViewMovesItOnceOnReturn() {
        show()
        showing(false)
        watched(20)
        watched(20)
        assertEquals("nothing read while not shown", 0, revisions.last())

        showing(true)
        assertEquals("one read for both", 1, revisions.last())
        showing(false)
        showing(true)
        assertEquals(1, revisions.last())
    }

    @Test
    fun aChangeToAnotherItemDoesNotComposeTheScreenShowingTheList() {
        show()
        val composed = compositions

        watched(21)
        watched(22)

        assertEquals(composed, compositions)
        assertEquals(0, revisions.last())
    }
}

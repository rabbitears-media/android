package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.unit.dp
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
class CoveredTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var covered by mutableStateOf(false)
    private var builds = 0
    private var disposals = 0

    private fun cover(on: Boolean) {
        covered = on
        rule.waitForIdle()
    }

    @Test
    fun whatIsCoveredIsKeptOutOfViewAndShowsAgainAsItWas() {
        rule.setContent {
            Covered(covered) {
                DisposableEffect(Unit) {
                    builds++
                    onDispose { disposals++ }
                }
                Text("Home")
            }
        }
        cover(true)
        rule.onNodeWithText("Home").assertIsNotDisplayed()
        cover(false)
        rule.onNodeWithText("Home").assertIsDisplayed()
        assertEquals(1, builds)
        assertEquals(0, disposals)
    }

    @Test
    fun whatIsCoveredIsNotShownAndShownAgainOnceUncovered() {
        val seen = mutableListOf<Boolean>()
        rule.setContent {
            Covered(covered) {
                val shown = LocalTabShown.current
                SideEffect { seen += shown }
            }
        }
        assertEquals(true, seen.last())
        cover(true)
        assertEquals(false, seen.last())
        cover(false)
        assertEquals(true, seen.last())
    }

    @Test
    fun aKeptTabInViewUnderAPlayerIsNotShownEither() {
        val seen = mutableListOf<Boolean>()
        rule.setContent {
            Covered(covered) {
                KeptTabs(Tab.Home, true, listOf(Tab.Home, Tab.Movies)) {
                    val shown = LocalTabShown.current
                    SideEffect { seen += shown }
                }
            }
        }
        assertEquals(true, seen.last())
        cover(true)
        assertEquals(false, seen.last())
        cover(false)
        assertEquals(true, seen.last())
    }

    @Test
    fun whatIsCoveredHearsNoBack() {
        var backs = 0
        rule.setContent { Covered(covered) { BackHandler { backs++ } } }
        cover(true)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(0, backs)
        cover(false)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(1, backs)
    }

    /** As Back from the player shows the details page again with its Play focused. */
    @Test
    fun theLiftedControlLastFocusedTakesFocusBackAsTheCoverGoes() {
        rule.setContent {
            val input = LocalInputModeManager.current
            SideEffect { input.requestInputMode(InputMode.Keyboard) }
            Box {
                Covered(covered) {
                    Column {
                        Box(Modifier.size(40.dp).testTag("Details").focusLift().focusable())
                        Box(Modifier.size(40.dp).testTag("Play").focusLift().focusable())
                    }
                }
                if (covered) {
                    val player = remember { FocusRequester() }
                    Box(Modifier.size(40.dp).testTag("Player").focusRequester(player).focusable())
                    LaunchedEffect(Unit) { player.requestFocus() }
                }
            }
        }
        rule.onNodeWithTag("Play").requestFocus()
        cover(true)
        rule.onNodeWithTag("Player").assertIsFocused()
        cover(false)
        rule.onNodeWithTag("Play").assertIsFocused()
    }

    /** A phone turned on its side for the player has the rail in place of the bottom bar. */
    @Test
    fun theDestinationIsKeptAsTheBottomBarGivesWayToTheRail() {
        val server = FakeServer()
        val replica = Replica(Files.createTempDirectory("covered").toFile())
        val catalog = CatalogModel(server.api(), replica, ActionQueue(replica, server.api()), "1")
        val nav = Navigator(AppModel(MemoryCredentialStore(), "Pixel", server.http), catalog)
        var width by mutableStateOf(WidthClass.Compact)
        rule.setContent {
            CompositionLocalProvider(LocalNav provides nav, LocalWidth provides width) {
                Frame(listOf(Tab.Home, Tab.Movies), Tab.Home, {}, null) { modifier, _, _ ->
                    Box(modifier) {
                        DisposableEffect(Unit) {
                            builds++
                            onDispose { disposals++ }
                        }
                    }
                }
            }
        }
        width = WidthClass.Medium
        rule.waitForIdle()
        width = WidthClass.Compact
        rule.waitForIdle()
        assertEquals(1, builds)
        assertEquals(0, disposals)
    }
}

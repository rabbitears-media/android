package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalFocusManager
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
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KeptTabsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var current by mutableStateOf(Tab.Home)
    private var shown by mutableStateOf(true)
    private var tabs by mutableStateOf(listOf(Tab.Home, Tab.Movies, Tab.Music))
    private val builds = mutableMapOf<Tab, Int>()
    private val disposals = mutableMapOf<Tab, Int>()

    private fun kept(content: @androidx.compose.runtime.Composable (Tab) -> Unit = {}) =
        rule.setContent {
            val input = LocalInputModeManager.current
            SideEffect { input.requestInputMode(InputMode.Keyboard) }
            KeptTabs(current, shown, tabs) { tab ->
                DisposableEffect(Unit) {
                    builds.merge(tab, 1, Int::plus)
                    onDispose { disposals.merge(tab, 1, Int::plus) }
                }
                Column {
                    Text("${tab.name} content")
                    content(tab)
                }
            }
        }

    private fun show(tab: Tab) {
        current = tab
        rule.waitForIdle()
    }

    @Test
    fun eachTabIsBuiltOnItsFirstShowingAndKeptWithOnlyTheCurrentOneInView() {
        kept()
        show(Tab.Movies)
        show(Tab.Home)
        show(Tab.Movies)
        assertEquals(mapOf(Tab.Home to 1, Tab.Movies to 1), builds)
        assertEquals(emptyMap<Tab, Int>(), disposals)
        rule.onNodeWithText("Movies content").assertIsDisplayed()
        rule.onNodeWithText("Home content").assertIsNotDisplayed()
        rule.onNodeWithText("Music content").assertDoesNotExist()
    }

    @Test
    fun aScreenOverATabHidesItAndKeepsIt() {
        kept()
        shown = false
        rule.waitForIdle()
        rule.onNodeWithText("Home content").assertIsNotDisplayed()
        shown = true
        rule.waitForIdle()
        rule.onNodeWithText("Home content").assertIsDisplayed()
        assertEquals(mapOf(Tab.Home to 1), builds)
        assertEquals(emptyMap<Tab, Int>(), disposals)
    }

    @Test
    fun aTabNoLongerOfferedGoesAwayAndIsBuiltAgainIfItReturns() {
        kept()
        show(Tab.Music)
        show(Tab.Home)
        tabs = listOf(Tab.Home, Tab.Movies)
        rule.waitForIdle()
        assertEquals(mapOf(Tab.Music to 1), disposals)
        tabs = listOf(Tab.Home, Tab.Movies, Tab.Music)
        show(Tab.Music)
        assertEquals(2, builds[Tab.Music])
    }

    @Test
    fun onlyTheTabInViewHearsBack() {
        val backs = mutableMapOf<Tab, Int>()
        kept { tab -> BackHandler { backs.merge(tab, 1, Int::plus) } }
        show(Tab.Movies)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(mapOf(Tab.Movies to 1), backs)
    }

    @Test
    fun aHiddenTabHearsNoBackThoughTheTabInViewHasNoHandler() {
        val backs = mutableMapOf<Tab, Int>()
        kept { tab -> if (tab == Tab.Home) BackHandler { backs.merge(tab, 1, Int::plus) } }
        show(Tab.Movies)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        assertEquals(emptyMap<Tab, Int>(), backs)
    }

    @Test
    fun focusNeverMovesIntoAHiddenTab() {
        var move: ((FocusDirection) -> Boolean)? = null
        val focused = mutableSetOf<Tab>()
        kept { tab ->
            move = LocalFocusManager.current.let { focus -> { focus.moveFocus(it) } }
            Box(
                Modifier.size(40.dp)
                    .testTag("${tab.name} tile")
                    .onFocusChanged { if (it.isFocused) focused += tab }
                    .focusable(),
            )
        }
        show(Tab.Movies)
        rule.onNodeWithTag("Movies tile").requestFocus()
        listOf(FocusDirection.Next, FocusDirection.Previous, FocusDirection.Up, FocusDirection.Down)
            .forEach {
                rule.runOnUiThread { move?.invoke(it) }
                rule.waitForIdle()
            }
        assertEquals(setOf(Tab.Movies), focused)
    }

    @Test
    fun theTileThatOpenedAScreenTakesFocusBackWhenItsTabShowsAgain() {
        rule.setContent {
            val input = LocalInputModeManager.current
            SideEffect { input.requestInputMode(InputMode.Keyboard) }
            val states = rememberSaveableStateHolder()
            KeptTabs(current, shown, tabs) { tab ->
                TvTab(states, tab) {
                    Column {
                        Box(Modifier.size(40.dp).testTag("${tab.name} first").focusable())
                        val opener = rememberTvOpener()
                        val open = opener!!.opening { shown = false }
                        Box(
                            Modifier.size(40.dp)
                                .testTag("${tab.name} opener")
                                .tvOpener(opener)
                                .focusable(),
                        )
                        DisposableEffect(Unit) {
                            openers[tab] = open
                            onDispose {}
                        }
                    }
                }
            }
        }
        rule.onNodeWithTag("Home first").requestFocus()
        rule.runOnUiThread { openers.getValue(Tab.Home)() }
        rule.waitForIdle()
        shown = true
        rule.waitForIdle()
        rule.onNodeWithTag("Home opener").assertIsFocused()
    }

    private val openers = mutableMapOf<Tab, () -> Unit>()
}

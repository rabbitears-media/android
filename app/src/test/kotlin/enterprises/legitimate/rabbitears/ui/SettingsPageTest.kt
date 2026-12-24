package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.kit.ActionQueue
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.CatalogModel
import enterprises.legitimate.rabbitears.kit.FakeServer
import enterprises.legitimate.rabbitears.kit.Json
import enterprises.legitimate.rabbitears.kit.MemoryCredentialStore
import enterprises.legitimate.rabbitears.kit.Replica
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode

/**
 * A television's Settings move through three levels in panels, as Roku's; a phone's stay a list of
 * pages.
 */
@OptIn(ExperimentalTestApi::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w960dp-h540dp")
class SettingsPageTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val server = FakeServer()
    private val app = AppModel(MemoryCredentialStore(), "Pixel", server.http)

    private fun navigator(): Navigator = runBlocking {
        server.on(
            "POST /auth/sign-in",
            201,
            """{"token":"t1","me":${Json.me(1, Json.account("1", "Helga"))}}""",
        )
        app.signIn("192.168.1.20", "a@example.com", "pw")
        server.on("POST /profiles/1/unlock", 204)
        app.choose(app.profiles.single())
        val replica = Replica(Files.createTempDirectory("settings").toFile())
        Navigator(app, CatalogModel(server.api(), replica, ActionQueue(replica, server.api()), "1"))
    }

    private fun show(tv: Boolean, content: @Composable () -> Unit) {
        val nav = navigator()
        rule.setContent {
            CompositionLocalProvider(LocalNav provides nav, LocalTv provides tv) { content() }
        }
        rule.waitForIdle()
    }

    private fun bounds(text: String): DpRect = rule.onNodeWithText(text).getBoundsInRoot()

    private fun press(key: Key) {
        rule.onRoot().performKeyInput { pressKey(key) }
        rule.waitForIdle()
    }

    private fun focusedRow(text: String) =
        rule.onNode(hasText(text) and hasClickAction()).assertIsFocused()

    private fun back() {
        rule.runOnIdle { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    @Test
    fun aTelevisionsSettingsOpenOnTheSectionsWithTheFocusedOnesRowsBeside() {
        show(tv = true) { Preferences(null) }
        focusedRow("Browsing")
        rule.onAllNodesWithText("Helga").assertCountEquals(1)
        assertTrue(bounds("Helga").top >= bounds("Settings").bottom)
        assertTrue(bounds("Browsing").right <= bounds("Hide kids’ content").left)
        press(Key.DirectionDown)
        focusedRow("Playback")
        rule.onNodeWithText("Hide kids’ content").assertDoesNotExist()
        rule.onNodeWithText("Autoplay").assertExists()
    }

    @Test
    fun everySectionFitsOnATelevisionsScreenInsideItsSafeArea() {
        show(tv = true) {
            Box(Modifier.requiredSize(960.dp, 540.dp).testTag("screen").padding(Tv.safeArea)) {
                Preferences(null)
            }
        }
        val screen = rule.onNodeWithTag("screen").getBoundsInRoot()
        val row = rule.onNode(hasText("What’s new") and hasClickAction())
        // Bounds in the root are clipped by the panel's scroll; a row cut off shows less than its
        // size.
        val shown = row.getBoundsInRoot()
        val whole = with(rule.density) { row.fetchSemanticsNode().size.height.toDp() }
        assertEquals("What’s new shows whole", whole, shown.bottom - shown.top)
        assertTrue(
            "What’s new ends at ${shown.bottom}",
            shown.bottom <= screen.bottom - Tv.safeArea.calculateBottomPadding(),
        )
    }

    @Test
    fun theDimmedPanelTakesNoFocus() {
        show(tv = true) { Preferences(null) }
        rule.onNodeWithText("Hide kids’ content").assertExists()
        // Right moves a level in rather than across into the panel beside.
        press(Key.DirectionRight)
        focusedRow("Hide kids’ content")
        rule.onNodeWithText("Helga").assertDoesNotExist()
    }

    @Test
    fun rightMovesInAndBackMovesOutALevelAtATimeReturningFocus() {
        show(tv = true) { Preferences(null) }
        press(Key.DirectionDown)
        press(Key.DirectionRight)
        focusedRow("Autoplay")
        assertTrue(bounds("Settings").right <= bounds("Playback").left)
        press(Key.DirectionDown)
        focusedRow("Skip forward")
        press(Key.DirectionRight)
        rule.onNode(hasText("10 seconds") and hasContentDescription("Chosen")).assertIsFocused()
        rule.onAllNodesWithText("Skip forward").assertCountEquals(3)

        back()
        focusedRow("Skip forward")
        press(Key.DirectionLeft)
        focusedRow("Playback")
        press(Key.DirectionRight)
        assertTrue(rule.activity.onBackPressedDispatcher.hasEnabledCallbacks())
        back()
        focusedRow("Playback")
        // Back from the sections is the shell's, which leaves Settings.
        assertFalse(rule.activity.onBackPressedDispatcher.hasEnabledCallbacks())
    }

    @Test
    fun aTelevisionsAccountHeadsItsRowsWithTheProfile() {
        show(tv = true) { Preferences(null) }
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        focusedRow("Account")
        press(Key.DirectionRight)
        focusedRow("Monogram color")
        rule.onAllNodesWithText("Helga").assertCountEquals(1)
        val row = rule.onNode(hasText("Monogram color") and hasClickAction()).getBoundsInRoot()
        assertTrue(bounds("Helga").bottom <= row.top)
    }

    @Test
    fun aPhonesSettingsShowTheProfileUnderTheTitle() {
        show(tv = false) { Preferences(null) }
        rule.onAllNodesWithText("Helga").assertCountEquals(1)
        assertTrue(bounds("Helga").top >= bounds("Settings").bottom)
    }

    @Test
    fun aPhonesAccountShowsTheProfileOnTheCard() {
        show(tv = false) { Preferences(PreferenceSection.Account) }
        rule.onAllNodesWithText("Helga").assertCountEquals(1)
        assertTrue(bounds("Helga").top >= bounds("Account").bottom)
    }
}

package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.DpRect
import enterprises.legitimate.rabbitears.kit.ActionQueue
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.CatalogModel
import enterprises.legitimate.rabbitears.kit.FakeServer
import enterprises.legitimate.rabbitears.kit.Json
import enterprises.legitimate.rabbitears.kit.MemoryCredentialStore
import enterprises.legitimate.rabbitears.kit.Replica
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A television's Settings, Account and Credits stand beside a left column; a phone's do not. */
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
    }

    private fun bounds(text: String): DpRect = rule.onNodeWithText(text).getBoundsInRoot()

    private fun assertBeside(side: String, title: String) {
        assertTrue("$side stands left of $title", bounds(side).right <= bounds(title).left)
    }

    @Test
    fun aTelevisionPageHasItsAsideOnTheLeftAndAPhonePageNone() {
        show(tv = true) { Page("Credits", null, aside = { Text("Glyph") }) { Text("Rows") } }
        assertBeside("Glyph", "Credits")
        assertBeside("Glyph", "Rows")
    }

    @Test
    fun aPhonePageLeavesTheAsideOut() {
        show(tv = false) { Page("Credits", null, aside = { Text("Glyph") }) { Text("Rows") } }
        rule.onNodeWithText("Glyph").assertDoesNotExist()
        rule.onNodeWithText("Rows").assertExists()
    }

    @Test
    fun aTelevisionsSettingsShowTheProfileOnceInTheLeftColumn() {
        show(tv = true) { Preferences(null) }
        rule.onAllNodesWithText("Helga").assertCountEquals(1)
        assertBeside("Helga", "Settings")
    }

    @Test
    fun aPhonesSettingsShowTheProfileUnderTheTitle() {
        show(tv = false) { Preferences(null) }
        rule.onAllNodesWithText("Helga").assertCountEquals(1)
        assertTrue(bounds("Helga").top >= bounds("Settings").bottom)
    }

    @Test
    fun aTelevisionsAccountShowsTheProfileInTheLeftColumnAndNotOnTheCard() {
        show(tv = true) { Preferences(PreferenceSection.Account) }
        rule.onAllNodesWithText("Helga").assertCountEquals(1)
        assertBeside("Helga", "Account")
        assertBeside("Helga", "Monogram color")
    }

    @Test
    fun aPhonesAccountShowsTheProfileOnTheCard() {
        show(tv = false) { Preferences(PreferenceSection.Account) }
        rule.onAllNodesWithText("Helga").assertCountEquals(1)
        assertTrue(bounds("Helga").top >= bounds("Account").bottom)
    }
}

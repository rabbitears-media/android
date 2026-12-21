package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProfileMenuTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val server = FakeServer()
    private val app = AppModel(MemoryCredentialStore(), "Pixel", server.http)

    /** Signs in Helga's household and makes Joan, a kid, the active profile. */
    private fun kid(): Navigator = runBlocking {
        val joan = Json.account("3", "Joan", kind = "kid")
        server.on(
            "POST /auth/sign-in",
            201,
            """{"token":"t1","me":${Json.me(1, Json.account("1", "Helga"), joan)}}""",
        )
        server.on("POST /profiles/3/unlock", 204)
        app.signIn("192.168.1.20", "a@example.com", "pw")
        app.choose(app.profiles.last())
        val replica = Replica(Files.createTempDirectory("profile-menu").toFile())
        Navigator(app, CatalogModel(server.api(), replica, ActionQueue(replica, server.api()), "3"))
    }

    @Test
    fun aKidOpensPreferencesFromTheProfileMenu() {
        val nav = kid()
        rule.setContent { CompositionLocalProvider(LocalNav provides nav) { ProfileButton() } }
        rule.onNodeWithContentDescription("Profile: Joan").performClick()
        rule.onNodeWithText("Preferences").performClick()
        rule.waitForIdle()
        assertEquals(listOf<Route>(Route.Preferences()), nav.stack.toList())
    }
}

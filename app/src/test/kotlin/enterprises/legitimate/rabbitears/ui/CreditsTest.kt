package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import enterprises.legitimate.rabbitears.api.models.CreditSource
import enterprises.legitimate.rabbitears.kit.ActionQueue
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.CatalogModel
import enterprises.legitimate.rabbitears.kit.FakeServer
import enterprises.legitimate.rabbitears.kit.Json
import enterprises.legitimate.rabbitears.kit.MemoryCredentialStore
import enterprises.legitimate.rabbitears.kit.OpenSourcePackage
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
class CreditsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val server = FakeServer()
    private val app = AppModel(MemoryCredentialStore(), "Pixel", server.http)

    private val sources =
        listOf(
            CreditSource("Cover Art Archive", "https://coverartarchive.org/docs", "Album art"),
            CreditSource(
                "TMDB",
                "https://www.themoviedb.org",
                "This product uses the TMDB API but is not endorsed or certified by TMDB.",
            ),
        )
    private val lucide =
        OpenSourcePackage("Lucide", "1.95.0", "ISC", "ISC License\n\nPermission to use")
    private val okhttp = OpenSourcePackage("okhttp", "5.5.1", "Apache-2.0", "Apache text")

    private fun navigator(): Navigator = runBlocking {
        server.on(
            "POST /auth/sign-in",
            201,
            """{"token":"t1","me":${Json.me(1, Json.account("1", "Helga"))}}""",
        )
        app.signIn("192.168.1.20", "a@example.com", "pw")
        val replica = Replica(Files.createTempDirectory("credits").toFile())
        Navigator(app, CatalogModel(server.api(), replica, ActionQueue(replica, server.api()), "1"))
    }

    private fun show(
        nav: Navigator,
        sources: List<CreditSource> = this.sources,
        packages: List<OpenSourcePackage> = listOf(lucide, okhttp),
        tv: Boolean = false,
    ) = rule.setContent {
        CompositionLocalProvider(LocalNav provides nav, LocalTv provides tv) {
            Column { CreditsLists(sources, packages) }
        }
    }

    @Test
    fun theServicesShowTheirNoticeAndThePackagesTheirLicenseId() {
        show(navigator())

        rule.onNodeWithText("Data and services").assertExists()
        rule.onNodeWithText("Cover Art Archive").assertExists()
        rule.onNodeWithText("Album art").assertExists()
        rule.onNodeWithText(sources[1].notice).assertExists()
        rule.onNodeWithText("Open-source software").assertExists()
        rule.onNodeWithText("Lucide").assertExists()
        rule.onNodeWithText("ISC").assertExists()
        rule.onNodeWithText("Apache-2.0").assertExists()
    }

    @Test
    fun selectingAPackageOpensItsLicense() {
        val nav = navigator()
        show(nav)

        rule.onNodeWithText("Lucide").performClick()

        assertEquals(listOf<Route>(Route.License(lucide)), nav.stack.toList())
    }

    @Test
    fun aLicensePageShowsTheVersionTheLicenseAndTheFullText() {
        rule.setContent { Column { LicenseBody(lucide) } }

        rule.onNodeWithText("Version 1.95.0 · ISC").assertExists()
        rule.onNodeWithText("ISC License").assertExists()
        rule.onNodeWithText("Permission to use").assertExists()
    }

    @Test
    fun aTelevisionShowsWhereAServiceLivesInPlaceOfALink() {
        show(navigator(), tv = true)

        rule.onNodeWithText("coverartarchive.org").assertExists()
        rule.onNodeWithText("www.themoviedb.org").assertExists()
    }

    @Test
    fun aSectionWithNoRowsIsLeftOut() {
        show(navigator(), sources = emptyList())

        rule.onNodeWithText("Open-source software").assertExists()
        rule.onNodeWithText("Data and services").assertDoesNotExist()
    }
}

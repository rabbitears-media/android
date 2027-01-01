package enterprises.legitimate.rabbitears.ui

import androidx.compose.runtime.mutableStateOf
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.DownloadTitle
import enterprises.legitimate.rabbitears.api.models.TitleKind
import enterprises.legitimate.rabbitears.kit.ActionQueue
import enterprises.legitimate.rabbitears.kit.AppModel
import enterprises.legitimate.rabbitears.kit.CatalogModel
import enterprises.legitimate.rabbitears.kit.DownloadStore
import enterprises.legitimate.rabbitears.kit.FakeServer
import enterprises.legitimate.rabbitears.kit.Filters
import enterprises.legitimate.rabbitears.kit.Json
import enterprises.legitimate.rabbitears.kit.MemoryCredentialStore
import enterprises.legitimate.rabbitears.kit.OfflineLibrary
import enterprises.legitimate.rabbitears.kit.Replica
import enterprises.legitimate.rabbitears.kit.ReplicaFixture
import enterprises.legitimate.rabbitears.kit.TitleState
import enterprises.legitimate.rabbitears.kit.item
import enterprises.legitimate.rabbitears.kit.uid
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigatorTest {
    private val server = FakeServer()
    private val app = AppModel(MemoryCredentialStore(), "Pixel", server.http)

    /** A catalog over a replica never opened, which reads as empty. */
    private fun catalog(profileId: String): CatalogModel {
        val replica = Replica(Files.createTempDirectory("navigator").toFile())
        return CatalogModel(server.api(), replica, ActionQueue(replica, server.api()), profileId)
    }

    @Test
    fun replacingTakesThePlaceOfTheTopScreenSoBackSkipsIt() {
        val nav = Navigator(app, catalog("1"))
        nav.open(Route.Search)
        nav.open(Route.Details("2"))
        nav.replace(Route.Details("3"))
        assertEquals(listOf(Route.Search, Route.Details("3")), nav.stack.toList())
        nav.back()
        assertEquals(listOf<Route>(Route.Search), nav.stack.toList())
    }

    @Test
    fun aTelevisionNeverOpensTheScreensItHidesAndAPhoneOpensThem() {
        val hidden =
            listOf(
                Route.StationEditor(),
                Route.Friends,
                Route.LinkTV,
                Route.Password,
                Route.Pin,
                Route.Preferences(PreferenceSection.Downloads),
                Route.Preferences(PreferenceSection.ThisPhone),
                Route.Preferences(PreferenceSection.Friends),
                Route.Preferences(PreferenceSection.Playback),
                Route.Preferences(PreferenceSection.Account),
                Route.Preferences(PreferenceSection.ThisTv),
                Route.Preferences(PreferenceSection.Household),
            )
        val shown =
            listOf(
                Route.Preferences(),
                Route.Credits,
                Route.WhatsNew,
                Route.Troubleshooting,
            )
        val tv = Navigator(app, catalog("1"), tv = true)
        (hidden + shown).forEach { tv.open(it) }
        assertEquals(shown, tv.stack.toList())
        val phone = Navigator(app, catalog("2"))
        hidden.forEach { phone.open(it) }
        assertEquals(hidden, phone.stack.toList())
    }

    @Test
    fun eachTabKeepsItsOwnScreensAndTappingItAgainClearsThem() {
        val nav = Navigator(app, catalog("1"))
        nav.select(Tab.Movies)
        nav.open(Route.Details("2"))
        nav.select(Tab.Music)
        assertEquals(emptyList<Route>(), nav.stack.toList())
        nav.open(Route.Search)

        nav.select(Tab.Movies)
        assertEquals(listOf<Route>(Route.Details("2")), nav.stack.toList())
        nav.select(Tab.Movies)
        assertEquals(emptyList<Route>(), nav.stack.toList())
        nav.select(Tab.Music)
        assertEquals(listOf<Route>(Route.Search), nav.stack.toList())

        nav.home()
        assertEquals(Tab.Home, nav.tab)
        nav.select(Tab.Music)
        assertEquals(
            "a library gone takes every tab's screens",
            emptyList<Route>(),
            nav.stack.toList(),
        )
    }

    @Test
    fun aPlayerShowsOverTheScreenBeneathItAndAScreenOverAPlayerTakesItsPlace() {
        val player = Route.Player("101")
        val details = Route.Details("1")
        assertNull(listOf<Route>().beneathPlayer())
        assertNull(listOf(player).beneathPlayer())
        assertEquals(details, listOf(details, player).beneathPlayer())
        assertEquals(details, listOf(details, Route.NowPlaying(), player).beneathPlayer())
        assertEquals(
            Route.Artist("7"),
            listOf(Route.NowPlaying(), Route.Artist("7")).beneathPlayer(),
        )
        assertEquals(
            listOf(true, true, false),
            listOf(player, Route.NowPlaying(), details).map { it.isPlayer },
        )
    }

    @Test
    fun theShownTabLivesInTheStateItIsGivenSoANewNavigatorOpensOnIt() {
        val saved = mutableStateOf(Tab.Home)
        Navigator(app, catalog("1"), tab = saved).select(Tab.Music)
        assertEquals(Tab.Music, saved.value)
        assertEquals(Tab.Music, Navigator(app, catalog("2"), tab = saved).tab)
    }

    /** The server offers a kid Watch Together only on titles the kid may see. */
    @Test
    fun aKidWatchesTogetherAsAnAdultDoes() = runBlocking {
        val kid = Json.account("3", "Joan", kind = "kid")
        server.on(
            "POST /auth/sign-in",
            201,
            """{"token":"t1","me":${Json.me(1, Json.account("1", "Helga"), kid)}}""",
        )
        server.on("POST /profiles/3/unlock", 204)
        app.signIn("192.168.1.20", "a@example.com", "pw")
        app.choose(app.profiles.last())
        val nav = Navigator(app, catalog("3"))

        val together = nav.together("101")
        assertNotNull(together)
        assertSame(together, nav.together("101"))
        assertEquals("101", together?.itemId)
    }

    /** Until the server has answered since the launch, which takes nothing away but color. */
    @Test
    fun whatIsNotOnTheDeviceDimsUntilTheServerAnswers() = runBlocking {
        val replica =
            ReplicaFixture().v1 { db ->
                db.item(1, "movie", "A")
                db.item(2, "movie", "B")
            }
        val store = DownloadStore(Files.createTempDirectory("downloads").toFile())
        store.put(
            uid(1),
            DownloadTarget(itemId = uid(1)),
            "A",
            listOf(
                DownloadTitle(
                    uid(1),
                    DownloadTitle.Kind.movie,
                    "1",
                    available = true,
                    watched = false,
                    positionMs = 0,
                    sizeBytes = 100,
                ),
            ),
        )
        store.media("1.mkv").apply { parentFile!!.mkdirs() }.writeText("movie")
        store.setTitle(uid(1)) { it.copy(file = "1.mkv", state = TitleState.OnDevice) }
        fun navigator(tv: Boolean) =
            Navigator(
                app,
                CatalogModel(
                    server.api(),
                    replica,
                    ActionQueue(replica, server.api()),
                    uid(1),
                    OfflineLibrary(store, replica, uid(1)) { app.offline },
                ),
                tv = tv,
            )
        val phone = navigator(tv = false)
        val tv = navigator(tv = true)
        phone.readPlayable()

        assertFalse(app.confirmed)
        assertTrue(phone.dims(uid(2)))
        assertFalse("on the device", phone.dims(uid(1)))
        assertTrue("still plays", phone.canPlay(uid(2)))
        assertFalse(phone.downloadedFilter.on)
        assertTrue("keeps nothing to play", tv.dims(uid(2)))

        server.on("POST /auth/sign-in", 201, """{"token":"t1","me":${Json.me()}}""")
        server.on("POST /me/lock", 204)
        app.signIn("192.168.1.20", "a@example.com", "pw")
        assertTrue(app.confirmed)
        assertFalse(phone.dims(uid(2)))
        assertFalse(tv.dims(uid(2)))
    }

    @Test
    fun aTelevisionOffersNoDownloadedFilterWhereAPhoneWithDownloadsDoes() {
        fun catalogKeepingDownloads(): CatalogModel {
            val replica = Replica(Files.createTempDirectory("navigator").toFile())
            val store = DownloadStore(Files.createTempDirectory("downloads").toFile())
            return CatalogModel(
                server.api(),
                replica,
                ActionQueue(replica, server.api()),
                "1",
                OfflineLibrary(store, replica, "1"),
            )
        }
        fun Navigator.toggles() =
            controls("movies", emptyList(), emptyList(), "Show").toggles.map { it.label }
        assertEquals(listOf("Downloaded"), Navigator(app, catalogKeepingDownloads()).toggles())
        assertEquals(
            emptyList<String>(),
            Navigator(app, catalogKeepingDownloads(), tv = true).toggles(),
        )
    }

    private fun Navigator.forPick() =
        controls("movies", emptyList(), emptyList(), "Show", audiences = true).picks.singleOrNull()

    @Test
    fun anAdultsForPickOffersAnyoneAdultsEveryoneAndKidsAndNarrowsTheList() {
        val nav = Navigator(app, catalog("1"))
        val pick = nav.forPick()!!
        assertEquals("For", pick.name)
        assertEquals(listOf("Anyone", "Adults", "Everyone", "Kids"), pick.options.map { it.label })
        assertEquals(listOf(true, false, false, false), pick.options.map { it.on })
        assertNull(pick.value)
        assertEquals(0, nav.controls("movies", emptyList(), emptyList(), "Show").active)

        val audiences = Audience.entries.filter { it != Audience.unknown_default_open_api }
        for ((index, audience) in audiences.withIndex()) {
            nav.forPick()!!.options[index + 1].choose()
            assertEquals(audience, nav.filtersOf("movies").audience)
            val now = nav.forPick()!!
            assertEquals(audience.value.replaceFirstChar { it.uppercase() }, now.value)
            assertEquals(
                1,
                nav.controls("movies", emptyList(), emptyList(), "Show", audiences = true).active,
            )
        }
        nav.forPick()!!.options[0].choose()
        assertNull(nav.filtersOf("movies").audience)
    }

    @Test
    fun forCombinesWithGenreAndClearTurnsBothOff() {
        val nav = Navigator(app, catalog("1"))
        fun controls() =
            nav.controls(
                "movies",
                emptyList(),
                emptyList(),
                "Show",
                options = listOf("9" to "Drama"),
                audiences = true,
            )
        assertEquals(listOf("Genre", "For"), controls().picks.map { it.name })
        controls().picks[0].options[1].choose()
        controls().picks[1].options[3].choose()
        assertEquals(Filters(pick = "9", audience = Audience.kids), nav.filtersOf("movies"))
        assertEquals(2, controls().active)
        controls().clear()
        assertEquals(Filters(), nav.filtersOf("movies"))
    }

    @Test
    fun aKidIsOfferedNoForPick() = runBlocking {
        val kid = Json.account("3", "Joan", kind = "kid")
        server.on(
            "POST /auth/sign-in",
            201,
            """{"token":"t1","me":${Json.me(1, Json.account("1", "Helga"), kid)}}""",
        )
        server.on("POST /profiles/3/unlock", 204)
        app.signIn("192.168.1.20", "a@example.com", "pw")
        app.choose(app.profiles.last())
        assertNull(Navigator(app, catalog("3")).forPick())
    }

    /** A kid's Preferences has no Friends, and nothing about friends is asked for. */
    @Test
    fun onlyAnAdultHasFriends() = runBlocking {
        val kid = Json.account("3", "Joan", kind = "kid")
        server.on(
            "POST /auth/sign-in",
            201,
            """{"token":"t1","me":${Json.me(1, Json.account("1", "Helga"), kid)}}""",
        )
        server.on("POST /profiles/3/unlock", 204)
        app.signIn("192.168.1.20", "a@example.com", "pw")
        assertTrue(Navigator(app, catalog("1")).friends.adult)
        app.choose(app.profiles.last())
        val friends = Navigator(app, catalog("3")).friends
        assertFalse(friends.adult)
        val asked = server.calls.size
        friends.load()
        assertEquals(asked, server.calls.size)
        assertEquals(0, friends.badge)
    }

    @Test
    fun requestsScreensLeaveEveryTabTogetherAndNothingElseDoes() {
        val nav = Navigator(app, catalog("1"))
        nav.open(Route.Details("2"))
        nav.open(Route.RequestsBrowse)
        nav.open(Route.RequestTitle(TitleKind.show, 7))
        nav.open(Route.MyRequests)
        nav.select(Tab.Movies)
        nav.open(Route.RequestTitle(TitleKind.movie, 603))
        nav.open(Route.Search)
        nav.leaveRequests()
        assertEquals(listOf<Route>(Route.Search), nav.stack.toList())
        nav.select(Tab.Home)
        assertEquals(listOf<Route>(Route.Details("2")), nav.stack.toList())
    }

    @Test
    fun aTitleOpensItsRequestPageWhenTheReplicaLacksTheItem() = runBlocking {
        val nav = Navigator(app, catalog("1"))
        nav.openTitle("40", TitleKind.movie, 603)
        nav.openTitle(null, TitleKind.show, 7)
        assertEquals(
            listOf(Route.RequestTitle(TitleKind.movie, 603), Route.RequestTitle(TitleKind.show, 7)),
            nav.stack.toList(),
        )
        assertTrue(nav.stack.all { it.isRequests })
    }
}

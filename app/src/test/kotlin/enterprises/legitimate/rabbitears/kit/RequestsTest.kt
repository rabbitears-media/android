package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.DiscoverTitleRequest
import enterprises.legitimate.rabbitears.api.models.MediaRequestStatus
import enterprises.legitimate.rabbitears.api.models.TitleKind
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The JSON of Requests' shapes, each with every field the spec requires. */
private object Tmdb {
    fun title(
        kind: String,
        id: Long,
        name: String,
        date: String? = "2021-10-22",
        itemId: String? = null,
        request: String? = null,
    ) =
        """{"kind":"$kind","tmdbId":$id,"title":"$name"""" +
            (date?.let { ""","releaseDate":"$it"""" } ?: "") +
            (itemId?.let { ""","itemId":"$it"""" } ?: "") +
            (request?.let { ""","request":$it""" } ?: "") +
            "}"

    fun held(status: String, id: String = "r1") = """{"id":"$id","status":"$status","mine":true}"""

    fun rows(vararg rows: Pair<String, List<String>>) =
        """{"rows":[${rows.joinToString(",") { (id, titles) ->
            """{"id":"$id","titles":[${titles.joinToString(",")}]}"""
        }}]}"""

    fun page(vararg titles: String) =
        """{"titles":[${titles.joinToString(",")}],"page":1,"pages":1}"""

    fun season(
        number: Int,
        available: Boolean = false,
        requested: Boolean = false,
        name: String = "Season $number",
    ) =
        """{"number":$number,"name":"$name","episodes":8,"available":$available,""" +
            """"requested":$requested,"airDate":"2020-01-01"}"""

    fun details(
        kind: String,
        id: Long,
        name: String,
        seasons: List<String> = emptyList(),
        request: String? = null,
        itemId: String? = null,
        collection: String? = null,
    ) =
        """{"kind":"$kind","tmdbId":$id,"title":"$name","genres":["Drama","Sci-Fi"],""" +
            """"seasons":[${seasons.joinToString(",")}],"overview":"About.",""" +
            """"releaseDate":"2021-10-22","runtimeMinutes":155""" +
            (request?.let { ""","request":$it""" } ?: "") +
            (itemId?.let { ""","itemId":"$it"""" } ?: "") +
            (collection?.let { ""","collection":$it""" } ?: "") +
            "}"

    fun request(
        id: String,
        kind: String,
        tmdb: Long,
        name: String,
        status: String = "pending",
        seasons: List<Pair<Int, Boolean>> = emptyList(),
        reason: String? = null,
        itemId: String? = null,
    ) =
        """{"id":"$id","kind":"$kind","tmdbId":$tmdb,"title":"$name","status":"$status",""" +
            """"seasons":[${seasons.joinToString(",") { (n, a) -> """{"number":$n,"available":$a}""" }}],""" +
            """"mine":true,"createdAt":"${Json.T}","modifiedAt":"${Json.T}"""" +
            (reason?.let { ""","reason":"$it"""" } ?: "") +
            (itemId?.let { ""","itemId":"$it"""" } ?: "") +
            "}"

    fun list(vararg requests: String) = """{"items":[${requests.joinToString(",")}]}"""
}

class RequestsTest {
    private val server = FakeServer()
    private var offline = false
    private var off = 0

    private val requests =
        RequestsServer(server.api(), { offline }, { off++ }, { it == "in-replica" })

    private fun discover(pauseMs: Long = 0) = DiscoverModel(requests, pauseMs)

    private fun title(kind: TitleKind, id: Long) = RequestTitleModel(requests, kind, id)

    /** Presses again with the first press' answer held back, so it is still out. */
    private suspend fun pressTwice(press: suspend () -> Unit) = coroutineScope {
        val pressed = CountDownLatch(1)
        server.respond = {
            pressed.await(5, TimeUnit.SECONDS)
            null
        }
        launch { press() }
        launch {
            press()
            pressed.countDown()
        }
    }

    // Words and rules

    @Test
    fun rowsAreTitledAsTheWebClientDoesAndAnUnknownOneByItsId() {
        assertEquals(
            listOf(
                "Trending",
                "Popular movies",
                "Popular shows",
                "Upcoming movies",
                "Upcoming shows",
                "made_up",
            ),
            listOf(
                    "trending",
                    "popular_movies",
                    "popular_shows",
                    "upcoming_movies",
                    "upcoming_shows",
                    "made_up",
                )
                .map(Requests::rowTitle),
        )
    }

    @Test
    fun aStatusReadsAsItsLabelAndAnUnknownOneHasNone() {
        assertEquals(
            listOf("Requested", "Approved", "Processing", "Failed", "Declined", "Available"),
            listOf(
                    MediaRequestStatus.pending,
                    MediaRequestStatus.approved,
                    MediaRequestStatus.processing,
                    MediaRequestStatus.failed,
                    MediaRequestStatus.declined,
                    MediaRequestStatus.available,
                )
                .map { Requests.label(it) },
        )
        assertNull(Requests.label(MediaRequestStatus.unknown_default_open_api))
    }

    @Test
    fun aTitleInTheLibraryReadsAvailableWhateverItsRequestSays() {
        assertEquals(
            MediaRequestStatus.available,
            Requests.stateOf("7", DiscoverTitleRequest("r", MediaRequestStatus.declined, true)),
        )
        assertEquals(
            MediaRequestStatus.pending,
            Requests.stateOf(null, DiscoverTitleRequest("r", MediaRequestStatus.pending, true)),
        )
        assertNull(Requests.stateOf(null, null))
    }

    @Test
    fun aCaptionNamesTheKindAndTheYear() {
        assertEquals("Movie · 2021", Requests.caption(TitleKind.movie, "2021-10-22"))
        assertEquals("TV", Requests.caption(TitleKind.show, null))
        assertEquals("TV", Requests.caption(TitleKind.unknown_default_open_api, "soon"))
    }

    @Test
    fun aLibraryPageOpensOnlyForAnItemTheReplicaHolds() = runBlocking {
        assertTrue(Requests.opensLibrary("in-replica", requests::held))
        assertFalse("not synced yet", Requests.opensLibrary("later", requests::held))
        assertFalse(Requests.opensLibrary(null, requests::held))
    }

    // Browse

    @Test
    fun browseKeepsTheServersRowsLeavesOutEmptyOnesAndKeepsAnUnknownOne() = runBlocking {
        server.on(
            "GET /discover",
            body =
                Tmdb.rows(
                    "trending" to listOf(Tmdb.title("movie", 1, "Dune")),
                    "popular_movies" to emptyList(),
                    "staff_picks" to listOf(Tmdb.title("show", 2, "Andor")),
                ),
        )
        val model = discover()
        model.load()
        assertEquals(listOf("trending", "staff_picks"), model.rows?.map { it.id })
        assertNull(model.rowsError)
    }

    @Test
    fun aFailedReadSaysSoAndAFailedReReadKeepsWhatShows() = runBlocking {
        val model = discover()
        server.error("GET /discover", 503, "upstream_unavailable", "TMDB is down")
        model.load()
        assertNull(model.rows)
        assertEquals("TMDB is down", model.rowsError)
        server.on(
            "GET /discover",
            body = Tmdb.rows("trending" to listOf(Tmdb.title("movie", 1, "Dune"))),
        )
        model.load()
        assertEquals(1, model.rows?.size)
        assertNull(model.rowsError)
        server.error("GET /discover", 503, "upstream_unavailable", "TMDB is down")
        model.load()
        assertEquals("what showed stays", 1, model.rows?.size)
        assertNull(model.rowsError)
    }

    @Test
    fun searchGroupsMoviesThenTvAndSaysWhenNothingMatches() = runBlocking {
        server.on(
            "GET /discover/search",
            body =
                Tmdb.page(
                    Tmdb.title("show", 2, "Dune: Prophecy"),
                    Tmdb.title("movie", 1, "Dune"),
                    Tmdb.title("movie", 3, "Dune: Part Two"),
                ),
        )
        val model = discover()
        model.search("  dune ")
        assertEquals("dune", model.query)
        assertEquals("q=dune&page=1", server.called("GET /discover/search").single().query)
        assertEquals(
            listOf("Movies" to listOf(1L, 3L), "TV" to listOf(2L)),
            model.groups().map { (label, titles) -> label to titles.map { it.tmdbId } },
        )
        server.on("GET /discover/search", body = Tmdb.page())
        model.search("zzz")
        assertEquals("zzz", model.query)
        assertEquals(emptyList<Pair<String, Any>>(), model.groups())
        assertEquals(emptyList<Any>(), model.found)
    }

    @Test
    fun aCleanedBoxShowsTheRowsAgainAtOnce() = runBlocking {
        server.on("GET /discover/search", body = Tmdb.page(Tmdb.title("movie", 1, "Dune")))
        val model = discover()
        model.search("dune")
        assertNotNull(model.found)
        model.search("   ")
        assertNull(model.found)
        assertEquals("", model.query)
        assertEquals(1, server.called("GET /discover/search").size)
    }

    @Test
    fun upstreamUnavailableSaysSearchIsUnavailable() = runBlocking {
        server.error("GET /discover/search", 503, "upstream_unavailable", "TMDB is down")
        val model = discover()
        model.search("dune")
        assertEquals("Search is unavailable right now. Try again in a moment.", model.searchError)
        assertNull(model.found)
        server.error("GET /discover/search", 500, "internal", "Boom")
        model.search("dune")
        assertEquals("Boom", model.searchError)
    }

    @Test
    fun anAnswerToAnEarlierQueryNeverReplacesALaterOnes() = runBlocking {
        val slow = CountDownLatch(1)
        server.respond = { request ->
            if (request.url.encodedPath.endsWith("/discover/search")) {
                when (request.url.queryParameter("q")) {
                    "du" -> {
                        slow.await(5, TimeUnit.SECONDS)
                        200 to Tmdb.page(Tmdb.title("movie", 9, "Old answer"))
                    }
                    else -> 200 to Tmdb.page(Tmdb.title("movie", 1, "Dune"))
                }
            } else null
        }
        val model = discover()
        val first = CoroutineScope(Dispatchers.Default).launch { model.search("du") }
        while (server.called("GET /discover/search").isEmpty()) delay(10)
        model.search("dune")
        slow.countDown()
        first.join()
        assertEquals("dune", model.query)
        assertEquals(listOf(1L), model.found?.map { it.tmdbId })
    }

    @Test
    fun aQueryTypedOverAnEarlierOneCancelsItsWait() = runBlocking {
        server.on("GET /discover/search", body = Tmdb.page(Tmdb.title("movie", 1, "Dune")))
        val model = discover(pauseMs = 200)
        coroutineScope {
            val first = launch { model.typed("du") }
            delay(50)
            first.cancel()
            model.typed("dune")
        }
        assertEquals(
            listOf("q=dune&page=1"),
            server.called("GET /discover/search").map { it.query },
        )
    }

    @Test
    fun offlineAsksNothing() = runBlocking {
        offline = true
        val model = discover()
        model.load()
        model.search("dune")
        val mine = MyRequestsModel(requests)
        mine.load()
        title(TitleKind.movie, 1).load()
        assertTrue(server.calls.isEmpty())
        assertNull(model.rows)
        assertNull(mine.items)
    }

    @Test
    fun requestsBeingOffIsSaidAndReadsMeAgain() = runBlocking {
        server.error("GET /discover", 403, "requests_off", "Requests are off")
        val model = discover()
        model.load()
        assertEquals(Requests.OFF, model.rowsError)
        assertEquals(1, off)
        server.error("GET /discover/search", 403, "requests_off", "Requests are off")
        model.search("dune")
        assertEquals(Requests.OFF, model.searchError)
        assertEquals(2, off)
    }

    // A title's page

    private fun movieRoutes(details: String = Tmdb.details("movie", 603, "The Matrix")) =
        server.on("GET /discover/movies/603", body = details)

    @Test
    fun aMoviePageLeadsWithRequestAndThenWithTheStateThatHoldsIt() = runBlocking {
        movieRoutes()
        val model = title(TitleKind.movie, 603)
        model.load()
        assertNull(model.held)
        assertTrue(model.asksAtLead)
        server.on("POST /requests", 201, Tmdb.request("r1", "movie", 603, "The Matrix"))
        model.request()
        val body =
            Serializer.kotlinxSerializationJson
                .parseToJsonElement(server.called("POST /requests").single().body)
                .jsonObject
        assertEquals("movie", body["kind"]?.jsonPrimitive?.content)
        assertEquals(603L, body["tmdbId"]?.jsonPrimitive?.long)
        assertTrue(
            "a movie asks for no seasons",
            body["seasons"] == null || body["seasons"] is JsonNull,
        )
        assertEquals(MediaRequestStatus.pending, model.held)
        assertFalse(model.asksAtLead)
        assertEquals(1, server.called("GET /discover/movies/603").size)
    }

    @Test
    fun aMovieTheLibraryHasLeadsWithAvailableAndAvailableRequestIsAskedAgain() = runBlocking {
        movieRoutes(Tmdb.details("movie", 603, "The Matrix", itemId = "42"))
        val model = title(TitleKind.movie, 603)
        model.load()
        assertEquals(MediaRequestStatus.available, model.held)
        movieRoutes(
            Tmdb.details("movie", 603, "The Matrix", request = Tmdb.held("available")),
        )
        model.load()
        assertNull("it left the library, so it can be asked for again", model.held)
        assertTrue(model.asksAtLead)
    }

    @Test
    fun aDeclinedOrFailedRequestShowsItsReason() = runBlocking {
        movieRoutes(Tmdb.details("movie", 603, "The Matrix", request = Tmdb.held("declined")))
        server.on(
            "GET /requests/r1",
            body = Tmdb.request("r1", "movie", 603, "The Matrix", "declined", reason = "Too old"),
        )
        val model = title(TitleKind.movie, 603)
        model.load()
        assertEquals(MediaRequestStatus.declined, model.held)
        assertEquals("Too old", model.reason)
        assertFalse(model.asksAtLead)
    }

    @Test
    fun aReasonASignedInReaderMayNotSeeLeavesThePageWholeWithoutOne() = runBlocking {
        movieRoutes(Tmdb.details("movie", 603, "The Matrix", request = Tmdb.held("failed")))
        server.error("GET /requests/r1", 404, "not_found")
        val model = title(TitleKind.movie, 603)
        model.load()
        assertEquals(MediaRequestStatus.failed, model.held)
        assertNull(model.reason)
        assertNull(model.loadError)
    }

    @Test
    fun aPageThatFailsToLoadSaysSoAndOneThatFailsAgainKeepsItself() = runBlocking {
        val model = title(TitleKind.movie, 603)
        server.error("GET /discover/movies/603", 404, "not_found", "Not found")
        model.load()
        assertEquals("Not found", model.loadError)
        movieRoutes()
        model.load()
        assertNull(model.loadError)
        server.error("GET /discover/movies/603", 503, "upstream_unavailable", "Down")
        model.load()
        assertNull(model.loadError)
        assertEquals("The Matrix", model.details?.title)
    }

    @Test
    fun aRefusedRequestSaysWhyAndAConflictReadsThePageAgain() = runBlocking {
        movieRoutes()
        val model = title(TitleKind.movie, 603)
        model.load()
        server.error("POST /requests", 409, "available", "Already there")
        model.request()
        assertEquals("This title is already in the library.", model.sendError)
        assertEquals(
            "a 409 reads the page again",
            2,
            server.called("GET /discover/movies/603").size,
        )
        server.error("POST /requests", 409, "request_declined", "No")
        model.request()
        assertEquals("This title’s request was declined.", model.sendError)
        server.error("POST /requests", 503, "upstream_unavailable", "TMDB is down")
        model.request()
        assertEquals("TMDB is down", model.sendError)
        assertEquals(
            "only a conflict reads again",
            3,
            server.called("GET /discover/movies/603").size,
        )
    }

    @Test
    fun aSecondPressWhileARequestIsOutSendsNothing() = runBlocking {
        movieRoutes()
        server.on("POST /requests", 201, Tmdb.request("r1", "movie", 603, "The Matrix"))
        val model = title(TitleKind.movie, 603)
        model.load()
        pressTwice { model.request() }
        assertEquals(1, server.called("POST /requests").size)
        assertFalse(model.sending)
    }

    private val show =
        Tmdb.details(
            "show",
            7,
            "Andor",
            seasons =
                listOf(
                    Tmdb.season(1, available = true),
                    Tmdb.season(2, requested = true),
                    Tmdb.season(3),
                    Tmdb.season(4),
                ),
            request = Tmdb.held("approved"),
        )

    @Test
    fun aShowListsItsOpenSeasonsAndSendsOnlyThePickedOnes() = runBlocking {
        server.on("GET /discover/shows/7", body = show)
        val model = title(TitleKind.show, 7)
        model.load()
        assertEquals(listOf(3, 4), model.openSeasons.map { it.number })
        assertNull("the seasons say the rest", model.held)
        model.toggleSeason(4)
        model.toggleSeason(1)
        assertEquals("a held season is never sent", listOf(4), model.fresh.map { it.number })
        server.on(
            "POST /requests",
            200,
            Tmdb.request(
                "r1",
                "show",
                7,
                "Andor",
                "approved",
                seasons = listOf(2 to false, 4 to false),
            ),
        )
        model.request()
        assertEquals(
            """{"kind":"show","tmdbId":7,"seasons":[4]}""",
            server.called("POST /requests").single().body,
        )
        assertEquals(listOf(3), model.openSeasons.map { it.number })
        assertEquals(emptyList<Int>(), model.fresh.map { it.number })
    }

    @Test
    fun aShowWithNoSeasonPickedSendsNothing() = runBlocking {
        server.on("GET /discover/shows/7", body = show)
        val model = title(TitleKind.show, 7)
        model.load()
        model.request()
        assertTrue(server.called("POST /requests").isEmpty())
    }

    @Test
    fun selectAllAndNoneTickEveryOpenSeasonOrNone() = runBlocking {
        server.on("GET /discover/shows/7", body = show)
        val model = title(TitleKind.show, 7)
        model.load()
        model.selectSeasons(true)
        assertEquals(listOf(3, 4), model.fresh.map { it.number })
        model.selectSeasons(false)
        assertEquals(emptyList<Int>(), model.fresh.map { it.number })
    }

    @Test
    fun aDeclinedShowClosesItsSeasonList() = runBlocking {
        server.on(
            "GET /discover/shows/7",
            body =
                Tmdb.details(
                    "show",
                    7,
                    "Andor",
                    listOf(Tmdb.season(1)),
                    request = Tmdb.held("declined"),
                ),
        )
        server.on("GET /requests/r1", body = Tmdb.request("r1", "show", 7, "Andor", "declined"))
        val model = title(TitleKind.show, 7)
        model.load()
        assertTrue(model.closed)
        assertEquals(MediaRequestStatus.declined, model.held)
    }

    private val collection =
        """{"id":10,"name":"The Matrix Collection","parts":[""" +
            listOf(
                    Tmdb.title("movie", 603, "The Matrix", "1999-03-31"),
                    Tmdb.title("movie", 604, "Reloaded", "2003-05-15"),
                    Tmdb.title("movie", 605, "Revolutions", "2003-11-05"),
                    Tmdb.title("movie", 606, "Resurrections", "2021-12-22"),
                    Tmdb.title("movie", 607, "Animatrix", "2003-06-03", itemId = "in-library"),
                    Tmdb.title(
                        "movie",
                        608,
                        "Released",
                        "2004-01-01",
                        request = Tmdb.held("pending", "r9"),
                    ),
                )
                .joinToString(",") +
            "]}"

    @Test
    fun aCollectionLocksMoviesTheLibraryOrARequestHoldsAndSelectsTheRest() = runBlocking {
        movieRoutes(Tmdb.details("movie", 603, "The Matrix", collection = collection))
        val model = title(TitleKind.movie, 603)
        model.load()
        assertEquals(listOf(603L, 604L, 605L, 606L), model.openParts.map { it.tmdbId })
        model.selectParts(true)
        assertEquals(4, model.freshParts.size)
        model.selectParts(false)
        assertEquals(0, model.freshParts.size)
    }

    @Test
    fun aCollectionRequestsEachPickedMovieInTurnAndSaysTheFirstRefusalAfterTryingAll() =
        runBlocking {
            movieRoutes(Tmdb.details("movie", 603, "The Matrix", collection = collection))
            val model = title(TitleKind.movie, 603)
            model.load()
            model.selectParts(true)
            server.respond = { request ->
                if (request.method == "POST" && request.url.encodedPath.endsWith("/requests")) {
                    val body = okio.Buffer().also { request.body?.writeTo(it) }.readUtf8()
                    when {
                        "\"tmdbId\":604" in body ->
                            503 to """{"code":"upstream_unavailable","message":"TMDB is down"}"""
                        "\"tmdbId\":605" in body ->
                            500 to """{"code":"internal","message":"Boom"}"""
                        else ->
                            201 to
                                Tmdb.request(
                                    "r-" + Regex("\"tmdbId\":(\\d+)").find(body)!!.groupValues[1],
                                    "movie",
                                    Regex("\"tmdbId\":(\\d+)").find(body)!!.groupValues[1].toLong(),
                                    "A movie",
                                )
                    }
                } else null
            }
            model.requestParts()
            assertEquals(
                "each in turn, the refused ones too",
                listOf(603L, 604L, 605L, 606L),
                server.called("POST /requests").map {
                    Regex("\"tmdbId\":(\\d+)").find(it.body)!!.groupValues[1].toLong()
                },
            )
            assertEquals("the first refusal", "TMDB is down", model.partsError)
            assertEquals(
                "the others show at once",
                listOf(604L, 605L),
                model.openParts.map { it.tmdbId },
            )
            assertEquals(
                "the refused stay picked",
                listOf(604L, 605L),
                model.freshParts.map { it.tmdbId },
            )
            assertEquals(
                "only a conflict reads again",
                1,
                server.called("GET /discover/movies/603").size,
            )
            assertEquals(
                "this movie's own row is the page's",
                MediaRequestStatus.pending,
                model.details?.request?.status,
            )
        }

    @Test
    fun aCollectionRequestThatAllSucceedsClearsThePicks() = runBlocking {
        movieRoutes(Tmdb.details("movie", 603, "The Matrix", collection = collection))
        val model = title(TitleKind.movie, 603)
        model.load()
        model.togglePart(604)
        server.on("POST /requests", 201, Tmdb.request("r2", "movie", 604, "Reloaded"))
        model.requestParts()
        assertNull(model.partsError)
        assertEquals(emptySet<Long>(), model.pickedParts)
        assertFalse(model.sendingParts)
    }

    // My requests

    @Test
    fun myRequestsReadsTheProfilesOwnAndSaysWhenThereAreNone() = runBlocking {
        val model = MyRequestsModel(requests)
        server.on(
            "GET /requests",
            body =
                Tmdb.list(
                    Tmdb.request(
                        "r2",
                        "show",
                        7,
                        "Andor",
                        "processing",
                        seasons = listOf(1 to true, 2 to false),
                    ),
                    Tmdb.request("r1", "movie", 603, "The Matrix", "declined", reason = "Too old"),
                ),
        )
        model.load()
        assertEquals("mine=true", server.called("GET /requests").single().query)
        assertEquals(listOf("r2", "r1"), model.items?.map { it.id })
        assertEquals("1 of 2 seasons available", Requests.seasonsLine(model.items!![0]))
        assertNull(Requests.seasonsLine(model.items!![1]))
        server.on("GET /requests", body = Tmdb.list())
        model.load()
        assertEquals(emptyList<Any>(), model.items)
    }

    @Test
    fun withdrawingTakesBackTheOwnAskAndDropsTheRow() = runBlocking {
        val model = MyRequestsModel(requests)
        server.on(
            "GET /requests",
            body =
                Tmdb.list(
                    Tmdb.request("r2", "show", 7, "Andor"),
                    Tmdb.request("r1", "movie", 603, "The Matrix"),
                ),
        )
        model.load()
        server.on("DELETE /requests/r2", 204)
        model.withdraw(model.items!![0])
        val call = server.called("DELETE /requests/r2").single()
        assertEquals("withdraw=true", call.query)
        assertEquals(listOf("r1"), model.items?.map { it.id })
        assertEquals("no re-read on success", 1, server.called("GET /requests").size)
    }

    @Test
    fun aRefusedWithdrawalIsSaidAndTheListReadAgain() = runBlocking {
        val model = MyRequestsModel(requests)
        server.on("GET /requests", body = Tmdb.list(Tmdb.request("r1", "movie", 603, "The Matrix")))
        model.load()
        server.error("DELETE /requests/r1", 404, "not_found", "Not found")
        val row = model.items!!.single()
        server.on("GET /requests", body = Tmdb.list())
        model.withdraw(row)
        assertEquals("Not found", model.notice)
        assertEquals(emptyList<Any>(), model.items)
        assertEquals(2, server.called("GET /requests").size)
    }

    @Test
    fun aSecondWithdrawWhileOneIsOutSendsNothing() = runBlocking {
        val model = MyRequestsModel(requests)
        server.on("GET /requests", body = Tmdb.list(Tmdb.request("r1", "movie", 603, "The Matrix")))
        model.load()
        server.on("DELETE /requests/r1", 204)
        val row = model.items!!.single()
        pressTwice { model.withdraw(row) }
        assertEquals(1, server.called("DELETE /requests/r1").size)
    }

    @Test
    fun offlineWithdrawsNothing() = runBlocking {
        val model = MyRequestsModel(requests)
        server.on("GET /requests", body = Tmdb.list(Tmdb.request("r1", "movie", 603, "The Matrix")))
        model.load()
        offline = true
        model.withdraw(model.items!!.single())
        assertTrue(server.called("DELETE /requests/r1").isEmpty())
        assertEquals(1, model.items?.size)
    }

    @Test
    fun anUnknownStatusOrKindNeverFailsAPage() = runBlocking {
        val model = MyRequestsModel(requests)
        server.on(
            "GET /requests",
            body = Tmdb.list(Tmdb.request("r1", "podcast", 5, "Odd", "on_hold")),
        )
        model.load()
        val odd = model.items!!.single()
        assertEquals(MediaRequestStatus.unknown_default_open_api, odd.status)
        assertNull(Requests.label(odd.status))
        assertEquals("TV", Requests.kindLabel(odd.kind))
    }
}

package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.Audience
import enterprises.legitimate.rabbitears.api.models.YouTubeChannel
import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import java.time.LocalDate
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json as KJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Avery an adult (1), Robin hiding kids' content (2) and Kit a kid (3). Workbench Weekly (60) has
 * three videos, Clockwork Corner (61) is for kids, Empty (62) has none and Mixtapes (63) is a
 * YouTube playlist. Avery watched 71 and is part way through 70 and 73.
 */
class YouTubeTest {
    private val server = FakeServer()
    private val fixture = ReplicaFixture()

    @After fun tearDown() = runBlocking { fixture.remove() }

    private suspend fun library(rows: (SQLiteConnection) -> Unit = {}): Replica = fixture.v1 { db ->
        db.preferLocal()
        db.account(1, "Avery")
        db.account(2, "Robin", hidingKids = true)
        db.account(3, "Kit", kind = "kid", movies = "PG", tv = "TV-Y")
        db.library(4, "youtube")
        db.channel(
            60,
            "Workbench Weekly",
            audience = "adults",
            external = "UCwork",
            overview = "Shop talk.",
        )
        db.channel(61, "Clockwork Corner", audience = "kids")
        db.channel(62, "Empty")
        db.channel(63, "Mixtapes", external = "PLabc")
        db.video(
            70,
            "The dishwasher video",
            channel = 60,
            published = "2026-11-14T09:00:00Z",
            external = "vid70",
            overview = "Bosch.",
            durationMs = 2_520_000,
            height = 1080,
            added = "2026-11-14T06:12:00Z",
        )
        db.video(
            71,
            "How CRTs actually work",
            channel = 60,
            published = "2026-11-10T00:00:00Z",
            durationMs = 600_000,
        )
        db.video(72, "Unpublished", channel = 60, added = "2026-11-20T00:00:00Z")
        db.video(
            73,
            "Gears",
            channel = 61,
            published = "2026-11-12T00:00:00Z",
            durationMs = 900_000,
        )
        db.video(74, "Side A", channel = 63, published = "2026-11-01T00:00:00Z")
        db.watch(71, 1, watched = true)
        db.watch(70, 1, position = 60_000, played = "2026-11-20T00:00:00Z")
        db.watch(73, 1, position = 5_000, played = "2026-11-21T00:00:00Z")
        rows(db)
    }

    private fun model(replica: Replica, profile: Int = 1) =
        YouTubeModel(
            server.api(),
            replica,
            ActionQueue(replica, server.api(), debounce = { awaitCancellation() }),
            uid(profile),
        )

    private fun ids(vararg n: Int) = n.map(::uid)

    private fun at(instant: String) = ReplicaRows.instant(ms(instant))

    private suspend fun videos(
        replica: Replica,
        filter: YouTubeRows.VideoFilter,
        profile: Int = 1,
    ) = replica.read { YouTubeRows.videos(it, uid(profile), filter) }

    @Test
    fun aVideoCarriesItsChannelFileAndTheProfilesWatchState() = runBlocking {
        val replica = library()
        assertEquals(
            YouTubeVideo(
                id = uid(70),
                libraryId = uid(4),
                channelId = uid(60),
                channelTitle = "Workbench Weekly",
                title = "The dishwasher video",
                overview = "Bosch.",
                durationMs = 2_520_000,
                publishedOn = LocalDate.of(2026, 11, 14),
                height = 1080,
                watched = false,
                positionMs = 60_000,
                watchStep = 5,
                lastPlayedAt = at("2026-11-20T00:00:00Z"),
                externalId = "vid70",
                sourceUrl = "https://www.youtube.com/watch?v=vid70",
                addedAt = at("2026-11-14T06:12:00Z"),
            ),
            model(replica).video(uid(70)),
        )
        assertEquals(
            "Robin's own state",
            0L,
            model(replica, profile = 2).video(uid(70))?.positionMs,
        )
    }

    @Test
    fun videosSortFilterAndPageAsTheServerDoes() = runBlocking {
        val replica = library()
        val model = model(replica)
        val orders =
            listOf(
                VideoSort.Newest to ids(70, 73, 71, 74, 72),
                VideoSort.Oldest to ids(74, 71, 73, 70, 72),
                VideoSort.Title to ids(73, 71, 74, 70, 72),
                VideoSort.Channel to ids(73, 74, 70, 71, 72),
                VideoSort.Length to ids(70, 73, 71, 72, 74),
                VideoSort.Played to ids(73, 70, 71, 72, 74),
            )
        for ((sort, expected) in orders) assertEquals(
            "$sort",
            expected,
            model.videos(sort)!!.videos.map { it.id },
        )
        assertEquals(
            "reversed, the unpublished still last",
            ids(74, 71, 73, 70, 72),
            model.videos(VideoSort.Newest, reversed = true)!!.videos.map { it.id },
        )
        assertEquals(
            ids(72, 70, 74, 71, 73),
            model.videos(VideoSort.Title, reversed = true)!!.videos.map { it.id },
        )
        assertEquals(
            ids(70, 72),
            model.videos(VideoSort.Oldest, unwatched = true, channelId = uid(60))!!.videos.map {
                it.id
            },
        )
        assertEquals(ids(71), model.search(" crt ")!!.videos.map { it.id })
        val first = videos(replica, YouTubeRows.VideoFilter(limit = 2))
        assertEquals(ids(70, 73), first.first.map { it.id })
        assertEquals(2, first.second)
        val last = videos(replica, YouTubeRows.VideoFilter(offset = 4, limit = 2))
        assertEquals(ids(72), last.first.map { it.id })
        assertNull(last.second)
    }

    @Test
    fun theVideosViewReadsAPageAndGrowsToTheRest() = runBlocking {
        val model =
            model(
                library { db -> for (n in 1000 until 1250) db.video(n, "Extra $n", channel = 60) },
            )
        val first = model.videos(VideoSort.Newest)!!
        assertEquals(Paging.PAGE, first.videos.size)
        assertEquals(listOf(true, 255), listOf(first.more, first.total))
        val all = model.videos(VideoSort.Newest, limit = first.videos.size + Paging.PAGE)!!
        assertEquals(255, all.videos.size)
        assertEquals(uid(1000), all.videos.last().id)
        assertFalse(all.more)
        assertEquals(255, all.total)
    }

    @Test
    fun aSearchReadsAPageAndGrowsToTheRest() = runBlocking {
        val model =
            model(
                library { db -> for (n in 1000 until 1250) db.video(n, "Extra $n", channel = 60) },
            )
        val first = model.search("extra")!!
        assertEquals(
            listOf(Paging.PAGE, true, 250),
            listOf(first.videos.size, first.more, first.total),
        )
        val all = model.search("extra", limit = 2 * Paging.PAGE)!!
        assertEquals(listOf(250, false, 250), listOf(all.videos.size, all.more, all.total))
    }

    @Test
    fun theVideosViewFiltersByStarAndByWhatIsOnTheDevice() = runBlocking {
        val model =
            model(
                library { db ->
                    db.execute(
                        "INSERT INTO favorite VALUES (?, ?, ?)",
                        idBytes(1),
                        idBytes(73),
                        1_800_000_000_000,
                    )
                },
            )
        val starred = model.videos(VideoSort.Newest, favorites = true)!!
        assertEquals(listOf(ids(73), 1), listOf(starred.videos.map { it.id }, starred.total))
        val kept = model.videos(VideoSort.Newest, onDevice = ids(70, 71, 60).toSet())!!
        assertEquals(listOf(ids(70, 71), 2), listOf(kept.videos.map { it.id }, kept.total))
        assertEquals(0, model.videos(VideoSort.Newest, onDevice = emptySet())!!.total)
    }

    @Test
    fun moreFromAChannelReadsTheNewestOthersAndNoMore() = runBlocking {
        val model =
            model(
                library { db ->
                    for (n in 1000 until 1030) db.video(
                        n,
                        "Extra $n",
                        channel = 60,
                        published = "2026-12-01T00:00:00Z",
                        added = "2026-12-01T00:00:00Z",
                    )
                },
            )
        val newest = model.channel(uid(60))!!.videos.map { it.id }
        assertEquals(33, newest.size)
        assertEquals(
            "the first twelve but the current video, in the channel's order",
            newest.filter { it != newest[3] }.take(12),
            model.moreFrom(uid(60), newest[3], 12).map { it.id },
        )
        assertEquals(
            "a current video past the first page leaves twelve of the first thirteen",
            newest.take(12),
            model.moreFrom(uid(60), newest.last(), 12).map { it.id },
        )
        assertEquals(emptyList<YouTubeVideo>(), model.moreFrom(uid(62), uid(1), 12))
    }

    @Test
    fun aChannelsTargetIsTheNewestInProgressElseTheNewestAndReadsAlone() = runBlocking {
        val model =
            model(
                library { db ->
                    db.video(
                        75,
                        "Newer, untouched",
                        channel = 60,
                        published = "2026-11-15T00:00:00Z",
                    )
                    db.video(76, "Older, started", channel = 60, published = "2026-11-05T00:00:00Z")
                    db.watch(76, 1, position = 1_000)
                    db.video(77, "Finished", channel = 63, published = "2026-11-02T00:00:00Z")
                    db.watch(77, 1, position = 2_000, watched = true)
                },
            )
        for (channel in listOf(60, 61, 62, 63)) assertEquals(
            "$channel",
            channelTarget(model.channel(uid(channel))!!.videos)?.id,
            model.target(uid(channel))?.id,
        )
        assertEquals("70 is started, 75 is newer", uid(70), model.target(uid(60))?.id)
        assertEquals("a finished video resumes nothing", uid(77), model.target(uid(63))?.id)
        assertNull(model.target(uid(62)))
    }

    @Test
    fun aSearchCutsItsQueryAndABlankOneFindsNothing() = runBlocking {
        val model = model(library { it.video(75, "x".repeat(200) + "tail", channel = 60) })
        assertEquals(emptyList<String>(), model.search("   ")!!.videos.map { it.id })
        assertEquals(ids(75), model.search("x".repeat(250))!!.videos.map { it.id })
    }

    @Test
    fun theDownloadedFilterKeepsWhatIsPlayableHereAlongsideUnwatched() = runBlocking {
        val replica = library()
        val kept = ids(70, 71, 60).toSet()
        assertEquals(
            ids(70, 71),
            videos(replica, YouTubeRows.VideoFilter(onDevice = kept)).first.map { it.id },
        )
        assertEquals(
            ids(70),
            videos(replica, YouTubeRows.VideoFilter(unwatched = true, onDevice = kept)).first.map {
                it.id
            },
        )
        assertEquals(
            emptyList<String>(),
            videos(replica, YouTubeRows.VideoFilter(onDevice = emptySet())).first,
        )
        assertEquals("off, every video", 5, videos(replica, YouTubeRows.VideoFilter()).first.size)
    }

    /** Avery starred Gears (73) and its channel, Clockwork Corner (61). */
    @Test
    fun favoritesAndTheCountIsOfEveryMatch() = runBlocking {
        val replica = library { db ->
            for (item in listOf(73, 61)) db.execute(
                "INSERT INTO favorite VALUES (?, ?, ?)",
                idBytes(1),
                idBytes(item),
                1_800_000_000_000,
            )
        }
        assertEquals(
            "a starred channel stars none of its videos",
            ids(73),
            videos(replica, YouTubeRows.VideoFilter(favorites = true)).first.map { it.id },
        )
        assertEquals(
            emptyList<String>(),
            videos(
                    replica,
                    YouTubeRows.VideoFilter(channelId = uid(60), favorites = true),
                )
                .first,
        )
        val unwatched = YouTubeRows.VideoFilter(unwatched = true, limit = 1)
        assertEquals(1, videos(replica, unwatched).first.size)
        assertEquals(4, replica.read { YouTubeRows.countVideos(it, uid(1), unwatched) })
        assertEquals(
            5,
            replica.read { YouTubeRows.countVideos(it, uid(1), YouTubeRows.VideoFilter()) },
        )
    }

    @Test
    fun channelsByLatestReversedKeepThoseWithNoPublishedVideoLast() = runBlocking {
        val model =
            model(
                library { db ->
                    db.channel(64, "Drafts")
                    db.video(75, "Draft", channel = 64)
                },
            )
        model.loadChannels(ChannelSort.Latest)
        assertEquals(ids(60, 61, 63, 64), model.channels!!.map { it.id })
        model.loadChannels(ChannelSort.Latest, reversed = true)
        assertEquals(ids(63, 61, 60, 64), model.channels!!.map { it.id })
    }

    @Test
    fun channelsWithVideosCountTheProfilesUnwatched() = runBlocking {
        val model = model(library())
        model.loadChannels()
        val channels = model.channels!!
        assertEquals("by title; Empty has no videos", ids(61, 63, 60), channels.map { it.id })
        assertEquals(
            YouTubeChannel(
                id = uid(60),
                libraryId = uid(4),
                title = "Workbench Weekly",
                overview = "Shop talk.",
                videoCount = 3,
                unwatchedCount = 2,
                watchStep = 35,
                lastVideoOn = LocalDate.of(2026, 11, 14),
                externalId = "UCwork",
                sourceUrl = "https://www.youtube.com/channel/UCwork",
                audience = Audience.adults,
                shownAudience = Audience.adults,
                addedAt = at("2026-01-01T00:00:00Z"),
            ),
            channels[2],
        )
        assertEquals("https://www.youtube.com/playlist?list=PLabc", channels[1].sourceUrl)
        assertEquals(Audience.kids, channels[0].audience)
        assertEquals(Audience.kids, channels[0].shownAudience)
        assertEquals("unmarked is adults'", Audience.adults, channels[1].shownAudience)
        model.loadChannels(ChannelSort.Latest)
        assertEquals(ids(60, 61, 63), model.channels!!.map { it.id })
        model.loadChannels(ChannelSort.Title, reversed = true)
        assertEquals(ids(60, 63, 61), model.channels!!.map { it.id })
        assertEquals(
            listOf("3 videos", "2 unwatched", "Last video today"),
            Format.channelParts(channels[2], LocalDate.of(2026, 11, 14)),
        )
    }

    @Test
    fun aChannelHasTheStepOfItsVideos() = runBlocking {
        val model = model(library())
        model.loadChannels()
        assertEquals(
            "Empty has none; the others hold watched, in progress or untouched videos",
            mapOf(
                uid(60) to WatchStep(35),
                uid(61) to WatchStep(5),
                uid(63) to WatchStep.UNWATCHED,
            ),
            model.steps,
        )
        val detail = model.channel(uid(60))!!
        assertEquals("1 of 3", WatchStep(35), detail.step)
        assertEquals(
            "a minute of 42",
            WatchStep(5),
            detail.videos.first { it.id == uid(70) }.step(),
        )
        assertEquals(WatchStep.WATCHED, detail.videos.first { it.id == uid(71) }.step())
        assertEquals(WatchStep.UNWATCHED, detail.videos.first { it.id == uid(72) }.step())
    }

    @Test
    fun channelsAndVideosCarryTheStepTheServerAnswers() = runBlocking {
        val model = model(library())
        model.loadChannels()
        assertEquals(
            mapOf(uid(60) to 35, uid(61) to 5, uid(63) to 0),
            model.channels!!.associate { it.id to it.watchStep },
        )
        assertEquals(
            "a minute of 42, watched, untouched",
            listOf(5, 100, 0),
            model.channel(uid(60))!!.videos.sortedBy { it.id }.map { it.watchStep },
        )
    }

    @Test
    fun aChannelsStepCountsOnlyTheVideosTheProfileBrowses() = runBlocking {
        val replica = library { db ->
            db.video(75, "Wind-up", channel = 61, published = "2026-11-13T00:00:00Z")
            db.watch(75, 3, watched = true)
            db.watch(70, 3, watched = true)
        }
        val kid = model(replica, profile = 3)
        kid.loadChannels()
        assertEquals(
            "1 of 2; Workbench is not the kid's",
            mapOf(uid(61) to WatchStep(50)),
            kid.steps,
        )
    }

    @Test
    fun aChannelHasItsVideosNewestFirstAndAnEmptyOneIsFound() = runBlocking {
        val model = model(library())
        val detail = model.channel(uid(60))!!
        assertEquals("Workbench Weekly", detail.channel.title)
        assertEquals(ids(70, 71, 72), detail.videos.map { it.id })
        val empty = model.channel(uid(62))!!
        assertEquals(listOf(0, 0), listOf(empty.channel.videoCount, empty.videos.size))
    }

    @Test
    fun aKidSeesOnlyChannelsForKidsAndHidingKidsBrowsesWithoutThem() = runBlocking {
        val replica = library()
        val kid = model(replica, profile = 3)
        kid.loadChannels()
        assertEquals(ids(61), kid.channels!!.map { it.id })
        assertEquals(ids(73), kid.videos(VideoSort.Newest)!!.videos.map { it.id })
        assertNull("a video the kid may not see is not found", kid.video(uid(70)))
        assertEquals("not found", kid.error)
        val robin = model(replica, profile = 2)
        robin.loadChannels()
        assertEquals(ids(63, 60), robin.channels!!.map { it.id })
        assertEquals("opened directly, as the server answers it", uid(73), robin.video(uid(73))?.id)
        assertEquals(
            "but not browsed",
            emptyList<String>(),
            robin.videos(VideoSort.Newest, channelId = uid(61))!!.videos,
        )
    }

    @Test
    fun markAllWatchedMarksEachVideoAtOnceAndQueuesTheChannelsCall() = runBlocking {
        val replica = library { db ->
            // A change made after this one, on another device, stands.
            db.execute(
                "UPDATE watch_state SET changed_at = ? WHERE account_id = ${sqlId(1)} AND item_id = ${sqlId(70)}",
                ms("2100-01-01T00:00:00Z"),
            )
        }
        val model = model(replica)
        assertTrue(model.setWatched(uid(60), true))
        assertTrue("queued, not sent", server.calls.isEmpty())
        val rows = replica.read { db ->
            db.rows(
                "SELECT watched, position_ms, play_count, last_played_at = changed_at FROM watch_state " +
                    "WHERE account_id = ${sqlId(1)} AND item_id IN (${sqlId(70)}, ${sqlId(71)}, ${sqlId(72)}) " +
                    "ORDER BY item_id",
            ) {
                (0..3).map { i -> it.getLong(i) }
            }
        }
        assertEquals("70 keeps the later change", listOf(0L, 60_000L, 0L, 0L), rows[0])
        assertEquals("an already watched one counts no play", listOf(1L, 0L, 0L, 1L), rows[1])
        assertEquals(listOf(1L, 0L, 1L, 1L), rows[2])
        val action = replica.read { db ->
            db.rows("SELECT operation_id, path, body FROM queue.action") {
                    Triple(it.getText(0), it.getText(1), it.getBlob(2).decodeToString())
                }
                .single()
        }
        assertEquals("putYouTubeChannelWatchState", action.first)
        assertEquals("/profiles/${uid(1)}/youtube/channels/${uid(60)}/watch-state", action.second)
        val body = KJson.parseToJsonElement(action.third).jsonObject
        assertEquals("true", body.getValue("watched").jsonPrimitive.content)
        assertTrue("at" in body)
        val touched = replica.read { db ->
            db.rows(
                "SELECT table_name || ' ' || key1 || ' ' || key2 FROM queue.action_touch ORDER BY key2",
            ) {
                it.getText(0)
            }
        }
        assertEquals(listOf(70, 71, 72).map { "watch_state ${uid(1)} ${uid(it)}" }, touched)
        assertEquals(1, model.channel(uid(60))!!.channel.unwatchedCount)
        val unmarked = model.setWatched(uid(60), false)
        assertTrue(model.error, unmarked)
        assertEquals(
            "70 was never marked; 71 and 72 are unmarked",
            3,
            model.channel(uid(60))!!.channel.unwatchedCount,
        )
    }

    private val channelWatchState =
        "PUT /profiles/${uid(1)}/youtube/channels/${uid(60)}/watch-state"

    /** More videos than an action may name, so marking the channel goes to the server at once. */
    private suspend fun bigChannel() = library { db ->
        for (number in 1000 until 1000 + ActionQueue.TOUCHED_LIMIT + 1) db.video(
            number,
            "Clip $number",
            channel = 60,
        )
    }

    @Test
    fun markingAChannelTooBigToQueueIsSentAtOnce() = runBlocking {
        server.on(channelWatchState, 204)
        val replica = bigChannel()
        assertTrue(model(replica).setWatched(uid(60), true))
        assertTrue(server.called(channelWatchState).single().body.contains(""""watched":true"""))
        assertEquals(
            listOf(0L),
            replica.read { db -> db.rows("SELECT COUNT(*) FROM queue.action") { it.getLong(0) } },
        )
    }

    @Test
    fun aForbiddenChannelMarkSentAtOnceSaysTheServersMessage() = runBlocking {
        server.error(channelWatchState, 403, "forbidden", "Kids see no YouTube.")
        val model = model(bigChannel())
        assertFalse(model.setWatched(uid(60), true))
        assertEquals("Kids see no YouTube.", model.error)
    }

    @Test
    fun watchedAndDismissOnAVideoAreQueued() = runBlocking {
        val replica = library()
        val model = model(replica)
        val started = model.video(uid(70))!!
        assertTrue(model.dismiss(started))
        assertEquals(0L, model.video(uid(70))!!.positionMs)
        assertTrue(model.setWatched(started, true))
        assertEquals(true, model.video(uid(70))!!.watched)
        assertTrue(model.setWatched(ids(73), true))
        assertEquals(true, model.video(uid(73))!!.watched)
        assertTrue("nothing is sent until the queue flushes", server.calls.isEmpty())
        assertEquals(
            listOf("dismissWatchState", "putWatchState", "putWatchStates"),
            replica.read { db ->
                db.rows("SELECT operation_id FROM queue.action ORDER BY seq") { it.getText(0) }
            },
        )
    }

    @Test
    fun theAudienceIsSetOnTheChannelThroughTheQueue() = runBlocking {
        val replica = library()
        val model = model(replica)
        val robin = model(replica, profile = 2)
        val kid = model(replica, profile = 3)
        assertEquals("unmarked, adults", Audience.adults, model.audience(uid(60)))
        assertTrue(model.setAudience(uid(60), Audience.kids))
        assertTrue("queued, not sent", server.calls.isEmpty())
        assertEquals(Audience.kids, model.channel(uid(60))?.channel?.audience)
        assertEquals(Audience.kids, model.audience(uid(60)))
        robin.loadChannels()
        assertEquals("not browsed hiding kids'", ids(63), robin.channels!!.map { it.id })

        assertTrue(model.setAudience(uid(60), Audience.everyone))
        robin.loadChannels()
        assertEquals("browsed hiding kids'", ids(63, 60), robin.channels!!.map { it.id })
        kid.loadChannels()
        assertEquals("a kid's too", ids(61, 60), kid.channels!!.map { it.id })
        assertEquals(
            listOf("setAudience", "setAudience"),
            replica.read { db ->
                db.rows("SELECT operation_id FROM queue.action") { it.getText(0) }
            },
        )
    }

    private fun video(id: String) =
        """{"id":$id,"libraryId":"2","channelId":"30","channelTitle":"Workbench Weekly",""" +
            """"title":"Video $id","watched":false,"positionMs":0,"addedAt":"${Json.T}",""" +
            """"durationMs":2520000,"publishedOn":"2026-11-05"}"""

    @Test
    fun aVideoBarIsItsWatchedFractionOnlyWhilePlayResumes() {
        fun decoded(json: String) =
            Serializer.kotlinxSerializationJson.decodeFromString(YouTubeVideo.serializer(), json)
        val unstarted = decoded(video("1"))
        val started = decoded(video("1").replace(""""positionMs":0""", """"positionMs":630000"""))
        val unknownLength = decoded(video("1").replace(""","durationMs":2520000""", ""))
        assertNull(unstarted.resumeProgress())
        assertEquals(0.25, started.resumeProgress()!!, 1e-9)
        assertNull(unknownLength.resumeProgress())
    }

    @Test
    fun publishedReadsAsTheBoardsSayIt() {
        val today = LocalDate.of(2026, 11, 14)
        assertEquals("today", Format.published(today, today))
        assertEquals("yesterday", Format.published(today.minusDays(1), today))
        assertEquals("2 weeks ago", Format.published(today.minusDays(14), today))
        assertEquals("last month", Format.published(today.minusDays(40), today))
        assertEquals("42m", Format.minutes(2_520_000))
    }
}

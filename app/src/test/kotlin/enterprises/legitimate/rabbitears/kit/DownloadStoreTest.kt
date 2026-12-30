package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.DownloadQuality
import enterprises.legitimate.rabbitears.api.models.DownloadTarget
import enterprises.legitimate.rabbitears.api.models.DownloadTitle
import enterprises.legitimate.rabbitears.api.models.DownloadTitle.Kind
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadStoreTest {
    private val dir = Files.createTempDirectory("downloads").toFile()
    private val store = DownloadStore(dir)

    private fun title(
        id: String,
        kind: Kind = Kind.song,
        library: String = "1",
        size: Long = 100,
        watched: Boolean = false,
    ) =
        DownloadTitle(
            id,
            kind,
            library,
            available = true,
            watched = watched,
            positionMs = 0,
            sizeBytes = size,
        )

    private fun item(id: String) = DownloadTarget(itemId = id)

    private fun refs(itemId: String) = store.state.requests.count { itemId in it.titles }

    /** Stores the title's media as if fetched. */
    private fun fetched(id: String) {
        store.media("$id.m4a").apply { parentFile!!.mkdirs() }.writeText("audio")
        store.setTitle(id) { it.copy(file = "$id.m4a", state = TitleState.OnDevice) }
    }

    @Test
    fun aTitleIsBadgedOnTheDeviceAndAContainerOnceAllOfItsRequestIs() {
        val mix = DownloadTarget(playlistId = "5")
        val set = DownloadTarget(collectionId = "9")
        store.put("1", item("30"), "Album", listOf(title("7"), title("8")))
        store.put("1", mix, "Mix", listOf(title("7")))
        store.put("1", set, "Dune", listOf(title("8")))
        assertFalse(store.badged("1", item("30")))
        assertFalse(store.badged("1", item("7")))

        fetched("7")
        assertTrue(store.badged("1", item("7")))
        assertTrue(store.badged("1", mix))
        assertFalse(store.badged("1", item("30")))
        assertFalse(store.badged("1", set))
        assertFalse(store.badged("2", item("7")))
        assertFalse(store.badged("1", DownloadTarget(playlistId = "6")))

        fetched("8")
        assertTrue(store.badged("1", item("30")))
        assertTrue(store.badged("1", set))
    }

    @Test
    fun aTitleInTwoRequestsAndTwoProfilesIsStoredOnceAndGoesWithTheLast() {
        val playlist =
            store.put(
                "1",
                DownloadTarget(playlistId = "5"),
                "Mix",
                listOf(title("7"), title("8")),
            )
        val album = store.put("1", item("30"), "Album", listOf(title("7")))
        val kid = store.put("2", item("7"), "Song", listOf(title("7")))
        fetched("7")
        assertEquals(1, store.state.titles.keys.count { it == "7" })
        assertEquals(3, refs("7"))

        store.remove(playlist.id)
        store.remove(album.id)
        store.flush()
        assertTrue(store.media("7.m4a").exists())
        assertNull(store.title("8"))
        assertEquals(TitleState.OnDevice, store.onDevice("2", "7")?.state)
        assertNull(store.onDevice("1", "7"))

        store.remove(kid.id)
        store.flush()
        assertEquals(0, refs("7"))
        assertNull(store.title("7"))
        assertFalse(store.media("7.m4a").exists())
    }

    @Test
    fun aStandingRequestTakesWhatArrivesAndDropsWhatLeaves() {
        val show = DownloadTarget(itemId = "10")
        val episodes = { ids: List<String> -> ids.map { title(it, Kind.episode) } }
        val first = store.put("1", show, "Severance", episodes(listOf("101", "102")))
        assertTrue(first.container)
        fetched("101")
        val again = store.put("1", show, "Severance", episodes(listOf("102", "103")))
        assertEquals(first.id, again.id)
        assertEquals(listOf("102", "103"), again.titles)
        assertNull(store.title("101"))
        store.flush()
        assertFalse(store.media("101.m4a").exists())
        assertEquals(TitleState.Pending, store.title("103")?.state)
        assertEquals(1, store.requests("1").size)
    }

    @Test
    fun aSingleTitleIsNoContainer() {
        assertFalse(store.put("1", item("1"), "Dune", listOf(title("1", Kind.movie))).container)
    }

    @Test
    fun keepAfterWatchedIsPerLibraryAndAContainerLeavesWhatItRemoves() {
        val tv = "2"
        val otherTv = "3"
        store.setSettings("1", ProfileDownloadSettings(keep = mapOf(tv to false, otherTv to true)))
        val show =
            store.put(
                "1",
                item("10"),
                "Show",
                listOf(
                    title("101", Kind.episode, tv, watched = true),
                    title("102", Kind.episode, tv),
                ),
            )
        assertEquals("a watched episode is not downloaded", listOf("102"), show.titles)
        val kept =
            store.put(
                "1",
                item("20"),
                "Kept",
                listOf(title("201", Kind.episode, otherTv, watched = true)),
            )
        assertEquals(listOf("201"), kept.titles)

        fetched("102")
        store.finished("1", "102")
        assertNull("watched, it is removed", store.title("102"))
        store.flush()
        assertFalse(store.media("102.m4a").exists())

        store.finished("1", "201")
        assertTrue(store.title("201") != null)
    }

    @Test
    fun everyLibraryKeepsWatchedTitlesUntilTurnedOff() {
        assertTrue(store.keeps("1", "1", Kind.movie))
        assertTrue(store.keeps("1", "1", Kind.episode))
        assertTrue(store.keeps("1", "1", Kind.video))
        store.setSettings("1", ProfileDownloadSettings(keep = mapOf("1" to false)))
        assertTrue("music always keeps", store.keeps("1", "1", Kind.song))
        assertFalse(store.keeps("1", "1", Kind.movie))
        assertTrue("another library keeps", store.keeps("1", "2", Kind.episode))
        store.flush()
        assertTrue("a restart keeps the default", DownloadStore(dir).keeps("1", "2", Kind.episode))
    }

    @Test
    fun aStateWrittenBeforeEveryLibraryKeptKeepsOnlyMoviesByDefault() {
        val old = Files.createTempDirectory("downloads").toFile()
        File(old, "state.json").writeText("""{"profiles":{"1":{"keep":{"2":true}}}}""")
        val store = DownloadStore(old)
        assertTrue(store.keeps("1", "1", Kind.movie))
        assertFalse(store.keeps("1", "1", Kind.episode))
        assertFalse(store.keeps("1", "1", Kind.video))
        assertTrue("what was chosen stays", store.keeps("1", "2", Kind.episode))
    }

    @Test
    fun aWatchedTitleAskedForByItselfStays() {
        val episode =
            store.put("1", item("101"), "E1", listOf(title("101", Kind.episode, watched = true)))
        assertEquals(listOf("101"), episode.titles)
        store.finished("1", "101")
        assertTrue(store.title("101") != null)
    }

    @Test
    fun aBigRequestIsAskedAboutUntilTheProfileSaysNotTo() {
        val store = DownloadStore(dir, free = { 1000 })
        assertFalse(store.isBig("1", 50, 200))
        assertTrue(store.isBig("1", 51, 0))
        assertTrue(store.isBig("1", 1, 201))
        store.setSettings("1", store.settings("1").copy(dontAskBig = true))
        assertFalse(store.isBig("1", 51, 201))
        assertTrue("another profile still asks", store.isBig("2", 51, 0))
    }

    @Test
    fun newBytesCountOnlyWhatIsNotStored() {
        store.put("1", item("1"), "A", listOf(title("1", size = 300)))
        assertEquals(50, store.newBytes(listOf(title("1", size = 300), title("2", size = 50))))
    }

    @Test
    fun titlesWaitForSpaceOnlyToLeave2GBFreeAndOneThatFitsGoesFirst() {
        assertEquals(2L * 1024 * 1024 * 1024, DownloadStore.RESERVE_BYTES)
        var free = DownloadStore.RESERVE_BYTES + 1000
        val store = DownloadStore(dir, free = { free })
        store.put(
            "1",
            DownloadTarget(playlistId = "1"),
            "P",
            listOf(title("1", size = 1200), title("2", size = 300)),
        )
        assertEquals("2", store.next()?.itemId)
        assertEquals(TitleState.WaitingForSpace, store.title("1")?.state)

        free = Long.MAX_VALUE
        store.put("1", item("3"), "Big", listOf(title("3", size = 100L * 1024 * 1024 * 1024)))
        store.setTitle("1") { it.copy(state = TitleState.OnDevice) }
        store.setTitle("2") { it.copy(state = TitleState.OnDevice) }
        assertEquals("no allowance holds a title back", "3", store.next()?.itemId)
    }

    @Test
    fun aTitleThatWouldFillTheDiskWaitsForSpaceWhateverTheAllowance() {
        var free = DownloadStore.RESERVE_BYTES + 150
        val store = DownloadStore(dir, free = { free })
        store.put("1", item("1"), "A", listOf(title("1", size = 200)))
        assertNull(store.next())
        assertEquals(TitleState.WaitingForSpace, store.title("1")?.state)

        free = DownloadStore.RESERVE_BYTES + 1000
        assertEquals("1", store.next()?.itemId)
    }

    @Test
    fun aPartialFileOnlyNeedsRoomForWhatIsLeft() {
        val store = DownloadStore(dir, free = { DownloadStore.RESERVE_BYTES + 50 })
        store.put("1", item("1"), "A", listOf(title("1", size = 200)))
        store.setTitle("1") { it.copy(file = "1.m4a") }
        store.media("1.m4a.part").apply { parentFile!!.mkdirs() }.writeBytes(ByteArray(180))
        assertEquals("1", store.next()?.itemId)
    }

    @Test
    fun aFailedTitleWaitsForRetry() {
        store.put("1", item("1"), "A", listOf(title("1")))
        store.setTitle("1") { it.copy(state = TitleState.Failed, error = "x") }
        assertNull(store.next())
        store.retry(listOf("1"))
        assertEquals("1", store.next()?.itemId)
    }

    @Test
    fun signingOutWipesEveryFileAndRequest() {
        store.put("1", item("1"), "A", listOf(title("1")))
        store.put("2", item("2"), "B", listOf(title("2")))
        fetched("1")
        store.wipe()
        assertTrue(store.state.requests.isEmpty())
        assertTrue(store.state.titles.isEmpty())
        store.flush()
        assertFalse(store.media("1.m4a").exists())
        assertTrue(DownloadStore(dir).state.requests.isEmpty())
    }

    @Test
    fun signingOutLeavesDeletingTheFilesToTheWriter() {
        val hold = CountDownLatch(1)
        val writer = Executors.newSingleThreadExecutor()
        val held = DownloadStore(dir, writer = writer)
        held.put("1", item("1"), "A", listOf(title("1")))
        held.media("1.m4a").apply { parentFile!!.mkdirs() }.writeText("audio")
        held.setTitle("1") { it.copy(file = "1.m4a", state = TitleState.OnDevice) }
        writer.execute { hold.await() }
        try {
            val wiping = thread { held.wipe() }
            wiping.join(1_000)
            assertFalse("the caller waited on the disk", wiping.isAlive)
            assertTrue(held.state.titles.isEmpty())
        } finally {
            hold.countDown()
        }
        held.flush()
        assertFalse(held.media("1.m4a").exists())
        assertTrue(DownloadStore(dir).state.requests.isEmpty())
        writer.shutdown()
    }

    @Test
    fun aProfileTheServerNoLongerKnowsLosesOnlyItsOwn() {
        store.put("1", item("1"), "A", listOf(title("1")))
        store.put("2", item("1"), "A", listOf(title("1")))
        store.put("2", item("2"), "B", listOf(title("2")))
        store.wipe("2")
        assertEquals(1, refs("1"))
        assertNull(store.title("2"))
    }

    @Test
    fun syncDropsWhatTheProfileMayNoLongerSee() {
        store.put("1", DownloadTarget(playlistId = "1"), "P", listOf(title("1"), title("2")))
        store.drop("1", listOf("2"))
        assertEquals(listOf("1"), store.requests("1").single().titles)
        assertNull(store.title("2"))
    }

    @Test
    fun stateSurvivesARestart() {
        store.put("1", item("1"), "A", listOf(title("1")))
        store.setSettings("1", ProfileDownloadSettings(preferLocal = false))
        store.flush()
        val again = DownloadStore(dir)
        assertEquals(listOf("1"), again.requests("1").single().titles)
        assertFalse(again.settings("1").preferLocal)
    }

    @Test
    fun qualityIsTheProfilesForTheLibraryElseByKind() {
        assertEquals(DownloadQuality._1080p, store.quality("1", "1", Kind.movie))
        assertEquals(DownloadQuality._720p, store.quality("1", "1", Kind.episode))
        assertEquals(DownloadQuality.aac256, store.quality("1", "1", Kind.song))
        assertEquals(DownloadQuality._720p, store.quality("1", "1", Kind.video))
        store.setSettings(
            "1",
            ProfileDownloadSettings(qualities = mapOf("1" to DownloadQuality._480p)),
        )
        assertEquals(DownloadQuality._480p, store.quality("1", "1", Kind.movie))
        assertEquals("another library", DownloadQuality._1080p, store.quality("1", "2", Kind.movie))
        assertEquals("another profile", DownloadQuality._1080p, store.quality("2", "1", Kind.movie))
        store.flush()
        assertEquals(DownloadQuality._480p, DownloadStore(dir).quality("1", "1", Kind.movie))
    }

    @Test
    fun aStoredTitleTheServerGaveNoQualityTakesItsLibrarys() {
        store.setSettings(
            "1",
            ProfileDownloadSettings(qualities = mapOf("2" to DownloadQuality._480p)),
        )
        store.put(
            "1",
            DownloadTarget(playlistId = "1"),
            "P",
            listOf(title("1", Kind.movie, library = "2"), title("2", Kind.episode)),
        )
        assertEquals(DownloadQuality._480p, store.title("1")?.quality)
        assertEquals(DownloadQuality._720p, store.title("2")?.quality)
    }

    @Test
    fun aStateWrittenBeforeQualityByLibraryReadsTheDefaultsByKind() {
        val old = Files.createTempDirectory("downloads").toFile()
        File(old, "state.json")
            .writeText(
                """{"profiles":{"1":{"preferLocal":false,"quality":"360p"}},""" +
                    """"device":{"quality":"original","allowanceBytes":5}}""",
            )
        val store = DownloadStore(old)
        assertEquals(DownloadQuality._1080p, store.quality("1", "1", Kind.movie))
        assertFalse(store.settings("1").preferLocal)
    }

    @Test
    fun changesAreWrittenByTheWriterAndSeveralShareOneWrite() {
        val queued = mutableListOf<Runnable>()
        val store = DownloadStore(dir, writer = { queued += it })
        store.put("1", item("1"), "A", listOf(title("1")))
        store.setSettings("1", ProfileDownloadSettings(preferLocal = false))
        assertFalse("the caller's thread writes nothing", File(dir, "state.json").exists())
        assertEquals(1, queued.size)

        queued.forEach { it.run() }
        val again = DownloadStore(dir)
        assertEquals(listOf("1"), again.requests("1").single().titles)
        assertFalse("the write holds the latest change", again.settings("1").preferLocal)
    }

    @Test
    fun aChangeThatChangesNothingWritesNothing() {
        store.put("1", item("1"), "A", listOf(title("1")))
        store.flush()
        val written = File(dir, "state.json").apply { setLastModified(1_000) }

        store.put("1", item("1"), "A", listOf(title("1")))
        store.setDevice(store.device)
        store.setTitle("1") { it }
        store.flush()
        assertEquals(1_000L, written.lastModified())
    }

    @Test
    fun progressStaysInMemoryButANewEtagIsWrittenAtOnce() {
        store.put("1", item("1"), "A", listOf(title("1")))
        store.setTitle("1") { it.copy(file = "1.m4a", etag = "\"e1\"") }
        store.flush()
        val written = File(dir, "state.json").apply { setLastModified(1_000) }

        store.progress("1", 500, "\"e1\"")
        store.flush()
        assertEquals(500L, store.inFlight["1"])
        assertEquals("a megabyte of progress writes nothing", 1_000L, written.lastModified())

        store.progress("1", 600, "\"e2\"")
        store.flush()
        assertEquals("\"e2\"", DownloadStore(dir).title("1")?.etag)
    }

    @Test
    fun aTitleLeftDownloadingByADeadProcessResumesWhereItStopped() {
        store.put("1", item("1"), "A", listOf(title("1")))
        store.setTitle("1") {
            it.copy(
                state = TitleState.Downloading,
                file = "1.m4a",
                etag = "\"e1\"",
                sizeBytes = 100,
                receivedBytes = 40,
            )
        }
        store.flush()
        val again = DownloadStore(dir)
        val resumed = again.title("1")!!
        assertEquals(TitleState.Pending, resumed.state)
        assertEquals("1.m4a", resumed.file)
        assertEquals("\"e1\"", resumed.etag)
        assertEquals(40L, resumed.receivedBytes)
        assertEquals("1", again.next()?.itemId)
    }

    @Test
    fun removingAllDownloadsKeepsWhatEachProfileAndTheDeviceChose() {
        store.put("1", item("1"), "A", listOf(title("1")))
        store.put("2", item("2"), "B", listOf(title("2")))
        fetched("1")
        store.setSettings("1", ProfileDownloadSettings(dontAskBig = true))
        store.setDevice(DeviceDownloadSettings(wifiOnly = false, keepsWatched = false))
        store.setMe("{}")
        store.removeAll()
        store.flush()
        assertTrue(store.state.requests.isEmpty())
        assertTrue(store.state.titles.isEmpty())
        assertFalse(store.media("1.m4a").exists())
        assertTrue(store.settings("1").dontAskBig)
        assertFalse(store.device.wifiOnly)
        assertEquals("{}", store.state.me)
    }

    @Test
    fun wipingWithSettingsAlsoResetsWhatWasChosen() {
        store.put("1", item("1"), "A", listOf(title("1")))
        store.setSettings("1", ProfileDownloadSettings(dontAskBig = true))
        store.setDevice(DeviceDownloadSettings(wifiOnly = false, keepsWatched = false))
        store.wipe(settings = true)
        assertFalse(store.settings("1").dontAskBig)
        assertEquals(DeviceDownloadSettings(wifiOnly = true, keepsWatched = true), store.device)
    }

    /** A store whose writes wait in [queued] until a test runs them. */
    private fun queuing(queued: MutableList<Runnable>, debounceMs: Long = 60_000) =
        DownloadStore(
            Files.createTempDirectory("downloads").toFile(),
            writer = { synchronized(queued) { queued += it } },
            debounceMs = debounceMs,
        )

    private fun MutableList<Runnable>.drain() =
        synchronized(this) { toList().also { clear() } }.forEach { it.run() }

    @Test
    fun progressLeavesTheStateTheTilesReadAlone() {
        store.put("1", item("1"), "A", listOf(title("1", size = 1000)))
        store.setTitle("1") {
            it.copy(
                state = TitleState.Downloading,
                file = "1.m4a",
                etag = "\"e1\"",
                sizeBytes = 1000,
            )
        }
        val before = store.state

        store.progress("1", 250, "\"e1\"")
        assertSame("a report replaces nothing the tiles read", before, store.state)
        assertEquals(0.25, store.progressOf(store.title("1")!!), 1e-9)

        store.progress("1", 500, "\"e1\"")
        assertSame(before, store.state)
        assertEquals(0.5, store.progressOf(store.title("1")!!), 1e-9)
        assertEquals(0L, store.title("1")?.receivedBytes)

        store.setTitle("1") { it.copy(state = TitleState.OnDevice, receivedBytes = 1000) }
        assertTrue("a title that left Downloading has no bytes in flight", store.inFlight.isEmpty())
        assertEquals(1.0, store.progressOf(store.title("1")!!), 1e-9)
    }

    @Test
    fun theNoticeChangesOnlyWithTheWaitingCountOrThePercentOfTheTitleUnderWay() {
        val mix = DownloadTarget(playlistId = "1")
        store.put("1", mix, "P", listOf(title("1", size = 1000), title("2"), title("3")))
        assertEquals(DownloadStore.Notice(3, null), store.notice())

        store.setTitle("1") { it.copy(state = TitleState.Downloading, sizeBytes = 1000) }
        store.progress("1", 100, null)
        assertEquals(DownloadStore.Notice(2, 10), store.notice())
        store.progress("1", 105, null)
        assertEquals(
            "under a percent more is no change",
            DownloadStore.Notice(2, 10),
            store.notice(),
        )
        store.progress("1", 200, null)
        assertEquals(DownloadStore.Notice(2, 20), store.notice())
    }

    @Test
    fun theDeviceHasWorkWhileATitleWaitsOrIsFetchedOrAClaimIsToBeLetGo() {
        assertFalse(store.hasWork)
        store.put("1", item("1"), "A", listOf(title("1")))
        assertTrue(store.hasWork)
        store.setTitle("1") { it.copy(state = TitleState.Failed, error = "x") }
        assertFalse("a failed title waits for the person", store.hasWork)
        store.setTitle("1") { it.copy(state = TitleState.Downloading) }
        assertTrue(store.hasWork)
        fetched("1")
        assertFalse(store.hasWork)
        store.remove(store.state.requests.single().id)
        store.claimed("1", Claim("9", "1"))
        assertTrue("a claim of a title that is gone is let go of", store.hasWork)
    }

    @Test
    fun fittingListsTheWaitingTitlesThatFitTheDiskTogetherAndSkipsTheRest() {
        val store = DownloadStore(dir, free = { DownloadStore.RESERVE_BYTES + 250 })
        store.put(
            "1",
            DownloadTarget(playlistId = "1"),
            "P",
            listOf(
                title("1", size = 100),
                title("2", size = 100),
                title("3", size = 100),
                title("4", size = 100),
            ),
        )
        store.setTitle("2") { it.copy(state = TitleState.OnDevice, file = "2.m4a") }
        assertEquals(listOf("1", "3"), store.fitting().map { it.itemId })
    }

    @Test
    fun aTitlesMovesAreWrittenAfterTheDelayAndFlushWritesThemAtOnce() {
        val writer = Executors.newSingleThreadExecutor()
        val slow = DownloadStore(dir, writer = writer, debounceMs = 60_000)
        slow.put("1", item("1"), "A", listOf(title("1")))
        slow.flush()

        slow.setTitle("1") { it.copy(state = TitleState.Failed, error = "x") }
        writer.submit {}.get()
        assertEquals(
            "a move waits out the delay",
            TitleState.Pending,
            DownloadStore(dir).title("1")?.state,
        )
        slow.flush()
        assertEquals(TitleState.Failed, DownloadStore(dir).title("1")?.state)
        writer.shutdown()
    }

    @Test
    fun aMoveReachesTheFileOnceTheDelayHasPassed() {
        val quick = DownloadStore(dir, debounceMs = 50)
        quick.put("1", item("1"), "A", listOf(title("1")))
        quick.flush()
        quick.setTitle("1") { it.copy(state = TitleState.Failed, error = "x") }
        val deadline = System.currentTimeMillis() + 5_000
        while (
            DownloadStore(dir).title("1")?.state != TitleState.Failed &&
                System.currentTimeMillis() < deadline
        ) Thread.sleep(25)
        assertEquals(TitleState.Failed, DownloadStore(dir).title("1")?.state)
    }

    @Test
    fun movesWithinTheDelayShareOneWriteAndUrgentChangesWriteAtOnce() {
        val queued = mutableListOf<Runnable>()
        val store = queuing(queued, debounceMs = 400)
        val mix = DownloadTarget(playlistId = "1")
        store.put("1", mix, "P", listOf(title("1"), title("2"), title("3")))
        assertEquals("a request is written at once", 1, queued.size)
        queued.drain()

        store.setTitle("1") { it.copy(state = TitleState.Downloading) }
        store.setTitle("1") { it.copy(file = "1.m4a") }
        store.setMe("{}")
        store.released(Claim("1", "1"))
        store.awaitNetwork(TitleState.WaitingForWifi)
        assertTrue("a move is not written yet", queued.isEmpty())
        val deadline = System.currentTimeMillis() + 5_000
        while (
            synchronized(queued) { queued.isEmpty() } && System.currentTimeMillis() < deadline
        ) Thread.sleep(10)
        Thread.sleep(150)
        assertEquals("the moves share one write", 1, queued.size)
        queued.drain()

        store.setTitle("1", urgent = true) { it.copy(state = TitleState.OnDevice) }
        assertEquals("a title landing is written at once", 1, queued.size)
        queued.drain()
        store.setSettings("1", ProfileDownloadSettings(preferLocal = false))
        assertEquals(1, queued.size)
        queued.drain()
        store.claimed("2", Claim("5", "1"))
        assertEquals("a claim is written at once", 1, queued.size)
    }

    @Test
    fun aBatchOfClaimsAndRefusalsIsOneChangeAndOneWrite() {
        val queued = mutableListOf<Runnable>()
        val store = queuing(queued)
        store.put(
            "1",
            DownloadTarget(playlistId = "1"),
            "P",
            listOf(title("1"), title("2"), title("3")),
        )
        queued.drain()

        store.claimed(
            mapOf("1" to Claim("5", "1"), "9" to Claim("6", "1")),
            mapOf("3" to "No longer available."),
        )
        assertEquals(1, queued.size)
        assertEquals(Claim("5", "1"), store.title("1")?.claim)
        assertNull(store.title("2")?.claim)
        assertEquals(TitleState.Failed, store.title("3")?.state)
        assertEquals("No longer available.", store.title("3")?.error)
        assertEquals(
            "a claim of a title that is gone is kept to be let go of",
            listOf(Claim("6", "1")),
            store.state.releases,
        )
    }

    @Test
    fun retryingTheFailedTitlesIsOneChangeAndLeavesTheOthersAlone() {
        val queued = mutableListOf<Runnable>()
        val store = queuing(queued)
        store.put(
            "1",
            DownloadTarget(playlistId = "1"),
            "P",
            listOf(title("1"), title("2"), title("3")),
        )
        store.setTitle("1") { it.copy(state = TitleState.Failed, error = "x") }
        store.setTitle("2") { it.copy(state = TitleState.Failed, error = "y") }
        store.setTitle("3") { it.copy(state = TitleState.Downloading) }
        queued.drain()

        store.retry(listOf("1", "2", "3"))
        assertEquals(1, queued.size)
        assertEquals(TitleState.Pending, store.title("1")?.state)
        assertNull(store.title("1")?.error)
        assertEquals(TitleState.Pending, store.title("2")?.state)
        assertEquals(
            "a title that did not fail is not touched",
            TitleState.Downloading,
            store.title("3")?.state,
        )
    }

    @Test
    fun theStateIsReadByTheLoaderAndNotByTheThreadThatBuiltTheStore() {
        store.put("1", item("1"), "A", listOf(title("1")))
        store.flush()
        val queued = mutableListOf<Runnable>()
        val again = DownloadStore(dir, loader = { queued += it })
        assertEquals("nothing is read yet", 1, queued.size)
        queued.single().run()
        assertEquals(listOf("1"), again.requests("1").single().titles)
    }

    @Test
    fun aStateAlreadyAsItWouldBeWrittenIsNotWrittenAgainAtStart() {
        store.put("1", item("1"), "A", listOf(title("1")))
        store.flush()
        val written = File(dir, "state.json").apply { setLastModified(1_000) }

        val again = DownloadStore(dir, loader = { it.run() })
        assertEquals(1, again.requests("1").size)
        again.flush()
        assertEquals(1_000L, written.lastModified())
    }

    @Test
    fun aStateNeedingMigrationIsWrittenOnceAtStartAndTheMetadataFolderGoes() {
        val old = Files.createTempDirectory("downloads").toFile()
        File(old, "state.json").writeText("""{"profiles":{"1":{"keep":{"2":true},"retired":1}}}""")
        File(old, "meta").apply { mkdirs() }.resolve("x.json").writeText("{}")

        val store = DownloadStore(old, loader = { it.run() })
        assertTrue(store.keeps("1", "2", Kind.episode))
        store.flush()
        assertFalse(
            "stale fields are written over",
            File(old, "state.json").readText().contains("retired"),
        )
        assertFalse(File(old, "meta").exists())
    }

    @Test
    fun aStateThatCannotBeReadStartsFreshAndIsWrittenOver() {
        val old = Files.createTempDirectory("downloads").toFile()
        File(old, "state.json").writeText("not json")
        val store = DownloadStore(old, loader = { it.run() })
        assertTrue(store.state.requests.isEmpty())
        store.flush()
        assertTrue(DownloadStore(old).state.requests.isEmpty())
        assertFalse(File(old, "state.json").readText().contains("not json"))
    }

    @Test
    fun aTitleThatGoesIsWrittenOutBeforeItsFilesAreDeleted() {
        val queued = mutableListOf<Runnable>()
        val store = queuing(queued)
        store.put("1", item("1"), "A", listOf(title("1")))
        store.media("1.m4a").apply { parentFile!!.mkdirs() }.writeText("audio")
        store.setTitle("1") { it.copy(file = "1.m4a", state = TitleState.OnDevice) }
        queued.drain()

        store.remove(store.state.requests.single().id)
        assertEquals("the state without it, then its files", 2, queued.size)
        queued[0].run()
        assertNull(DownloadStore(store.dir).title("1"))
        assertTrue(store.media("1.m4a").exists())
        queued[1].run()
        assertFalse(store.media("1.m4a").exists())
    }
}

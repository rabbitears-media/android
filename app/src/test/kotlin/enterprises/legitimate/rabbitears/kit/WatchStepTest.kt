package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.DownloadQuality
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The cases of the server's fixtures/watch-step.json, which every client checks: its copy in
 * resources, taken by scripts/replica-schema.sh, and the same cases written out here.
 */
class WatchStepTest {
    @Serializable private class Cases(val titles: List<Title>, val containers: List<Container>)

    @Serializable
    private class Title(
        val name: String,
        val watched: Boolean,
        val positionMs: Long,
        val durationMs: Long?,
        val step: Int,
    )

    @Serializable
    private class Container(
        val name: String,
        val total: Int,
        val watched: Int,
        val started: Boolean,
        val step: Int,
    )

    @Test
    fun aTitlesStepIsItsPositionsShareRoundedUpToFives() {
        val hour = 3_600_000L
        for (case in
            listOf(
                Title("never played", false, 0, hour, 0),
                Title("watched", true, 0, hour, 100),
                Title("watched, rewatching", true, 1_800_000, hour, 100),
                Title("position 1 ms", false, 1, hour, 5),
                Title("exactly 5%", false, 180_000, hour, 5),
                Title("just past 5%", false, 180_001, hour, 10),
                Title("exactly half", false, 1_800_000, hour, 50),
                Title("86%", false, 86, 100, 90),
                Title("exactly 90%", false, 90, 100, 90),
                Title("91%", false, 91, 100, 95),
                Title("99.9%", false, 999, 1000, 95),
                Title("at the end", false, 1000, 1000, 95),
                Title("past the end", false, 2000, 1000, 95),
                Title("unknown duration", false, 600_000, null, 5),
                Title("zero duration", false, 600_000, 0, 5),
                Title("unknown duration, never played", false, 0, null, 0),
                Title("unknown duration, watched", true, 0, null, 100),
            )) assertEquals(
            case.name,
            case.step,
            WatchStep.title(case.watched, case.positionMs, case.durationMs).percent,
        )
    }

    @Test
    fun aContainersStepIsItsWatchedShareRoundedUpToFives() {
        for (case in
            listOf(
                Container("empty", 0, 0, false, 100),
                Container("none watched, none started", 10, 0, false, 0),
                Container("none watched, one started", 10, 0, true, 5),
                Container("1 of 21", 21, 1, false, 5),
                Container("1 of 20", 20, 1, false, 5),
                Container("2 of 20", 20, 2, false, 10),
                Container("1 of 3", 3, 1, false, 35),
                Container("1 of 2", 2, 1, true, 50),
                Container("2 of 3", 3, 2, false, 70),
                Container("19 of 20", 20, 19, false, 95),
                Container("20 of 21", 21, 20, false, 95),
                Container("39 of 40", 40, 39, true, 95),
                Container("all watched", 40, 40, false, 100),
                Container("all watched, one rewatching", 3, 3, true, 100),
                Container("one title, watched", 1, 1, false, 100),
                Container("one title, started", 1, 0, true, 5),
                Container("no rows, counts that disagree", 0, -1, true, 100),
                Container("fewer rows than unwatched", 4, -2, true, 5),
                Container("fewer rows than unwatched, none started", 4, -2, false, 0),
            )) assertEquals(
            case.name,
            case.step,
            WatchStep.container(case.total, case.watched, case.started).percent,
        )
    }

    private val shared = WatchStepTest::class.java.getResource("/watch-step.json")!!.readText()

    @Test
    fun everySharedCaseHasItsStep() {
        val cases = Json.decodeFromString<Cases>(shared)
        assertEquals(17, cases.titles.size)
        assertEquals(16, cases.containers.size)
        for (case in cases.titles) assertEquals(
            case.name,
            case.step,
            WatchStep.title(case.watched, case.positionMs, case.durationMs).percent,
        )
        for (case in cases.containers) assertEquals(
            case.name,
            case.step,
            WatchStep.container(case.total, case.watched, case.started).percent,
        )
    }

    /** Run by scripts/downloads-e2e.sh, which names the server's fixtures. */
    @Test
    fun theSharedCasesAreTheServers() {
        val fixtures = System.getenv("RABBIT_EARS_FIXTURES")
        assumeTrue("needs scripts/downloads-e2e.sh", fixtures != null)
        assertEquals(
            "run scripts/replica-schema.sh",
            File(fixtures, "watch-step.json").readText(),
            shared,
        )
    }

    @Test
    fun aMarkSaysHowMuchIsWatched() {
        assertEquals("Unwatched", WatchStep.UNWATCHED.label)
        assertEquals("5% watched", WatchStep(5).label)
        assertEquals("95% watched", WatchStep(95).label)
    }

    @Test
    fun aDownloadNamesItsResolutionWhenItHasOne() {
        assertEquals("Downloaded (1080p)", downloadedLabel(DownloadQuality._1080p))
        assertEquals("Downloaded (480p)", downloadedLabel(DownloadQuality._480p))
        assertEquals("Downloaded", downloadedLabel(DownloadQuality.original))
        assertEquals("Downloaded", downloadedLabel(null))
    }

    @Test
    fun theSmallMarksAreNamedForTheirMeaning() {
        assertEquals("Smart playlist", StatusMark.Smart.label)
        assertEquals("Shared", StatusMark.Shared.label)
        assertEquals("Downloaded", StatusMark.Downloaded.label)
    }
}

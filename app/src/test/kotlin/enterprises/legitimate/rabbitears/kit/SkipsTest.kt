package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.Account
import enterprises.legitimate.rabbitears.api.models.AccountKind
import enterprises.legitimate.rabbitears.api.models.FilterMode
import enterprises.legitimate.rabbitears.api.models.MediaSegment
import enterprises.legitimate.rabbitears.api.models.MediaSegment.Kind
import enterprises.legitimate.rabbitears.api.models.MediaSegment.Source
import enterprises.legitimate.rabbitears.api.models.SkipMode
import java.time.OffsetDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkipsTest {
    private val intro = MediaSegment("i", Kind.intro, 30_000, 90_000, Source.audio)
    private val credits = MediaSegment("c", Kind.credits, 2_500_000, 2_597_000, Source.chapter)
    private val length = 2_600_000L

    private fun skips(
        intro: SkipMode = SkipMode.button,
        credits: SkipMode = SkipMode.button,
        together: () -> Boolean = { false },
    ) =
        Skips(
            listOf(this.intro, this.credits),
            { if (it == Kind.intro) intro else credits },
            together,
        )

    @Test
    fun aSegmentRunsFromItsStartToBeforeItsEnd() {
        val all = listOf(intro, credits)
        assertNull(Skips.segmentAt(all, 29_999))
        assertEquals(intro, Skips.segmentAt(all, 30_000))
        assertEquals(intro, Skips.segmentAt(all, 89_999))
        assertNull(Skips.segmentAt(all, 90_000))
        assertEquals(credits, Skips.segmentAt(all, 2_596_999))
    }

    @Test
    fun aSegmentEndsWhereTheFileEndsWhenThatComesFirst() {
        val all = listOf(intro, credits)
        assertNull(Skips.segmentAt(all, 2_590_000, durationMs = 2_590_000))
        assertEquals(credits, Skips.segmentAt(all, 2_589_999, durationMs = 2_590_000))
        // A file whose length is not known yet ends each where it says.
        assertEquals(credits, Skips.segmentAt(all, 2_596_999, durationMs = 0))
    }

    @Test
    fun buttonShowsTheControlAndNeverSkips() {
        val skips = skips()
        assertEquals(Skips.At(), skips.at(10_000, length))
        assertEquals(Skips.At(show = intro), skips.at(30_000, length))
        assertEquals(Skips.At(show = intro), skips.at(31_000, length))
        assertEquals(Skips.At(show = credits), skips.at(2_550_000, length))
    }

    @Test
    fun offShowsNothing() {
        val skips = skips(intro = SkipMode.off)
        assertEquals(Skips.At(), skips.at(40_000, length))
        assertEquals(Skips.At(show = credits), skips.at(2_550_000, length))
    }

    @Test
    fun autoSkipsOncePerPlaybackThenShowsTheControl() {
        val skips = skips(intro = SkipMode.auto, credits = SkipMode.auto)
        assertEquals(Skips.At(skip = intro), skips.at(30_500, length))
        assertEquals(Skips.At(show = intro), skips.at(31_000, length))
        assertEquals(Skips.At(skip = credits), skips.at(2_500_000, length))
    }

    @Test
    fun autoSkipsWhenPlayStartsInTheSegment() {
        val skips = skips(intro = SkipMode.auto)
        assertEquals(Skips.At(skip = intro), skips.at(60_000, length))
    }

    @Test
    fun aSeekOfTheViewersIntoTheSegmentShowsTheControlInsteadOfSkipping() {
        val skips = skips(intro = SkipMode.auto, credits = SkipMode.auto)
        skips.seeked(45_000)
        assertEquals(Skips.At(show = intro), skips.at(45_000, length))
        // A seek that lands outside every segment leaves auto as it was.
        skips.seeked(1_000_000)
        assertEquals(Skips.At(skip = credits), skips.at(2_500_200, length))
    }

    @Test
    fun aWatchTogetherShowsTheControlInPlaceOfAuto() {
        var together = true
        val skips = skips(intro = SkipMode.auto, credits = SkipMode.auto) { together }
        assertEquals(Skips.At(show = intro), skips.at(30_000, length))
        together = false
        // Its one auto skip was the group's to take; it stays the viewer's.
        assertEquals(Skips.At(show = intro), skips.at(31_000, length))
        assertEquals(Skips.At(skip = credits), skips.at(2_500_000, length))
    }

    @Test
    fun aSegmentOfAKindThisBuildDoesNotKnowIsLeftOut() {
        val other = MediaSegment("o", Kind.unknown_default_open_api, 0, 10_000, Source.audio)
        val skips = Skips(listOf(other), { SkipMode.button }, { false })
        assertEquals(Skips.At(), skips.at(5_000, length))
    }

    @Test
    fun skippingSeeksToTheSegmentsEnd() {
        assertEquals(90_000, Skips.skipTo(intro, length, together = false))
        val early = credits.copy(endMs = length - 5_001)
        assertEquals(length - 5_001, Skips.skipTo(early, length, together = false))
    }

    @Test
    fun creditsEndingWithinFiveSecondsOfTheEndEndPlayback() {
        val last = credits.copy(endMs = length - 5_000)
        assertEquals(length, Skips.skipTo(last, length, together = false))
        assertEquals(length, Skips.skipTo(credits, length, together = false))
        // An intro that ends near the end is still an intro.
        assertEquals(2_597_000, Skips.skipTo(credits.copy(kind = Kind.intro), length, false))
    }

    @Test
    fun inAWatchTogetherCreditsToTheEndLandOneSecondShort() {
        assertEquals(length - 1_000, Skips.skipTo(credits, length, together = true))
        assertEquals(90_000, Skips.skipTo(intro, length, together = true))
    }

    @Test
    fun anUnknownLengthSkipsToTheSegmentsEnd() {
        assertEquals(2_597_000, Skips.skipTo(credits, 0, together = false))
    }

    @Test
    fun theModeIsTheProfilesAndButtonWhenItNeverChose() {
        val profile =
            Account(
                id = "p",
                kind = AccountKind.adult,
                name = "Ada",
                isAdmin = false,
                hasPin = false,
                pinLocked = false,
                pending = false,
                filterMode = FilterMode.ratings,
                createdAt = OffsetDateTime.MIN,
                modifiedAt = OffsetDateTime.MIN,
                introSkip = SkipMode.auto,
                creditsSkip = SkipMode.off,
            )
        assertEquals(SkipMode.auto, Skips.mode(profile, Kind.intro))
        assertEquals(SkipMode.off, Skips.mode(profile, Kind.credits))
        assertEquals(SkipMode.button, Skips.mode(null, Kind.intro))
        val unset = profile.copy(introSkip = null, creditsSkip = SkipMode.unknown_default_open_api)
        assertEquals(SkipMode.button, Skips.mode(unset, Kind.intro))
        assertEquals(SkipMode.button, Skips.mode(unset, Kind.credits))
    }

    @Test
    fun settingsNameEachModeForItsKind() {
        assertEquals(
            listOf("Show Skip Intro", "Skip automatically", "Off"),
            Skips.MODES.map { Skips.modeName(Kind.intro, it) },
        )
        assertEquals(
            listOf("Show Skip Credits", "Skip automatically", "Off"),
            Skips.MODES.map { Skips.modeName(Kind.credits, it) },
        )
    }

    @Test
    fun theControlIsNamedForItsKind() {
        assertEquals("Skip Intro", Skips.label(intro))
        assertEquals("Skip Credits", Skips.label(credits))
    }

    @Test
    fun theReplicaGivesAFilesSegmentsByStart() = runBlocking {
        val fixture = ReplicaFixture()
        try {
            val replica =
                fixture.v1(sample = true) { db ->
                    for ((id, kind, start) in
                        listOf(Triple(0x702, "credits", 2_500_000L), Triple(0x701, "intro", 0L))) db
                        .execute(
                            "INSERT INTO media_segment VALUES (?, ?, ?, ?, ?, 'audio')",
                            idBytes(id),
                            idBytes(0x700),
                            kind,
                            start,
                            start + 60_000,
                        )
                }
            val catalog =
                CatalogModel(
                    FakeServer().api(),
                    replica,
                    ActionQueue(replica, FakeServer().api()),
                    uid(1),
                )
            assertEquals(
                listOf(
                    MediaSegment(uid(0x701), Kind.intro, 0, 60_000, Source.audio),
                    MediaSegment(uid(0x702), Kind.credits, 2_500_000, 2_560_000, Source.audio),
                ),
                catalog.segments(uid(0x700)),
            )
            assertEquals(emptyList<MediaSegment>(), catalog.segments(uid(0x703)))
        } finally {
            fixture.remove()
        }
    }

    @Test
    fun aReplicaOfAServerBefore060HasNoSegmentsAndButtonModes() = runBlocking {
        val fixture = ReplicaFixture()
        try {
            val replica = fixture.v1(sample = true, schema = ReplicaFixture.SCHEMA_0_58)
            val catalog =
                CatalogModel(
                    FakeServer().api(),
                    replica,
                    ActionQueue(replica, FakeServer().api()),
                    uid(1),
                )
            assertEquals(emptyList<MediaSegment>(), catalog.segments(uid(0x700)))
            val modes = replica.read { db ->
                db.rows(
                    "SELECT count(*) FROM account WHERE intro_skip IS NULL AND credits_skip IS NULL",
                ) {
                    it.getLong(0)
                }
            }
            assertTrue(modes.single() > 0)
        } finally {
            fixture.remove()
        }
    }
}

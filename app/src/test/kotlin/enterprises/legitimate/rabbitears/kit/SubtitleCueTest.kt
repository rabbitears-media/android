package enterprises.legitimate.rabbitears.kit

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubtitleCueTest {
    private fun cue(start: Long, end: Long, text: String = "$start") = SubtitleCue(start, end, text)

    /** What the player showed before the lookup was a search: the first cue showing, in order. */
    private fun scan(cues: List<SubtitleCue>, ms: Long) =
        cues.sortedBy { it.startMs }.firstOrNull { it.startMs <= ms && ms < it.endMs }?.text

    @Test
    fun aCueShowsFromItsStartUntilItsEnd() {
        val track = CueTrack(listOf(cue(1_000, 2_000, "a"), cue(3_000, 4_000, "b")))
        assertNull(track.at(999))
        assertEquals("a", track.at(1_000))
        assertEquals("a", track.at(1_999))
        assertNull(track.at(2_000))
        assertNull(track.at(2_999))
        assertEquals("b", track.at(3_000))
        assertNull(track.at(4_000))
    }

    @Test
    fun nothingShowsWithNoCues() {
        assertNull(CueTrack().at(0))
    }

    @Test
    fun aLongCueStillShowsAfterAShorterOneStartedInsideItEnded() {
        val track = CueTrack(listOf(cue(0, 5_000, "long"), cue(3_000, 4_000, "short")))
        assertEquals("long", track.at(3_500))
        assertEquals("long", track.at(4_500))
        assertNull(track.at(5_000))
    }

    @Test
    fun cuesOutOfOrderInTheFileAreFoundAsIfInOrder() {
        val track = CueTrack(listOf(cue(5_000, 6_000, "late"), cue(1_000, 2_000, "early")))
        assertEquals("early", track.at(1_500))
        assertEquals("late", track.at(5_500))
    }

    @Test
    fun answersAsAScanDoesForAnyCuesAndAnyTime() {
        val random = Random(7)
        repeat(50) {
            val cues =
                List(random.nextInt(0, 40)) {
                    val start = random.nextLong(0, 100_000)
                    cue(start, start + random.nextLong(1, 20_000), "c$it")
                }
            val track = CueTrack(cues)
            for (ms in 0L..125_000L step 250) assertEquals("at $ms", scan(cues, ms), track.at(ms))
        }
    }
}

package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackEchoTest {
    private var now = 1_000_000L
    private val feed = LiveFeed { now }
    private val heard = mutableListOf<Set<String>?>()
    private val hearing =
        CoroutineScope(Dispatchers.Unconfined).launch(start = CoroutineStart.UNDISPATCHED) {
            feed.watchChanges.collect { heard += it }
        }

    init {
        feed.profile = uid(1)
        heard.clear()
    }

    @After fun stopHearing() = hearing.cancel()

    private fun watched(vararg items: Int) =
        Replica.Change(
            Replica.Group.Watched,
            mapOf("watch_state" to items.map { listOf<Any>(uid(1), uid(it)) }.toSet()),
        )

    private fun report(vararg items: Int) = feed.changed(watched(*items))

    /** Past where a position is first kept and the report that keeps it. */
    private fun settle() {
        now += PlaybackEcho.SETTLE_MS
    }

    @Test
    fun withNothingPlayingHereEveryChangePasses() {
        report(20)
        report(20)
        assertEquals(listOf<Set<String>?>(setOf(uid(20)), setOf(uid(20))), heard)
    }

    @Test
    fun theReportsOfWhatPlaysHereWaitForItsEndAndComeBackAsOneChange() {
        feed.playing(uid(20))
        report(20)
        assertEquals("the start's own report passes", listOf<Set<String>?>(setOf(uid(20))), heard)
        heard.clear()
        settle()
        report(20)
        assertEquals("the first past it carries the position kept", 1, heard.size)
        heard.clear()

        repeat(3) {
            now += 10_000
            report(20)
        }
        assertEquals("the rest are held", emptyList<Set<String>?>(), heard)

        feed.playing(null)
        assertEquals("once, whatever was held", listOf<Set<String>?>(setOf(uid(20))), heard)
        feed.playing(null)
        assertEquals(1, heard.size)
    }

    @Test
    fun aChangeNamingAnotherItemOrEveryItemPassesWhileItPlays() {
        feed.playing(uid(20))
        settle()
        report(20)
        heard.clear()

        report(21)
        report(20, 21)
        feed.changed(Replica.Change(Replica.Group.Watched))
        assertEquals(listOf(setOf(uid(21)), setOf(uid(20), uid(21)), null), heard)

        heard.clear()
        report(20)
        assertEquals(emptyList<Set<String>?>(), heard)
    }

    @Test
    fun anotherItemStartingBringsBackWhatWasHeldForTheLast() {
        feed.playing(uid(20))
        settle()
        report(20)
        report(20)
        heard.clear()

        feed.playing(uid(30))
        assertEquals(listOf<Set<String>?>(setOf(uid(20))), heard)
        heard.clear()
        feed.playing(uid(30))
        assertEquals("the same item again changes nothing", emptyList<Set<String>?>(), heard)
        report(20)
        assertEquals("what is no longer played passes", listOf<Set<String>?>(setOf(uid(20))), heard)
    }

    @Test
    fun nothingHeldMeansNothingToBringBack() {
        feed.playing(uid(20))
        report(20)
        heard.clear()
        feed.playing(null)
        assertEquals(emptyList<Set<String>?>(), heard)
    }

    @Test
    fun playingAgainStartsTheSettlingOver() {
        feed.playing(uid(20))
        settle()
        report(20)
        report(20)
        feed.playing(null)
        heard.clear()

        feed.playing(uid(20))
        report(20)
        assertEquals("a resume's first report passes again", 1, heard.size)
    }
}

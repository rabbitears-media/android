package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import enterprises.legitimate.rabbitears.kit.POSITION_POLL_MS
import enterprises.legitimate.rabbitears.kit.PlayerClock
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The clock reads while playing, started and in view, and reads once at each other change. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlayerClockTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val reads = AtomicInteger()
    private var playing by mutableStateOf(false)
    private var refreshOn by mutableIntStateOf(0)
    private var beat by mutableIntStateOf(0)
    private var covered by mutableStateOf(false)
    private lateinit var clock: PlayerClock

    private fun show() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(LocalTabShown provides !covered) {
                clock =
                    rememberPlayerClock(playing, { beat }, refreshOn) {
                        reads.incrementAndGet().toLong()
                    }
                Box {}
            }
        }
        rule.mainClock.advanceTimeBy(1)
    }

    private fun pass(seconds: Int) = rule.mainClock.advanceTimeBy(seconds * 1_000L)

    /** The reads that a change, made on the main thread, brings within a frame. */
    private fun readsFrom(change: () -> Unit): Int {
        val before = reads.get()
        rule.runOnUiThread {
            change()
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeByFrame()
        rule.mainClock.advanceTimeByFrame()
        return reads.get() - before
    }

    /** What a pass of time adds to the reads. */
    private fun readsDuring(seconds: Int): Int {
        val before = reads.get()
        pass(seconds)
        return reads.get() - before
    }

    @Test
    fun aPausedClockReadsOnceAndThenNotAtAll() {
        show()
        assertEquals(0, readsDuring(5))
        // Once to build it and once as it started; time reads none.
        assertEquals(2, reads.get())
    }

    @Test
    fun aPlayingClockReadsEveryPollInterval() {
        playing = true
        show()
        val perSecond = (1_000 / POSITION_POLL_MS).toInt()
        assertEquals(perSecond * 4, readsDuring(4))
    }

    @Test
    fun pausingReadsOnceMoreAndGoesSilent() {
        playing = true
        show()
        pass(1)
        assertEquals(1, readsFrom { playing = false })
        assertEquals(0, readsDuring(5))
    }

    @Test
    fun aChangeNamedInRefreshOnReadsOnceWhilePaused() {
        show()
        pass(1)
        assertEquals(1, readsFrom { refreshOn = 1 })
        assertEquals(0, readsDuring(5))
    }

    @Test
    fun aBeatOfTheOutputReadsOnceWhilePausedAndDoesNotComposeTheScreen() {
        var holder = 0
        rule.mainClock.autoAdvance = false
        rule.setContent {
            holder++
            clock = rememberPlayerClock(playing, { beat }) { reads.incrementAndGet().toLong() }
        }
        rule.mainClock.advanceTimeBy(1)
        val composed = holder
        assertEquals(1, readsFrom { beat++ })
        assertEquals(0, readsDuring(5))
        assertEquals(composed, holder)
    }

    @Test
    fun theClockIsSilentWhileTheAppIsStoppedAndGoesOnWhenItStarts() {
        playing = true
        show()
        rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        pass(1)
        assertEquals(0, readsDuring(5))
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertTrue(readsDuring(2) >= 8)
    }

    @Test
    fun theClockIsSilentWhileAPlayerCoversTheScreen() {
        playing = true
        covered = true
        show()
        pass(1)
        assertEquals(0, readsDuring(5))
        rule.runOnUiThread {
            covered = false
            Snapshot.sendApplyNotifications()
        }
        assertTrue(readsDuring(2) >= 8)
    }

    @Test
    fun aViewReadingTheClockRunsAgainAsItChangesAndNotTheOneHoldingIt() {
        var holder = 0
        var reader = 0
        playing = true
        rule.mainClock.autoAdvance = false
        rule.setContent {
            holder++
            clock = rememberPlayerClock(playing, { beat }) { reads.incrementAndGet().toLong() }
            Reading(clock) { reader++ }
        }
        rule.mainClock.advanceTimeBy(1)
        val (holderBefore, readerBefore) = holder to reader
        pass(2)
        assertEquals(holderBefore, holder)
        assertTrue(reader - readerBefore >= 7)
    }

    @androidx.compose.runtime.Composable
    private fun Reading(clock: PlayerClock, drawn: () -> Unit) {
        drawn()
        Text("${clock.now}")
    }
}

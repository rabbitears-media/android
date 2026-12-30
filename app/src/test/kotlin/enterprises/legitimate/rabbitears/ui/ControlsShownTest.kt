package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The controls hide once playing has gone untouched a while, and a key never rebuilds the screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ControlsShownTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private var playing by mutableStateOf(true)
    private var busy by mutableStateOf(false)
    private var composed = 0
    private lateinit var chrome: ControlsShown

    private fun show(tv: Boolean = false) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            composed++
            chrome = rememberControlsShown(tv, playing, busy)
            Box {}
        }
        rule.mainClock.advanceTimeBy(1)
    }

    private fun onUi(change: () -> Unit) {
        rule.runOnUiThread {
            change()
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeByFrame()
    }

    private fun pass(ms: Long) = rule.mainClock.advanceTimeBy(ms)

    @Test
    fun theControlsHideTwoSecondsAfterTheLastTouchWhilePlaying() {
        show()
        pass(1_900)
        assertTrue(chrome.shown)
        onUi { chrome.poke() }
        pass(1_900)
        assertTrue("a touch starts the wait again", chrome.shown)
        pass(200)
        assertFalse(chrome.shown)
        assertTrue(chrome.idle)
    }

    @Test
    fun aRemoteHasThreeSeconds() {
        show(tv = true)
        pass(2_900)
        assertTrue(chrome.shown)
        pass(200)
        assertFalse(chrome.shown)
    }

    @Test
    fun theyStayWhilePausedOrBusy() {
        playing = false
        show()
        pass(10_000)
        assertTrue(chrome.shown)

        onUi {
            playing = true
            busy = true
        }
        pass(10_000)
        assertTrue(chrome.shown)

        onUi { busy = false }
        pass(2_100)
        assertFalse(chrome.shown)
    }

    @Test
    fun aKeyHeldDownDoesNotComposeTheScreenAgain() {
        show()
        val before = composed
        repeat(40) { onUi { chrome.poke() } }
        assertEquals(before, composed)
    }
}

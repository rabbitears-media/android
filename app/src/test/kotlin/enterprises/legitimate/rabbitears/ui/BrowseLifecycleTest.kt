package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import enterprises.legitimate.rabbitears.api.models.DeviceLinkCreated
import enterprises.legitimate.rabbitears.kit.DeviceLinkModel.State
import enterprises.legitimate.rabbitears.kit.DeviceLinkOffer
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What Browse and the TV link ask for runs only while the screen is started. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BrowseLifecycleTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val scenario
        get() = rule.activityRule.scenario

    private val reconnects = AtomicInteger()
    private var offline by mutableStateOf(true)

    private fun showReconnect() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            ReconnectWhileOffline(offline, PAUSE_MS) { reconnects.incrementAndGet() }
        }
        rule.mainClock.advanceTimeBy(1)
    }

    private fun pass(ms: Long) = rule.mainClock.advanceTimeBy(ms)

    @Test
    fun anOnlineAppAsksNothing() {
        offline = false
        showReconnect()
        pass(PAUSE_MS * 5)
        assertEquals(0, reconnects.get())
    }

    @Test
    fun anOfflineAppAsksAfterEachPauseAndNotAtOnce() {
        showReconnect()
        assertEquals(0, reconnects.get())
        pass(PAUSE_MS * 3)
        assertEquals(3, reconnects.get())
    }

    @Test
    fun comingBackOnlineEndsTheAsking() {
        showReconnect()
        pass(PAUSE_MS)
        rule.runOnUiThread {
            offline = false
            Snapshot.sendApplyNotifications()
        }
        rule.mainClock.advanceTimeByFrame()
        pass(PAUSE_MS * 5)
        assertEquals(1, reconnects.get())
    }

    @Test
    fun aStoppedAppAsksNothingAndAsksOnceAtOnceOnReturning() {
        showReconnect()
        pass(PAUSE_MS)
        assertEquals(1, reconnects.get())
        scenario.moveToState(Lifecycle.State.CREATED)
        pass(PAUSE_MS * 5)
        assertEquals(1, reconnects.get())

        scenario.moveToState(Lifecycle.State.RESUMED)
        pass(1)
        assertEquals(2, reconnects.get())
        pass(PAUSE_MS)
        assertEquals(3, reconnects.get())
    }

    private val started = AtomicInteger()
    private val stopped = AtomicInteger()
    private var enabled by mutableStateOf(true)

    private fun showStartedWhile() {
        rule.setContent {
            StartedWhile(enabled, "key") {
                started.incrementAndGet()
                val stop: () -> Unit = { stopped.incrementAndGet() }
                stop
            }
        }
    }

    @Test
    fun startedWhileStartsOnlyWhenEnabledAndStopsWhenItEnds() {
        enabled = false
        showStartedWhile()
        assertEquals(0, started.get())

        enabled = true
        rule.waitForIdle()
        assertEquals(1, started.get())
        assertEquals(0, stopped.get())

        enabled = false
        rule.waitForIdle()
        assertEquals(1, started.get())
        assertEquals(1, stopped.get())
    }

    @Test
    fun startedWhileStopsWithTheScreenAndStartsAgainWithIt() {
        showStartedWhile()
        assertEquals(1, started.get())

        scenario.moveToState(Lifecycle.State.CREATED)
        assertEquals(1, stopped.get())

        scenario.moveToState(Lifecycle.State.RESUMED)
        assertEquals(2, started.get())
    }

    private fun offer(expiresAt: Instant) =
        DeviceLinkOffer(
            DeviceLinkCreated(
                id = "L1",
                code = "7KQ4-MNP2",
                link = "/link?code=7KQ4-MNP2",
                expiresAt = expiresAt.atOffset(ZoneOffset.UTC),
                pollToken = "tok",
            ),
            "https://media.example.com/api/v2/device-links/L1/qr?token=tok",
        )

    private fun status() =
        rule
            .onNodeWithText("Waiting for approval", substring = true)
            .fetchSemanticsNode()
            .config[SemanticsProperties.Text]
            .joinToString { it.text }

    @Test
    fun theCountdownTicksWhileStartedAndNotWhileStopped() {
        val expiresAt = Instant.EPOCH.plusSeconds(600)
        // A clock that moves a second each time it is read, as real time does between ticks.
        var seconds = 0L
        rule.mainClock.autoAdvance = false
        rule.setContent {
            LinkStatus(
                State.Pending(offer(expiresAt)),
                expiresAt,
                clock = { Instant.EPOCH.plusSeconds(seconds++) },
            )
        }
        rule.mainClock.advanceTimeBy(1)
        val first = status()

        pass(3_000)
        assertNotEquals(first, status())

        scenario.moveToState(Lifecycle.State.CREATED)
        val reads = seconds
        pass(5_000)
        assertEquals("a stopped screen reads no clock", reads, seconds)
    }

    private companion object {
        const val PAUSE_MS = 1_000L
    }
}

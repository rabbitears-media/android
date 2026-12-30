package enterprises.legitimate.rabbitears.kit

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class ReporterTest {
    private val scope = CoroutineScope(Job())
    private val ticks = AtomicInteger()
    @Volatile private var quiet = false

    @After fun cancel() = scope.cancel()

    private fun reporter() = Reporter(scope, 10, { quiet }) { ticks.incrementAndGet() }

    private suspend fun ticksReach(count: Int) =
        withTimeout(5_000) { while (ticks.get() < count) delay(5) }

    @Test
    fun ticksEveryIntervalUntilCancelled() = runBlocking {
        val reporter = reporter()
        reporter.start()
        ticksReach(3)
        reporter.cancel()
        delay(50)
        val stopped = ticks.get()
        delay(100)
        assertEquals(stopped, ticks.get())
    }

    @Test
    fun aQuietStretchEndsTheWakingUntilWoken() = runBlocking {
        val reporter = reporter()
        quiet = true
        reporter.start()
        ticksReach(1)
        delay(150)
        assertEquals("it waits, as it does not tick on", 1, ticks.get())

        quiet = false
        reporter.wake()
        ticksReach(3)
    }

    @Test
    fun aWakeBeforeTheWaitIsNoNews() = runBlocking {
        val reporter = reporter()
        reporter.wake()
        quiet = true
        reporter.start()
        ticksReach(1)
        delay(150)
        assertEquals(1, ticks.get())
    }

    @Test
    fun cancellingAWaitingReporterEndsIt() = runBlocking {
        val reporter = reporter()
        quiet = true
        reporter.start()
        ticksReach(1)
        reporter.cancel()
        quiet = false
        reporter.wake()
        delay(100)
        assertEquals(1, ticks.get())
    }

    @Test
    fun startingAgainReplacesTheRunningLoop() = runBlocking {
        val reporter = reporter()
        reporter.start()
        reporter.start()
        ticksReach(5)
        reporter.cancel()
        delay(50)
        val stopped = ticks.get()
        delay(100)
        assertEquals(stopped, ticks.get())
    }
}

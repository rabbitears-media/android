package enterprises.legitimate.rabbitears.kit

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SuspendRunCatchingTest {
    @Test
    fun aValueIsASuccess() = runBlocking {
        assertEquals(
            7,
            suspendRunCatching {
                    delay(1)
                    7
                }
                .getOrNull(),
        )
    }

    @Test
    fun aFailureIsReturned() = runBlocking {
        val boom = IllegalStateException("boom")
        assertSame(
            boom,
            suspendRunCatching {
                    delay(1)
                    throw boom
                }
                .exceptionOrNull(),
        )
    }

    @Test
    fun aThrownCancellationPassesThrough() = runBlocking {
        try {
            suspendRunCatching { throw CancellationException("left") }
            fail("cancellation was caught")
        } catch (_: CancellationException) {}
    }

    @Test
    fun aCancelledCallerStopsInsteadOfCarryingOn() = runBlocking {
        var carriedOn = false
        val job = launch {
            suspendRunCatching { delay(60_000) }
            carriedOn = true
        }
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(false, carriedOn)
    }
}

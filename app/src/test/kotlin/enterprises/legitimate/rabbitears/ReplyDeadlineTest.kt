package enterprises.legitimate.rabbitears

import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReplyDeadlineTest {
    private val silent = mutableListOf<String>()
    private val deadline = ReplyDeadline<String>(10_000) { silent += it }

    private fun pass(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    @Test
    fun aKeyNotHeardWithinTheTimeoutIsSilentOnceAtIt() {
        deadline.start("a")
        pass(9_999)
        assertEquals(emptyList<String>(), silent)
        pass(1)
        assertEquals(listOf("a"), silent)
        pass(60_000)
        assertEquals(listOf("a"), silent)
    }

    @Test
    fun aKeyHeardInTimeIsNeverSilentAndOthersAreUnaffected() {
        deadline.start("a")
        deadline.start("b")
        pass(5_000)
        deadline.heard("a")
        pass(60_000)
        assertEquals(listOf("b"), silent)
    }

    @Test
    fun startingAgainRestartsTheTimeout() {
        deadline.start("a")
        pass(8_000)
        deadline.start("a")
        pass(8_000)
        assertEquals(emptyList<String>(), silent)
        pass(2_000)
        assertEquals(listOf("a"), silent)
    }
}

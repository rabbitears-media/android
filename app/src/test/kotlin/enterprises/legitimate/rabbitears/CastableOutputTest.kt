package enterprises.legitimate.rabbitears

import android.content.Context
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CastableOutputTest {
    private val output = CastableOutput(ApplicationProvider.getApplicationContext<Context>())

    @After fun tearDown() = output.local.player.release()

    // A paused, prepared player still holds its renderers, wakes each second and loads ahead.
    @Test
    fun idlingTheLocalPlayerEndsItsPreparedStateAndLeavesItLoadableAgain() {
        output.load("http://127.0.0.1:9/movie.mp4", 0, hls = false, bufferGoalMs = 0)
        output.pause()
        assertNotEquals(Player.STATE_IDLE, output.player.playbackState)

        output.idleLocal()

        assertEquals(Player.STATE_IDLE, output.player.playbackState)
        output.load("http://127.0.0.1:9/movie.mp4", 0, hls = false, bufferGoalMs = 0)
        assertNotEquals(Player.STATE_IDLE, output.player.playbackState)
    }
}

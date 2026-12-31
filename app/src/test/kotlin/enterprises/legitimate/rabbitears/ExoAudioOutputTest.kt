package enterprises.legitimate.rabbitears

import android.content.Context
import androidx.media3.common.C
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ExoAudioOutputTest {
    private val output = ExoAudioOutput(ApplicationProvider.getApplicationContext<Context>()) {}

    @Test
    fun aSongOnTheDeviceHoldsNoWifiLock() {
        assertEquals(C.WAKE_MODE_LOCAL, ExoAudioOutput.wakeMode("file:/data/downloads/a.flac"))
    }

    @Test
    fun aStreamHoldsOne() {
        assertEquals(C.WAKE_MODE_NETWORK, ExoAudioOutput.wakeMode("https://home/stream/a.m3u8"))
    }

    @Test
    fun noPlayerIsBuiltUntilOneIsAskedFor() {
        output.pause()
        output.seek(5_000)
        output.stop()
        assertEquals(0, output.positionMs)
        assertNull(output.built())
        assertNotNull(output.player)
        assertNotNull(output.built())
    }
}

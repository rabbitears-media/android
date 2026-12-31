package enterprises.legitimate.rabbitears

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

class ExoAudioOutputTest {
    @Test
    fun aSongOnTheDeviceHoldsNoWifiLock() {
        assertEquals(C.WAKE_MODE_LOCAL, ExoAudioOutput.wakeMode("file:/data/downloads/a.flac"))
    }

    @Test
    fun aStreamHoldsOne() {
        assertEquals(C.WAKE_MODE_NETWORK, ExoAudioOutput.wakeMode("https://home/stream/a.m3u8"))
    }
}

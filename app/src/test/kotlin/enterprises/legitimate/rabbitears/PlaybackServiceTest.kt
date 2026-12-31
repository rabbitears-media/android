package enterprises.legitimate.rabbitears

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PlaybackServiceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun png(width: Int, height: Int): ByteArray =
        ByteArrayOutputStream()
            .also { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
            .toByteArray()

    @Test
    fun aCoverLargerThanTheCapIsDecodedWithinIt() {
        val art = PlaybackService.artLoader(context).decodeBitmap(png(3000, 2000)).get()
        assertTrue("within the cap", maxOf(art.width, art.height) <= PlaybackService.ART_MAX_PX)
        assertTrue("kept in proportion", art.width > art.height)
    }

    @Test
    fun aSmallerCoverIsLeftAlone() {
        val art = PlaybackService.artLoader(context).decodeBitmap(png(300, 200)).get()
        assertEquals(300 to 200, art.width to art.height)
    }
}

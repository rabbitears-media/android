package enterprises.legitimate.rabbitears

import android.content.Context
import android.graphics.Bitmap
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.SessionError
import androidx.test.core.app.ApplicationProvider
import enterprises.legitimate.rabbitears.kit.AutoLibrary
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
            .also {
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                    .compress(Bitmap.CompressFormat.PNG, 100, it)
            }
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

    @Test
    fun aBrowserGetsTheMusicRoot() {
        val root = PlaybackService.root(LibraryParams.Builder().build())
        assertEquals(LibraryResult.RESULT_SUCCESS, root.resultCode)
        assertEquals(AutoLibrary.ROOT, root.value?.mediaId)
    }

    @Test
    fun aResumptionRequestIsRefusedForWantOfAPlayableItem() {
        val root = PlaybackService.root(LibraryParams.Builder().setRecent(true).build())
        assertEquals(SessionError.ERROR_NOT_SUPPORTED, root.resultCode)
        assertEquals(null, root.value)
    }

    @Test
    fun aFolderThatReadsNothingIsEmptyAndOneThatCouldNotBeReadIsAnError() {
        val none = PlaybackService.children(Result.success(emptyList()), 0, 10, null)
        assertEquals(LibraryResult.RESULT_SUCCESS, none.resultCode)
        assertEquals(emptyList<Any>(), none.value)

        val failed =
            PlaybackService.children(Result.failure(IllegalStateException("damaged")), 0, 10, null)
        assertEquals(SessionError.ERROR_UNKNOWN, failed.resultCode)
        assertEquals("Something went wrong.", failed.sessionError?.message)
        assertEquals(null, failed.value)
    }

    @Test
    fun aFolderIsAnsweredOnePageAtATime() {
        val nodes = (1..5).map { AutoLibrary.Node("album:$it", "Album $it") }
        val page = PlaybackService.children(Result.success(nodes), 1, 2, null)
        assertEquals(listOf("album:3", "album:4"), page.value?.map { it.mediaId })
    }
}

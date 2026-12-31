package enterprises.legitimate.rabbitears.kit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtworkSizeTest {
    @Test
    fun aSlotIsBucketedUpToAPowerOfTwoWithAFloor() {
        assertEquals(0, ArtworkSize.bucket(0))
        assertEquals(0, ArtworkSize.bucket(-5))
        assertEquals(64, ArtworkSize.bucket(1))
        assertEquals(64, ArtworkSize.bucket(64))
        assertEquals(128, ArtworkSize.bucket(65))
        assertEquals(512, ArtworkSize.bucket(437))
        assertEquals(2048, ArtworkSize.bucket(1080))
    }

    @Test
    fun anImageIsHalvedWhileItsLongSideStillFillsTheBucket() {
        // A w1280 backdrop in a 437 x 246 px tile (bucket 512): 640 fills it, 320 does not.
        assertEquals(2, ArtworkSize.sampleSize(1280, 720, 512))
        // A w500 poster in a 48 dp row at 2.6x (bucket 128): 187 tall fills it, 93 does not.
        assertEquals(4, ArtworkSize.sampleSize(500, 750, 128))
        // The long side counts, not the width: a tall folder cover.
        assertEquals(8, ArtworkSize.sampleSize(1200, 1400, 128))
        assertEquals(1, ArtworkSize.sampleSize(500, 750, 1024))
        assertEquals(1, ArtworkSize.sampleSize(-1, -1, 128))
    }

    @Test
    fun noBucketMeansFullSize() {
        assertEquals(1, ArtworkSize.sampleSize(4000, 3000, 0))
    }

    @Test
    fun aPhotoIsScaledDownToTheLongSideAndNeverUp() {
        assertEquals(1600 to 1200, ArtworkSize.fit(4000, 3000, 1600))
        assertEquals(1200 to 1600, ArtworkSize.fit(3000, 4000, 1600))
        assertEquals(1600 to 1, ArtworkSize.fit(100_000, 10, 1600))
        assertNull(ArtworkSize.fit(1600, 900, 1600))
        assertNull(ArtworkSize.fit(800, 600, 1600))
    }

    @Test
    fun theMemoryCacheIsAQuarterOfTheHeapWithinBounds() {
        assertEquals(32 shl 20, ArtworkSize.cacheBytes(16L shl 20))
        assertEquals(64 shl 20, ArtworkSize.cacheBytes(256L shl 20))
        assertEquals(96 shl 20, ArtworkSize.cacheBytes(4096L shl 20))
    }
}

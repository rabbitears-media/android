package enterprises.legitimate.rabbitears.kit

/** The pixel sizes artwork and uploaded photos are decoded and scaled to. */
object ArtworkSize {
    private const val MIN_BUCKET = 64
    private const val MIN_CACHE = 32 shl 20
    private const val MAX_CACHE = 96 shl 20

    /**
     * The long side a slot [pixels] across is decoded to: a power of two, so slots of nearly one
     * size share a decode. Zero for a slot not yet measured.
     */
    fun bucket(pixels: Int): Int =
        if (pixels <= 0) 0 else maxOf(MIN_BUCKET, Integer.highestOneBit(pixels - 1) shl 1)

    /**
     * The power-of-two `inSampleSize` that leaves the long side of a [width] by [height] image at
     * [bucket] or more; 1 for no bucket.
     */
    fun sampleSize(width: Int, height: Int, bucket: Int): Int {
        var sample = 1
        while (bucket > 0 && maxOf(width, height) / (sample * 2) >= bucket) sample *= 2
        return sample
    }

    /**
     * The size a [width] by [height] image scales to with its long side at [side]; null if it fits.
     */
    fun fit(width: Int, height: Int, side: Int): Pair<Int, Int>? {
        val long = maxOf(width, height)
        if (long <= side) return null
        val scale = side.toFloat() / long
        return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
    }

    /** Decoded bitmaps live in native memory, so the heap limit only sizes the cache loosely. */
    fun cacheBytes(maxHeap: Long): Int =
        (maxHeap / 4).coerceIn(MIN_CACHE.toLong(), MAX_CACHE.toLong()).toInt()
}

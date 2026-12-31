package enterprises.legitimate.rabbitears.kit

/** The pixels of an image, row by row, as ARGB ints. */
class Pixels(val width: Int, val height: Int, val argb: IntArray) {
    init {
        require(argb.size == width * height) { "$width x $height needs ${width * height} pixels" }
    }
}

/** What an EXIF orientation tag (1 to 8) says a photo needs to be shown upright. */
object ImageOrientation {
    /** [source] turned upright by [orientation]; one the tag does not define leaves it as is. */
    fun upright(source: Pixels, orientation: Int): Pixels {
        val w = source.width
        val h = source.height
        if (orientation !in 2..8) return source
        val turned = orientation >= 5
        val out = IntArray(source.argb.size)
        for (y in 0 until h) {
            for (x in 0 until w) {
                out[
                    when (orientation) {
                        2 -> y * w + w - 1 - x
                        3 -> (h - 1 - y) * w + w - 1 - x
                        4 -> (h - 1 - y) * w + x
                        5 -> x * h + y
                        6 -> x * h + h - 1 - y
                        7 -> (w - 1 - x) * h + h - 1 - y
                        else -> (w - 1 - x) * h + y
                    }] = source.argb[y * w + x]
            }
        }
        return Pixels(if (turned) h else w, if (turned) w else h, out)
    }
}

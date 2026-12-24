package enterprises.legitimate.rabbitears.kit

/**
 * How much of a title or container is watched, as its mark draws it: 0 unwatched, 5 to 95 by fives
 * partly, 100 watched. The server's watchstate.TitleStep and ContainerStep are the same rule.
 */
@JvmInline
value class WatchStep(val percent: Int) {
    val watched: Boolean
        get() = percent == 100

    /** What its mark says to a screen reader. */
    val label: String
        get() = if (percent == 0) "Unwatched" else "$percent% watched"

    companion object {
        val UNWATCHED = WatchStep(0)
        val WATCHED = WatchStep(100)

        /**
         * A movie's, episode's or video's step: watched once watched, a rewatch included; unwatched
         * with no resume position; else the position's share of [durationMs], which counts as 5
         * when unknown (null or 0).
         */
        fun title(watched: Boolean, positionMs: Long, durationMs: Long?): WatchStep =
            when {
                watched -> WATCHED
                positionMs <= 0 -> UNWATCHED
                durationMs == null || durationMs <= 0 -> WatchStep(5)
                else -> partly(positionMs, durationMs)
            }

        /**
         * The step of a container of [total] titles the profile may see, [watched] of them watched
         * and [started] whether any unwatched one has a resume position: watched when empty or all
         * are watched, unwatched when none is watched or started, else the watched share.
         */
        fun container(total: Int, watched: Int, started: Boolean): WatchStep =
            when {
                total <= 0 || watched >= total -> WATCHED
                watched <= 0 && !started -> UNWATCHED
                else -> partly(watched.coerceAtLeast(0).toLong(), total.toLong())
            }

        /** [n]'s share of [of] as a percent rounded up to a multiple of 5, held to 5..95. */
        private fun partly(n: Long, of: Long) =
            WatchStep(((n * 20 + of - 1) / of * 5).coerceIn(5, 95).toInt())
    }
}

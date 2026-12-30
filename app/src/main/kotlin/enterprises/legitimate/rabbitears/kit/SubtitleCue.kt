package enterprises.legitimate.rabbitears.kit

/** One timed subtitle from a WebVTT or SRT sidecar, drawn by the player. */
data class SubtitleCue(val startMs: Long, val endMs: Long, val text: String) {
    companion object {
        private val tag = Regex("<[^>]+>")

        /** Reads WebVTT or SRT; markup tags and cue settings are dropped. */
        fun parse(text: String): List<SubtitleCue> =
            text.replace("\r\n", "\n").split("\n\n").mapNotNull { block ->
                val lines = block.split("\n")
                val timing = lines.indexOfFirst { "-->" in it }
                if (timing < 0) return@mapNotNull null
                val times = lines[timing].split("-->")
                val start = millis(times[0]) ?: return@mapNotNull null
                val end = millis(times[1].trim().substringBefore(' ')) ?: return@mapNotNull null
                val body = lines.drop(timing + 1).joinToString("\n").replace(tag, "").trim()
                if (body.isEmpty()) null else SubtitleCue(start, end, body)
            }

        /** `hh:mm:ss.mmm` or `mm:ss.mmm`, with a comma or a dot before the milliseconds. */
        fun millis(text: String): Long? {
            val parts = text.trim().replace(',', '.').split(':').map { it.toDoubleOrNull() }
            if (parts.size !in 2..3 || parts.any { it == null }) return null
            return Math.round(parts.fold(0.0) { total, part -> total * 60 + part!! } * 1000)
        }
    }
}

/** The cues of one track, found by time in O(log n). */
class CueTrack(cues: List<SubtitleCue> = emptyList()) {
    private val cues = cues.sortedBy { it.startMs }

    // reach[i] is the latest end among cues[0..i], so the first cue showing at a time is the first
    // whose reach passes it.
    private val reach =
        LongArray(this.cues.size).also {
            var latest = Long.MIN_VALUE
            this.cues.forEachIndexed { i, cue ->
                latest = maxOf(latest, cue.endMs)
                it[i] = latest
            }
        }

    /** The text of the first cue showing at [ms]. */
    fun at(ms: Long): String? {
        var low = 0
        var high = reach.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (reach[mid] > ms) high = mid else low = mid + 1
        }
        return cues.getOrNull(low)?.takeIf { it.startMs <= ms }?.text
    }
}

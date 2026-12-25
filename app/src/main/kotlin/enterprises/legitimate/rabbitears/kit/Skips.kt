package enterprises.legitimate.rabbitears.kit

import androidx.sqlite.SQLiteConnection
import enterprises.legitimate.rabbitears.api.models.Account
import enterprises.legitimate.rabbitears.api.models.Me
import enterprises.legitimate.rabbitears.api.models.MediaSegment
import enterprises.legitimate.rabbitears.api.models.SkipMode

/**
 * Skip Intro and Skip Credits for one playback, by the profile's introSkip and creditsSkip, as
 * MediaSegment's description has every player do it. Auto skips each segment at most once, when
 * play starts in it or reaches it; one the viewer seeks into is theirs, and shows its Skip control
 * instead, as one does in a Watch together, where one member's auto must not move everyone unasked.
 */
class Skips(
    segments: List<MediaSegment>,
    private val mode: (MediaSegment.Kind) -> SkipMode,
    private val together: () -> Boolean,
) {
    private val segments = segments.filter { it.kind in LABELS }
    private val done = mutableSetOf<String>()

    /** The segment whose Skip control shows, or the one to skip now; neither outside one. */
    data class At(val show: MediaSegment? = null, val skip: MediaSegment? = null)

    /** A profile's setting for [kind]'s segments, as settings show it. */
    data class Setting(val kind: MediaSegment.Kind, val title: String, val detail: String)

    /** The viewer moved the playhead to [ms]. */
    fun seeked(ms: Long) {
        segmentAt(segments, ms)?.let { done += it.id }
    }

    /** At [ms] as it plays, in a file [durationMs] long, 0 when not yet known. */
    fun at(ms: Long, durationMs: Long): At {
        val segment = segmentAt(segments, ms, durationMs) ?: return At()
        when (mode(segment.kind)) {
            SkipMode.off -> return At()
            SkipMode.auto -> if (done.add(segment.id) && !together()) return At(skip = segment)
            else -> {}
        }
        return At(show = segment)
    }

    companion object {
        /**
         * Credits ending this near the file's end end playback when skipped, so Up next follows.
         */
        const val CREDITS_END_MS = 5_000L

        /**
         * How far short of the file's end such a skip lands in a Watch together: a seek to the very
         * end ends this player before the others hear of it, where this way each reaches its end
         * itself.
         */
        const val TOGETHER_END_MS = 1_000L

        private val LABELS =
            mapOf(
                MediaSegment.Kind.intro to "Skip Intro",
                MediaSegment.Kind.credits to "Skip Credits",
            )

        /**
         * The segment at [ms]: at or past its start and before its end, or the file's when that
         * comes first; a [durationMs] of 0 is not known, and ends none.
         */
        fun segmentAt(segments: List<MediaSegment>, ms: Long, durationMs: Long = 0): MediaSegment? =
            segments.firstOrNull {
                val end = if (durationMs > 0) minOf(it.endMs, durationMs) else it.endMs
                ms >= it.startMs && ms < end
            }

        /** The profile's mode for [kind]; button for a profile that never chose, or a new mode. */
        fun mode(profile: Account?, kind: MediaSegment.Kind): SkipMode {
            val chosen =
                if (kind == MediaSegment.Kind.intro) profile?.introSkip else profile?.creditsSkip
            return chosen?.takeIf { it != SkipMode.unknown_default_open_api } ?: SkipMode.button
        }

        /**
         * Where skipping [segment] seeks: its end, or the file's end for credits that end within
         * [CREDITS_END_MS] of it, [TOGETHER_END_MS] short of it in a Watch together.
         */
        fun skipTo(segment: MediaSegment, durationMs: Long, together: Boolean): Long =
            if (
                segment.kind == MediaSegment.Kind.credits &&
                    durationMs > 0 &&
                    durationMs - segment.endMs <= CREDITS_END_MS
            )
                durationMs - if (together) TOGETHER_END_MS else 0
            else segment.endMs

        fun label(segment: MediaSegment): String = LABELS.getValue(segment.kind)

        private val SETTINGS =
            listOf(
                Setting(
                    MediaSegment.Kind.intro,
                    "Intros",
                    "What the player does in a title’s intro, once the server has found it.",
                ),
                Setting(
                    MediaSegment.Kind.credits,
                    "Credits",
                    "What the player does in the credits; skipping credits that run to the end " +
                        "goes on to what’s up next.",
                ),
            )

        /** The intro and credits settings: none unless the server's skipSegments setting is on. */
        fun settings(me: Me?): List<Setting> =
            if (me?.skipSegments == true) SETTINGS else emptyList()

        /** The modes a profile picks from, in the order settings list them. */
        val MODES = listOf(SkipMode.button, SkipMode.auto, SkipMode.off)

        /** [mode]'s name in settings, for [kind]: Show Skip Intro, Skip automatically or Off. */
        fun modeName(kind: MediaSegment.Kind, mode: SkipMode): String =
            when (mode) {
                SkipMode.auto -> "Skip automatically"
                SkipMode.off -> "Off"
                else -> "Show " + LABELS.getValue(kind)
            }

        /**
         * The media file the household last downloaded of [itemId]'s [editionId], any edition's
         * when null: what a copy on the device plays, which its stream does not name.
         */
        internal fun downloaded(itemId: ByteArray, editionId: ByteArray?, db: SQLiteConnection) =
            db.rows(
                    "SELECT media_file_id FROM download WHERE item_id = ?1 " +
                        "AND (?2 IS NULL OR edition_id = ?2) AND media_file_id IS NOT NULL " +
                        "ORDER BY modified_at DESC LIMIT 1",
                    itemId,
                    editionId,
                ) {
                    it.getBlob(0)
                }
                .firstOrNull()

        /** The segments of the media file [fileId] the replica holds, by start. */
        internal fun read(fileId: ByteArray, db: SQLiteConnection): List<MediaSegment> =
            db.rows(
                "SELECT id, kind, start_ms, end_ms, source FROM media_segment " +
                    "WHERE media_file_id = ? ORDER BY start_ms",
                fileId,
            ) {
                MediaSegment(
                    Uid.text(it.getBlob(0)),
                    MediaSegment.Kind.entries.firstOrNull { k -> k.value == it.getText(1) }
                        ?: MediaSegment.Kind.unknown_default_open_api,
                    it.getLong(2),
                    it.getLong(3),
                    MediaSegment.Source.entries.firstOrNull { s -> s.value == it.getText(4) }
                        ?: MediaSegment.Source.unknown_default_open_api,
                )
            }
    }
}

package enterprises.legitimate.rabbitears.kit

import enterprises.legitimate.rabbitears.api.models.YouTubeVideo
import java.time.LocalDate
import java.time.OffsetDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChannelTargetTest {
    private val t = OffsetDateTime.parse("2026-01-01T00:00:00Z")

    private fun video(
        id: String,
        published: String?,
        positionMs: Long = 0,
        watched: Boolean = false,
        addedDays: Long = 0,
    ) =
        YouTubeVideo(
            id = id,
            libraryId = "library",
            channelId = "channel",
            channelTitle = "Workbench Weekly",
            title = "Video $id",
            watched = watched,
            positionMs = positionMs,
            addedAt = t.plusDays(addedDays),
            publishedOn = published?.let(LocalDate::parse),
        )

    @Test
    fun withNothingInProgressPlaysTheNewestByPublishDateInAnyListOrder() {
        val videos =
            listOf(
                video("old", "2024-01-01"),
                video("new", "2026-03-01"),
                video("undated", null, addedDays = 9),
                video("mid", "2025-06-01"),
            )
        assertEquals("new", channelTarget(videos)?.id)
        assertEquals("new", channelTarget(videos.reversed())?.id)
        assertEquals("new", channelTarget(videos.sortedBy { it.title })?.id)
    }

    @Test
    fun resumesTheNewestInProgressUnwatchedVideo() {
        val videos =
            listOf(
                video("old", "2024-01-01", positionMs = 5_000),
                video("new", "2026-03-01"),
                video("mid", "2025-06-01", positionMs = 9_000),
                video("done", "2026-02-01", positionMs = 7_000, watched = true),
            )
        assertEquals("mid", channelTarget(videos)?.id)
        assertEquals("mid", channelTarget(videos.reversed())?.id)
    }

    @Test
    fun sameDayVideosGoByTheLaterAdded() {
        val videos =
            listOf(video("first", "2026-03-01"), video("second", "2026-03-01", addedDays = 1))
        assertEquals("second", channelTarget(videos)?.id)
        assertEquals("second", channelTarget(videos.reversed())?.id)
    }

    @Test
    fun undatedVideosComeAfterDatedOnes() {
        val videos = listOf(video("undated", null, addedDays = 9), video("dated", "2020-01-01"))
        assertEquals("dated", channelTarget(videos)?.id)
    }

    @Test
    fun anEmptyChannelHasNoTarget() {
        assertNull(channelTarget(emptyList()))
    }
}

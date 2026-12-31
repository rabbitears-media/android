package enterprises.legitimate.rabbitears.ui

import enterprises.legitimate.rabbitears.api.models.Verdict
import org.junit.Assert.assertEquals
import org.junit.Test

class VerdictLineTest {
    @Test
    fun aVerdictFollowsTheLineAndIsFollowedByAfter() {
        assertEquals(
            "1080p H.264 · Direct play on this device",
            verdictLine("1080p H.264", Verdict.direct_play, " on this device").text,
        )
    }

    @Test
    fun noVerdictOrOneThisBuildLacksAddsNothing() {
        assertEquals("1080p H.264", verdictLine("1080p H.264", null, " on this device").text)
        assertEquals(
            "1080p H.264",
            verdictLine("1080p H.264", Verdict.unknown_default_open_api, " on this device").text,
        )
    }
}

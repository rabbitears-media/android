package enterprises.legitimate.rabbitears.ui

import enterprises.legitimate.rabbitears.api.infrastructure.Serializer
import enterprises.legitimate.rabbitears.api.models.Item
import enterprises.legitimate.rabbitears.api.models.PlaylistEntryKind
import enterprises.legitimate.rabbitears.api.models.PlaylistPlayOrderItem
import enterprises.legitimate.rabbitears.kit.Catalog
import enterprises.legitimate.rabbitears.kit.Json
import enterprises.legitimate.rabbitears.kit.PlaylistRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerNextTest {
    private val catalog =
        Catalog(
            listOf(
                    Json.item("10", "show"),
                    Json.item("11", "season", parent = 10, season = 1),
                    Json.item("101", "episode", parent = 11, season = 1, episode = 1),
                    Json.item("102", "episode", parent = 11, season = 1, episode = 2),
                )
                .map {
                    Serializer.kotlinxSerializationJson.decodeFromString(Item.serializer(), it)
                },
        )

    private val run =
        PlaylistRun(
            "playlist",
            listOf("201", "202").map { PlaylistPlayOrderItem(it, it, PlaylistEntryKind.episode) },
        )

    @Test
    fun nextIsThePlaylistsNextRowElseTheShowsNextEpisode() {
        assertEquals("102" to null, catalog.nextFor(Route.Player("101")))
        val second = run.copy(index = 1)
        assertEquals("202" to second, catalog.nextFor(Route.Player("201", run = run)))
        assertNull(
            "a playlist's last row ends it",
            catalog.nextFor(Route.Player("202", run = second)),
        )
    }

    @Test
    fun whatPlaysAloneHasNothingNext() {
        assertNull(catalog.nextFor(Route.Player("101", alone = true)))
    }
}

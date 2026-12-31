package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import enterprises.legitimate.rabbitears.api.models.ArtworkKind
import enterprises.legitimate.rabbitears.kit.ArtChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChoiceGridTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val choices =
        (1..300).flatMap {
            listOf(
                ArtChoice("$it", ArtworkKind.poster, "Title $it, poster", "/p/$it.jpg"),
                ArtChoice("$it", ArtworkKind.backdrop, "Title $it, backdrop", "/b/$it.jpg"),
            )
        }

    @Test
    fun aLongPlaylistComposesOnlyTheChoicesInView() {
        rule.setContent { ChoiceGrid(choices, true) {} }
        val composed =
            rule.onAllNodes(hasContentDescription("Title", substring = true)).fetchSemanticsNodes()
        assertTrue("composed ${composed.size}", composed.isNotEmpty() && composed.size < 60)
    }

    @Test
    fun aVisibleChoiceIsPickedOnTap() {
        var picked: ArtChoice? = null
        rule.setContent { ChoiceGrid(choices, true) { picked = it } }
        rule.onNodeWithContentDescription("Title 1, backdrop").performClick()
        assertEquals("1" to ArtworkKind.backdrop, picked?.let { it.itemId to it.kind })
    }
}

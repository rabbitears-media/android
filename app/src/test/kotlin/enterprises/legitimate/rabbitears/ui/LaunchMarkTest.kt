package enterprises.legitimate.rabbitears.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import enterprises.legitimate.rabbitears.ui.theme.Palette
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LaunchMarkTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private fun pixel(x: Float, y: Float): Int {
        val bitmap = rule.onNodeWithTag("mark").captureToImage().asAndroidBitmap()
        return bitmap.getPixel((bitmap.width * x).toInt(), (bitmap.height * y).toInt())
    }

    // A done mark is a solid accent disc with the tick over it in the ground's ink, as on web.
    @Test
    fun aDoneMarkIsASolidDiscWithTheTickOverIt() {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            Box(Modifier.testTag("mark")) {
                LaunchMark(spinning = false, done = true, diameter = 96.dp)
            }
        }
        rule.mainClock.advanceTimeBy(2000)
        rule.waitForIdle()
        assertEquals(Palette.accent.toArgb(), pixel(0.5f, 0.2f))
        assertEquals(Palette.onAccent.toArgb(), pixel(14f / 24f, 12f / 24f))
    }
}

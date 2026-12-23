package enterprises.legitimate.rabbitears.ui

import android.content.Context
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorNode
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.res.vectorResource
import androidx.test.core.app.ApplicationProvider
import enterprises.legitimate.rabbitears.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LucideIconsTest {
    @Test
    fun everyLucideDrawableLoadsAsATintableStroke() {
        val res = ApplicationProvider.getApplicationContext<Context>().resources
        val icons = R.drawable::class.java.fields.filter { it.name.startsWith("ic_lucide_") }
        assertTrue(icons.isNotEmpty())
        for (icon in icons) {
            val vector = ImageVector.vectorResource(null, res, icon.getInt(null))
            assertEquals(icon.name, 24f, vector.viewportWidth)
            val paths = vector.root.paths()
            assertTrue(icon.name, paths.isNotEmpty())
            for (path in paths) {
                assertTrue(icon.name, path.pathData.isNotEmpty())
                assertTrue(icon.name, path.stroke != null)
                assertEquals(icon.name, 2f, path.strokeLineWidth)
                if (!icon.name.contains("_filled")) assertNull(icon.name, path.fill)
            }
            if (icon.name.contains("_filled")) assertTrue(icon.name, paths.any { it.fill != null })
        }
    }

    @Test
    fun aMirroredIconFlipsLeftToRightAboutTheMiddle() {
        val res = ApplicationProvider.getApplicationContext<Context>().resources
        val vector = ImageVector.vectorResource(null, res, R.drawable.ic_lucide_contrast_filled_mirrored)
        val group = vector.root.filterIsInstance<VectorGroup>().single()
        assertEquals(12f, group.pivotX)
        assertEquals(-1f, group.scaleX)
        assertEquals(1f, group.scaleY)
        assertEquals(2, group.paths().size)
    }

    private fun VectorGroup.paths(): List<VectorPath> =
        flatMap { node: VectorNode ->
            when (node) {
                is VectorGroup -> node.paths()
                is VectorPath -> listOf(node)
            }
        }
}

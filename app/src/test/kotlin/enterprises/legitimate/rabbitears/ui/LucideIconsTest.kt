package enterprises.legitimate.rabbitears.ui

import android.content.Context
import androidx.compose.ui.graphics.vector.ImageVector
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
            val nodes = vector.root.toList()
            val paths = nodes.filterIsInstance<VectorPath>()
            assertEquals(icon.name, nodes.size, paths.size)
            for (path in paths) {
                assertTrue(icon.name, path.pathData.isNotEmpty())
                assertTrue(icon.name, path.stroke != null)
                assertNull(icon.name, path.fill)
                assertEquals(icon.name, 2f, path.strokeLineWidth)
            }
        }
    }
}

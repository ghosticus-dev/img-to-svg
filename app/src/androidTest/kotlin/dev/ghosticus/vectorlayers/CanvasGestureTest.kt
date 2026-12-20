package dev.ghosticus.vectorlayers

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.ghosticus.vectorlayers.core.Converter
import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.Preset
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.core.project.ProjectStore
import dev.ghosticus.vectorlayers.core.project.SourceImage
import dev.ghosticus.vectorlayers.data.PathCache
import dev.ghosticus.vectorlayers.ui.AppTheme
import dev.ghosticus.vectorlayers.ui.VectorCanvas
import dev.ghosticus.vectorlayers.ui.ViewMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

/** Multi-touch gestures on the review canvas, which adb input cannot produce. */
@RunWith(AndroidJUnit4::class)
class CanvasGestureTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    private val root = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "gesture-test")

    @After fun cleanUp() { root.deleteRecursively() }

    private fun project(): Project {
        val bitmap = Bitmap.createBitmap(120, 90, Bitmap.Config.ARGB_8888)
        for (y in 0 until 90) for (x in 0 until 120) {
            val inside = (x - 60) * (x - 60) + (y - 45) * (y - 45) < 35 * 35
            bitmap.setPixel(x, y, if (inside) (if (x < 60) Color.rgb(200, 40, 40) else Color.rgb(30, 30, 30)) else Color.TRANSPARENT)
        }
        val bytes = ByteArrayOutputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() }
        val raster = AndroidRasterDecoder.decode(bytes)
        val snapshot = Converter().convert(raster, Preset.BALANCED.settings().copy(layerMode = LayerMode.STACKED)).original
        val source = SourceImage("source.png", "gesture.png", "image/png", 120, 90, bytes.size.toLong(), ProjectStore.sha256(bytes), true)
        root.deleteRecursively()
        return ProjectStore(root.toPath()).create("Gesture test", source, bytes, snapshot)
    }

    private fun zoomPercent(): Int {
        val label = rule.onAllNodes(androidx.compose.ui.test.hasText("%", substring = true)).fetchSemanticsNodes()
            .single().config[androidx.compose.ui.semantics.SemanticsProperties.Text].single().text
        return label.removeSuffix("%").toInt()
    }

    private fun canvas(): SemanticsNodeInteraction = rule.onNodeWithContentDescription("Vector view of Gesture test")

    @Test fun pinchPanFitAndResize() {
        val project = project()
        var height by mutableStateOf(480)
        rule.runOnUiThread {
            rule.activity.setContent {
                AppTheme {
                    Box(Modifier.fillMaxWidth().height(height.dp)) {
                        VectorCanvas(project, null, PathCache(), ViewMode.VECTOR, null, 0.5f, {})
                    }
                }
            }
        }
        rule.waitForIdle()
        assertEquals(100, zoomPercent())

        // Resizing while fitted keeps the drawing fitted (the compare slider and rotation do this).
        height = 360
        rule.waitForIdle()
        assertEquals(100, zoomPercent())

        canvas().performTouchInput {
            pinch(center - Offset(40f, 0f), center - Offset(200f, 0f), center + Offset(40f, 0f), center + Offset(200f, 0f))
        }
        rule.waitForIdle()
        val zoomed = zoomPercent()
        assertTrue("pinch out should zoom in, got $zoomed%", zoomed > 200)

        canvas().performTouchInput { swipe(center, center + Offset(150f, 80f), 300) }
        rule.waitForIdle()
        assertEquals("panning keeps the zoom", zoomed, zoomPercent())

        // A user-chosen zoom survives a resize instead of snapping back.
        height = 440
        rule.waitForIdle()
        assertEquals(zoomed, zoomPercent())

        rule.onNodeWithContentDescription("Fit to view").performClick()
        rule.waitForIdle()
        assertEquals(100, zoomPercent())

        canvas().performTouchInput { pinch(center - Offset(200f, 0f), center - Offset(30f, 0f), center + Offset(200f, 0f), center + Offset(30f, 0f)) }
        rule.waitForIdle()
        assertTrue("pinch in zooms out but never below half the fit", zoomPercent() in 50..99)

        rule.onNodeWithContentDescription("Fit to view").performClick()
        canvas().performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        assertEquals(300, zoomPercent())
        canvas().performTouchInput { doubleClick(center) }
        rule.waitForIdle()
        assertEquals(100, zoomPercent())
    }
}

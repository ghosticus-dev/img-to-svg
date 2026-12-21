package dev.ghosticus.vectorlayers.desktop

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runComposeUiTest
import dev.ghosticus.vectorlayers.desktop.platform.DesktopEnvironment
import dev.ghosticus.vectorlayers.desktop.ui.App
import dev.ghosticus.vectorlayers.desktop.ui.AppTheme
import dev.ghosticus.vectorlayers.desktop.ui.handleKey
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The real window content, rendered offscreen and driven with clicks, keys and the mouse wheel. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class UiTest {
    private val dirs = mutableListOf<Path>()
    private fun tempDir(): Path = Files.createTempDirectory("img2svg-ui").also { dirs.add(it) }

    @AfterTest fun cleanup() {
        for (d in dirs) Files.walk(d).use { it.sorted(Comparator.reverseOrder()).toList() }.forEach { Files.deleteIfExists(it) }
    }

    /** A key press as the window delivers it. */
    private fun key(key: Key) = KeyEvent(key = key, type = KeyEventType.KeyDown)

    @Test fun importConvertAndEditThroughTheInterface() = runComposeUiTest {
        val files = tempDir()
        val image = files.resolve("badge.png").also { p -> javaClass.getResourceAsStream("/fixtures/badge.png")!!.use { Files.copy(it, p) } }
        val dialogs = FakeDialogs(files).apply { this.image = image }
        val state = AppState(DesktopEnvironment(tempDir()), dialogs, saveDelayMs = 10)
        setContent { AppTheme(dark = false) { App(state) } }
        state.refreshLibrary()
        waitUntil(timeoutMillis = 10_000L) { state.library != null }

        // Empty library: the drop target and import actions for new users.
        onNodeWithText("Drop a PNG, JPEG or WebP image here").assertIsDisplayed()
        onNodeWithText("Choose image…").performClick()
        waitUntil(timeoutMillis = 15_000L) { state.staged != null }
        onNodeWithText("Conversion settings").assertIsDisplayed()
        onAllNodesWithText("120 × 90 px")[0].assertIsDisplayed()   // image panel (and status bar)

        // Choose a preset and convert with the button.
        onNodeWithText("Detailed").performClick()
        waitUntil(timeoutMillis = 5_000L) { state.options.preset.name == "DETAILED" }
        onNodeWithText("Convert").performClick()
        waitUntil(timeoutMillis = 30_000L) { state.project != null }
        waitForIdle()

        // The layers panel shows the base silhouette, labeled and pinned at the bottom.
        onNodeWithText("BACKING").assertIsDisplayed()
        assertTrue(onAllNodesWithText("BASE").fetchSemanticsNodes().isNotEmpty())
        onNodeWithText("All changes saved").assertIsDisplayed()

        // Hide the top visible layer from its eye button, then undo it from the toolbar.
        val top = state.project!!.state.layers.last { it.visible && !it.isBacking }
        onNodeWithContentDescription("Hide ${top.name}").performClick()
        waitUntil(timeoutMillis = 5_000L) { state.project!!.state.layer(top.id)?.visible == false }
        waitForIdle()
        assertTrue(state.canUndo)
        onNodeWithContentDescription("Undo").performClick()
        waitUntil(timeoutMillis = 5_000L) { state.project!!.state.layer(top.id)?.visible == true }

        // Keyboard: view modes and layer visibility.
        assertTrue(handleKey(state, key(Key.Two)))
        assertEquals(ViewMode.ORIGINAL, state.viewMode)
        assertTrue(handleKey(state, key(Key.Four)))
        assertEquals(ViewMode.LAYER, state.viewMode)
        state.selectedLayerId = top.id
        assertTrue(handleKey(state, key(Key.H)))
        assertFalse(state.project!!.state.layer(top.id)!!.visible)
        assertTrue(handleKey(state, key(Key.H)))

        // Mouse wheel zooms the canvas around the pointer; fit restores it.
        waitForIdle()
        val fitted = state.canvas.percent
        onNodeWithContentDescription("Layer view of", substring = true).performMouseInput { moveTo(center); scroll(-3f) }
        waitForIdle()
        assertNotEquals(fitted, state.canvas.percent)
        assertFalse(state.canvas.fitted)
        val beforePan = state.canvas.ox
        onNodeWithContentDescription("Layer view of", substring = true).performMouseInput {
            moveTo(center)
            press()
            moveTo(center.copy(x = center.x + 30f))
            release()
        }
        waitForIdle()
        assertNotEquals(beforePan, state.canvas.ox)
        onNodeWithContentDescription("Fit to view").performClick()
        waitForIdle()
        assertEquals(fitted, state.canvas.percent)

        // Export from the toolbar writes through the (fake) save dialog.
        onNodeWithText("Export…").performClick()
        waitUntil(timeoutMillis = 10_000L) { Files.exists(files.resolve("badge.svg")) }
        kotlinx.coroutines.runBlocking { state.shutdown() }
    }
}

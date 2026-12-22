package dev.ghosticus.vectorlayers.desktop

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.test.*
import dev.ghosticus.vectorlayers.core.PixelRect
import dev.ghosticus.vectorlayers.core.Vec
import dev.ghosticus.vectorlayers.core.edit.AnchorMode
import dev.ghosticus.vectorlayers.core.edit.AnchorRef
import dev.ghosticus.vectorlayers.core.edit.DocumentCommands
import dev.ghosticus.vectorlayers.core.edit.GeometryValidator
import dev.ghosticus.vectorlayers.core.edit.ShapeRef
import dev.ghosticus.vectorlayers.core.edit.ringBounds
import dev.ghosticus.vectorlayers.core.project.EditableLayer
import dev.ghosticus.vectorlayers.core.project.LayerEdit
import dev.ghosticus.vectorlayers.core.workflow.BackgroundChoice
import dev.ghosticus.vectorlayers.desktop.platform.DesktopEnvironment
import dev.ghosticus.vectorlayers.desktop.platform.Images
import dev.ghosticus.vectorlayers.desktop.platform.isMac
import dev.ghosticus.vectorlayers.desktop.ui.App
import dev.ghosticus.vectorlayers.desktop.ui.AppTheme
import dev.ghosticus.vectorlayers.desktop.ui.handleKey
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.math.hypot
import kotlin.test.*

/** Selection, layers, Refine, area conversion and the side panel, driven through the real window content. */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
class EditingUiTest {
    private val dirs = mutableListOf<Path>()
    private fun tempDir(): Path = Files.createTempDirectory("img2svg-edit-ui").also { dirs.add(it) }

    @AfterTest fun cleanup() {
        for (d in dirs) Files.walk(d).use { it.sorted(Comparator.reverseOrder()).toList() }.forEach { Files.deleteIfExists(it) }
    }

    /** Two colors that meet edge to edge, a ring with another color inside, and three separate dots of one color. */
    private val art = IntArray(240 * 160) {
        val x = it % 240; val y = it / 240
        when {
            x in 20..69 && y in 20..69 -> 0xffb3261e.toInt()
            x in 70..119 && y in 20..69 -> 0xffe8b23a.toInt()
            hypot(x - 170.0, y - 45.0) < 14 -> 0xff2f5fd0.toInt()
            hypot(x - 170.0, y - 45.0) < 30 -> 0xff2e7d32.toInt()
            y in 110..121 && (x in 30..41 || x in 70..81 || x in 110..121) -> 0xff2f5fd0.toInt()
            else -> 0xffffffff.toInt()
        }
    }

    private fun source(dir: Path): Path = dir.resolve("art.png").also { Files.write(it, Images.png(240, 160, art)) }

    private fun ComposeUiTest.launch(data: Path = tempDir(), body: (AppState, Path) -> Unit) {
        val files = tempDir()
        val state = AppState(DesktopEnvironment(data), FakeDialogs(files), saveDelayMs = 10)
        setContent { AppTheme(dark = false) { App(state) } }
        try { body(state, files) } finally { runBlocking { state.shutdown() } }
    }

    private fun ComposeUiTest.importArt(state: AppState, files: Path) {
        state.importImage(source(files))
        waitUntil(timeoutMillis = 15_000L) { state.staged != null }
        waitForIdle()
    }

    private fun ComposeUiTest.open(state: AppState, files: Path) {
        importArt(state, files)
        state.convert()
        waitUntil(timeoutMillis = 30_000L) { state.project != null }
        waitForIdle()
    }

    private fun AppState.layer(rgb: Int): EditableLayer = project!!.state.layers.single { it.rgb == rgb && !it.isBacking }
    private val red = 0xb3261e; private val gold = 0xe8b23a; private val blue = 0x2f5fd0; private val green = 0x2e7d32

    private fun ComposeUiTest.canvas() = onNodeWithContentDescription("Vector view of", substring = true)
    private fun AppState.at(x: Double, y: Double) = Offset((x * canvas.scale + canvas.ox).toFloat(), (y * canvas.scale + canvas.oy).toFloat())

    private fun ComposeUiTest.drag(state: AppState, vararg points: Pair<Double, Double>) {
        canvas().performMouseInput {
            moveTo(state.at(points[0].first, points[0].second)); press()
            points.drop(1).forEach { moveTo(state.at(it.first, it.second)) }
            release()
        }
        waitForIdle()
    }
    private fun ComposeUiTest.click(state: AppState, x: Double, y: Double) {
        canvas().performMouseInput { moveTo(state.at(x, y)); press(); release() }
        waitForIdle()
    }

    /** Saves a screenshot when a folder is given, for looking at the interface. */
    private fun ComposeUiTest.shot(name: String) {
        val dir = System.getProperty("uiShots")?.takeIf { it.isNotBlank() } ?: return
        waitForIdle()
        ImageIO.write(onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(), "png", Path.of(dir).resolve("$name.png").toFile())
    }

    @Test fun shapesAreSelectedOnTheCanvasAndMovedBetweenLayers() = runDesktopComposeUiTest(1440, 900) { launch { state, files ->
        open(state, files)
        onNodeWithText("Shape").performClick()
        waitForIdle()
        // A click selects on whichever layer is there, and the list follows.
        click(state, 40.0, 40.0)
        assertEquals(setOf(ShapeRef(state.layer(red).id, 0)), state.selection)
        assertEquals(state.layer(red).id, state.selectedLayerId)
        onNodeWithText("1 of 1 shape selected").assertIsDisplayed()

        // The two squares share an edge. Moving one into the other's layer used to be refused.
        onNodeWithText("Move to layer…").performClick()
        waitForIdle()
        assertEquals(0, onAllNodesWithText("Base silhouette", substring = true).filter(hasClickAction() and hasAnyAncestor(isPopup())).fetchSemanticsNodes().size)
        shot("move-menu")
        onNode(hasText(state.layer(gold).name) and hasAnyAncestor(isPopup())).performClick()
        waitForIdle()
        val target = state.layer(gold)
        assertEquals(2, target.rings.size)
        assertEquals(20.0, target.rings[1].ringBounds().minX, .01)
        assertTrue(state.layer(red).rings.isEmpty())
        assertEquals(setOf(ShapeRef(target.id, 1)), state.selection, "stays selected in its new layer")
        shot("moved")

        // Dragging moves it on canvas; undo and redo step through both edits.
        drag(state, 40.0, 40.0, 40.0, 60.0, 40.0, 75.0)
        assertEquals(55.0, state.layer(gold).rings[1].ringBounds().minY, .5)
        state.undo(); state.undo()
        assertEquals(1, state.layer(red).rings.size)
        state.redo(); state.redo()
        runBlocking { state.flushSave() }
        val saved = state.store.load(state.project!!.id).project.state
        assertEquals(55.0, saved.layers.single { it.rgb == gold }.rings[1].ringBounds().minY, .5)
    } }

    private fun ComposeUiTest.drag(state: AppState, x0: Double, y0: Double, x1: Double, y1: Double, x2: Double, y2: Double) =
        drag(state, x0 to y0, x1 to y1, x2 to y2)

    @Test fun areaToolSelectsAcrossLayersWithoutTakingShapesThatPassThrough() = runDesktopComposeUiTest(1440, 900) { launch { state, files ->
        open(state, files)
        onNodeWithText("Area").performClick()
        waitForIdle()
        assertEquals(EditTool.AREA, state.editTool)
        // Encloses the gold square and cuts the red one.
        drag(state, 50.0, 10.0, 100.0, 60.0, 130.0, 80.0)
        assertEquals(setOf(ShapeRef(state.layer(gold).id, 0)), state.selection)
        onNodeWithText("Touching").performClick()
        drag(state, 50.0, 10.0, 100.0, 60.0, 130.0, 80.0)
        assertEquals(setOf(state.layer(red).id, state.layer(gold).id), state.selection.map { it.layerId }.toSet())
        onNodeWithText("2 shapes on 2 layers").assertIsDisplayed()
        shot("area")
        onNodeWithText("Touching").performClick()

        // A lasso around the middle dot only.
        onNodeWithText("Lasso").performClick()
        drag(state, 60.0 to 100.0, 90.0 to 98.0, 95.0 to 130.0, 62.0 to 132.0, 56.0 to 115.0)
        assertEquals(1, state.selection.size)
        val count = state.layer(blue).rings.size
        assertTrue(handleKey(state, KeyEvent(Key.Delete, KeyEventType.KeyDown)))
        assertEquals(count - 1, state.layer(blue).rings.size)
        // With nothing selected, Delete must not fall through to the layer.
        val layers = state.project!!.state.layers.size
        handleKey(state, KeyEvent(Key.Delete, KeyEventType.KeyDown))
        assertEquals(layers, state.project!!.state.layers.size)
        state.undo()
        assertEquals(count, state.layer(blue).rings.size)

        // Select all, then clear.
        state.selectedLayerId = state.layer(blue).id
        val primary = { shift: Boolean -> KeyEvent(Key.A, KeyEventType.KeyDown, isCtrlPressed = !isMac, isMetaPressed = isMac, isShiftPressed = shift) }
        assertTrue(handleKey(state, primary(false)))
        assertEquals(count, state.selection.size)
        assertTrue(handleKey(state, primary(true)))
        assertTrue(state.selection.isEmpty())
    } }

    @Test fun listsSupportToggleAndRangeSelection() = runDesktopComposeUiTest(1440, 900) { launch { state, files ->
        open(state, files)
        val layers = state.project!!.state.layers.filter { !it.isBacking }
        fun row(l: EditableLayer) = onNodeWithContentDescription("Layer ${l.name}", substring = true)
        row(layers.last()).performClick()
        assertEquals(setOf(layers.last().id), state.selectedLayers)
        val key = if (isMac) Key.MetaLeft else Key.CtrlLeft
        onRoot().performKeyInput { keyDown(key) }
        row(layers.first()).performClick()
        onRoot().performKeyInput { keyUp(key) }
        waitForIdle()
        assertEquals(setOf(layers.last().id, layers.first().id), state.selectedLayers)
        row(layers.last()).performClick()
        onRoot().performKeyInput { keyDown(Key.ShiftLeft) }
        row(layers.first()).performClick()
        onRoot().performKeyInput { keyUp(Key.ShiftLeft) }
        waitForIdle()
        assertEquals(layers.map { it.id }.toSet(), state.selectedLayers)

        // Shapes in the list, with the canvas following.
        state.selectLayer(state.layer(blue).id)
        state.setTool(EditTool.SHAPE)
        waitForIdle()
        val order = DocumentCommands.shapesIn(state.layer(blue)).toList()
        state.selectShape(order.first())
        state.selectShapeRange(order.last(), order)
        assertEquals(order.toSet(), state.selection)
        state.selectShape(order[1], toggle = true)
        assertEquals(order.toSet() - order[1], state.selection)
        shot("shape-list")
    } }

    @Test fun layersAreAddedMergedAndDeletedFromThePanel() = runDesktopComposeUiTest(1440, 900) { launch { state, files ->
        open(state, files)
        val start = state.project!!.state
        onNodeWithContentDescription("New layer").performClick()
        waitForIdle()
        onNodeWithText("Add").performClick()
        waitForIdle()
        val added = state.project!!.state.layer(state.selectedLayerId!!)!!
        assertEquals("New layer", added.name); assertTrue(added.rings.isEmpty())

        state.setTool(EditTool.SHAPE)
        state.selectShapes(setOf(ShapeRef(state.layer(red).id, 0)))
        state.moveSelectedShapesToLayer(added.id)
        assertEquals(red, state.project!!.state.layer(added.id)!!.rgb, "an empty layer takes on the color")
        state.selectShapes(setOf(ShapeRef(state.layer(gold).id, 0), ShapeRef(state.layer(green).id, 0)))
        state.moveSelectedShapesToNewLayer("Warm")
        assertEquals(2, state.project!!.state.layers.single { it.name == "Warm" }.rings.count { !it.hole })
        assertEquals(2, state.selection.size)
        state.undo()
        assertTrue(state.project!!.state.layers.none { it.name == "Warm" }, "adding and moving is one step")

        state.selectLayer(state.layer(gold).id); state.selectLayer(state.layer(green).id, toggle = true)
        waitForIdle()
        onNodeWithContentDescription("Merge selected layers").performClick()
        waitForIdle()
        shot("merge")
        onNodeWithText("Merge").performClick()
        waitForIdle()
        val merged = state.project!!.state.layer(state.selectedLayerId!!)!!
        assertEquals(2, merged.rings.count { !it.hole })
        state.selectLayer(added.id); state.selectLayer(merged.id, toggle = true)
        state.deleteSelectedLayers()
        assertNull(state.project!!.state.layer(added.id)); assertNull(state.project!!.state.layer(merged.id))
        while (state.canUndo) state.undo()
        assertEquals(start, state.project!!.state)
    } }

    @Test fun refinePreviewsWithoutChangingTheProjectUntilApplied() = runDesktopComposeUiTest(1440, 900) { launch { state, files ->
        open(state, files)
        val start = state.project!!.state
        state.selectedLayerId = state.layer(gold).id
        waitForIdle()
        onNodeWithText("Round…").performClick()
        waitUntil(timeoutMillis = 10_000L) { state.refine.result != null }
        waitForIdle()
        state.refine.joined = false
        waitUntil(timeoutMillis = 10_000L) { state.refine.preview?.layer(state.selectedLayerId!!)?.rings?.first()?.anchorCount == 8 }
        shot("round")
        assertEquals(start, state.project!!.state)
        onNodeWithText("4 → 8 nodes", substring = true).assertIsDisplayed()
        assertTrue(handleKey(state, KeyEvent(Key.Escape, KeyEventType.KeyDown)))
        assertEquals(start, state.currentDisplayState)

        state.refine.open(RefineTool.ROUND); state.refine.joined = false
        waitUntil(timeoutMillis = 10_000L) { (state.refine.result?.changedContours ?: 0) > 0 }
        waitForIdle()
        onNodeWithText("Apply").performClick()
        waitForIdle()
        assertNull(state.refine.tool)
        assertEquals(8, state.layer(gold).rings.single().anchorCount)
        assertTrue(GeometryValidator.validateState(state.project!!.state, state.projectSize()!!).isValid)
        state.undo(); assertEquals(start, state.project!!.state)

        // Only the picked corners, and node commands on several nodes at once.
        state.setTool(EditTool.NODE)
        val id = state.layer(gold).id
        state.selectShape(ShapeRef(id, 0))
        state.selectAnchor(AnchorRef(0, 1)); state.selectAnchor(AnchorRef(0, 2), additive = true)
        state.refine.open(RefineTool.ROUND)
        assertEquals(2, state.refine.pickedCorners)
        runBlocking { state.refine.compute(0) }
        assertTrue(state.refine.apply())
        assertEquals(6, state.layer(gold).rings.single().anchorCount)
        assertTrue(state.selectedAnchors.isEmpty(), "node numbers changed")
        state.undo()
        state.selectAnchor(AnchorRef(0, 1)); state.selectAnchor(AnchorRef(0, 2), additive = true)
        state.convertSelectedAnchorMode(AnchorMode.SMOOTH)
        assertEquals(2, state.selectedAnchors.size)
        state.undo(); assertEquals(start, state.project!!.state)
    } }

    @Test fun anAreaIsDrawnAdjustedConvertedAndKeptForTheNextConversion() = runDesktopComposeUiTest(1440, 900) { launch { state, files ->
        importArt(state, files)
        waitUntil(timeoutMillis = 10_000L) { state.sourceTools.background != null }
        assertEquals(0xffffff, state.sourceTools.background!!.rgb)
        assertNotNull(state.sourceTools.background!!.overlay)
        shot("background")
        onNodeWithText("Selected area").performScrollTo().performClick()
        waitForIdle()
        val canvas = onNodeWithContentDescription("Imported image", substring = true)
        fun dragSource(x0: Double, y0: Double, x1: Double, y1: Double) {
            canvas.performMouseInput { moveTo(state.at(x0, y0)); press(); moveTo(state.at((x0 + x1) / 2, (y0 + y1) / 2)); moveTo(state.at(x1, y1)); release() }
            waitForIdle()
        }
        val pan = state.canvas.ox
        dragSource(10.2, 10.2, 129.8, 79.8)
        assertEquals(PixelRect(10, 10, 120, 70), state.options.region)
        dragSource(130.0, 45.0, 125.0, 45.0)
        assertEquals(PixelRect(10, 10, 115, 70), state.options.region)
        dragSource(60.0, 40.0, 63.0, 44.0)
        assertEquals(PixelRect(13, 14, 115, 70), state.options.region)
        assertEquals(pan, state.canvas.ox, "dragging the area does not pan")
        shot("area-to-convert")
        onNodeWithText("Convert area").performClick()
        waitUntil(timeoutMillis = 30_000L) { state.project != null }
        waitForIdle()
        shot("area-converted")
        val project = state.project!!
        assertEquals(setOf(red, gold), project.state.layers.filter { !it.isBacking }.map { it.rgb }.toSet())
        assertEquals(240 to 160, project.source.width to project.source.height)
        assertEquals(20.0, state.layer(red).rings.single().ringBounds().minX, .6, "in place on the full canvas")

        state.regenerate()
        waitUntil(timeoutMillis = 10_000L) { state.staged != null }
        assertEquals(PixelRect(13, 14, 115, 70), state.options.region)
        assertTrue(state.sourceTools.choosingArea)
        state.sourceTools.chooseArea(false)
        assertNull(state.options.region)
        state.options = state.options.copy(background = BackgroundChoice.PRESERVE)
        runBlocking { state.sourceTools.computeBackground(0) }
        assertNull(state.sourceTools.background)
    } }

    @Test fun theSidePanelCollapsesInPlaceAndStaysThatWay() {
        val data = tempDir()
        runDesktopComposeUiTest(1440, 900) { launch(data) { state, files ->
            importArt(state, files)
            onNodeWithText("Clean").performClick()
            state.convert()
            waitUntil(timeoutMillis = 30_000L) { state.project != null }
            waitForIdle()
            state.canvas.zoomAt(2f, 100f, 100f)
            waitForIdle()
            val width = state.canvas.viewWidth
            fun artworkRight() = state.canvas.viewWidth - state.canvas.ox
            val before = artworkRight(); val scale = state.canvas.scale
            onNodeWithContentDescription("Collapse side panel").performClick()
            waitForIdle()
            assertTrue(state.canvas.viewWidth > width + 200, "the canvas takes the space")
            assertEquals(before, artworkRight(), .5f, "the artwork does not move on screen")
            assertEquals(scale, state.canvas.scale)
            onNodeWithText("What to export", ignoreCase = true).assertDoesNotExist()
            shot("collapsed")
        } }
        runDesktopComposeUiTest(1440, 900) { launch(data) { state, files ->
            assertFalse(state.sidePanelOpen)
            importArt(state, files)
            state.options = state.options.copy(maxColors = 7)
            onNodeWithContentDescription("Expand side panel").performClick()
            waitForIdle()
            onNodeWithText("Conversion settings").assertIsDisplayed()
            assertEquals(7, state.options.maxColors)
        } }
    }

    @Test fun undoDropsSelectionsWhoseShapesChanged() = runDesktopComposeUiTest(1440, 900) { launch { state, files ->
        open(state, files)
        state.setTool(EditTool.SHAPE)
        val id = state.layer(blue).id
        val refs = DocumentCommands.shapesIn(state.layer(blue))
        state.selectShapes(refs)
        state.moveSelectedShapesBy(1.0, 1.0)
        state.undo()
        assertEquals(refs, state.selection, "same shapes, still selected")
        state.selectShapes(setOf(refs.first()))
        state.deleteSelectedShapes()
        state.selectShape(ShapeRef(id, state.layer(blue).rings.indexOfFirst { !it.hole }))
        state.undo()
        assertTrue(state.selection.isEmpty())
        state.selectRegion(listOf(Vec(0.0, 0.0), Vec(240.0, 0.0), Vec(240.0, 160.0), Vec(0.0, 160.0)))
        // The green layer matches the base silhouette and starts out hidden, so an area does not pick it.
        assertFalse(state.layer(green).visible)
        assertEquals(state.project!!.state.layers.filter { !it.isBacking && it.visible }.sumOf { l -> l.rings.count { !it.hole } }, state.selection.size)
        state.edit(LayerEdit.SetLocked(state.layer(red).id, true))
        state.deleteSelectedShapes()
        assertEquals(refs.size, state.layer(blue).rings.count { !it.hole }, "a locked layer refuses the whole batch")
    } }
}

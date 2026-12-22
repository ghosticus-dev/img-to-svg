@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package dev.ghosticus.vectorlayers.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.ghosticus.vectorlayers.core.Vec
import dev.ghosticus.vectorlayers.core.edit.AnchorMode
import dev.ghosticus.vectorlayers.core.edit.AnchorRef
import dev.ghosticus.vectorlayers.core.edit.BooleanOps
import dev.ghosticus.vectorlayers.core.edit.Bounds
import dev.ghosticus.vectorlayers.core.edit.DocumentCommands
import dev.ghosticus.vectorlayers.core.edit.HandleHit
import dev.ghosticus.vectorlayers.core.edit.ShapeRef
import dev.ghosticus.vectorlayers.core.edit.detectAnchorMode
import dev.ghosticus.vectorlayers.core.edit.hitTestAnchor
import dev.ghosticus.vectorlayers.core.edit.hitTestHandle
import dev.ghosticus.vectorlayers.core.edit.hitTestHole
import dev.ghosticus.vectorlayers.core.edit.hitTestSegment
import dev.ghosticus.vectorlayers.core.edit.moveAnchorHandle
import dev.ghosticus.vectorlayers.core.edit.moveRingAnchors
import dev.ghosticus.vectorlayers.core.edit.ringBounds
import dev.ghosticus.vectorlayers.core.edit.scaled
import dev.ghosticus.vectorlayers.core.edit.shapeDescendants
import dev.ghosticus.vectorlayers.core.edit.toSegments
import dev.ghosticus.vectorlayers.core.edit.translated
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.EditState
import dev.ghosticus.vectorlayers.core.project.EditableLayer
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.desktop.AppState
import dev.ghosticus.vectorlayers.desktop.EditTool
import dev.ghosticus.vectorlayers.desktop.ViewMode
import dev.ghosticus.vectorlayers.desktop.RefineScope
import dev.ghosticus.vectorlayers.desktop.platform.Geometry
import dev.ghosticus.vectorlayers.desktop.platform.PathCache
import dev.ghosticus.vectorlayers.desktop.platform.isMac
import java.awt.Cursor
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Zoom and pan state of the central canvas, shared with the toolbar, the status bar and the
 * keyboard shortcuts. Coordinates: screen = image × [scale] + ([ox], [oy]); 100% is one image
 * pixel per screen pixel.
 */
class CanvasState {
    var scale by mutableFloatStateOf(0f)
        private set
    var ox by mutableFloatStateOf(0f)
        private set
    var oy by mutableFloatStateOf(0f)
        private set
    /** While fitted, resizing the window re-fits; once the user zooms or pans, their view is kept. */
    var fitted by mutableStateOf(true)
        private set
    var viewWidth by mutableIntStateOf(0)
        private set
    var viewHeight by mutableIntStateOf(0)
        private set
    private var contentWidth = 1f
    private var contentHeight = 1f
    /** Pointer position in image pixels, or null when the pointer is outside the canvas. */
    var cursor by mutableStateOf<Offset?>(null)
        internal set

    fun setContent(width: Int, height: Int) {
        if (width.toFloat() == contentWidth && height.toFloat() == contentHeight && scale > 0f) return
        contentWidth = width.toFloat().coerceAtLeast(1f)
        contentHeight = height.toFloat().coerceAtLeast(1f)
        fit()
    }

    fun fitScale() = if (viewWidth == 0) 1f else min(viewWidth * 0.92f / contentWidth, viewHeight * 0.92f / contentHeight)
    private fun minScale() = min(fitScale() * 0.25f, 0.05f)
    private fun maxScale() = max(fitScale() * 64f, 48f)

    fun fit() {
        val s = fitScale()
        scale = s
        ox = (viewWidth - contentWidth * s) / 2
        oy = (viewHeight - contentHeight * s) / 2
        fitted = true
    }

    /** Zooms by [factor] keeping the image point under ([px], [py]) in place. */
    fun zoomAt(factor: Float, px: Float, py: Float) {
        if (scale <= 0f) return
        val next = (scale * factor).coerceIn(minScale(), maxScale())
        val k = next / scale
        ox = (ox - px) * k + px
        oy = (oy - py) * k + py
        scale = next
        fitted = false
    }

    fun zoomBy(factor: Float) = zoomAt(factor, viewWidth / 2f, viewHeight / 2f)
    fun actualSize() = zoomAt(1f / scale, viewWidth / 2f, viewHeight / 2f)

    fun pan(dx: Float, dy: Float) {
        ox += dx
        oy += dy
        fitted = false
    }

    private var pinRight = false

    /**
     * Call before a panel on the left opens or closes: the artwork then stays where it is on screen
     * while the view grows or shrinks. A fitted view is fitted again instead.
     */
    fun keepRightEdge() { pinRight = true }

    internal fun resized(width: Int, height: Int) {
        val oldW = viewWidth
        val oldH = viewHeight
        viewWidth = width
        viewHeight = height
        val pinned = pinRight
        pinRight = false
        if (oldW == 0 || scale == 0f || fitted) fit() else {
            ox += if (pinned) (width - oldW).toFloat() else (width - oldW) / 2f
            oy += (height - oldH) / 2f
        }
    }

    fun toImage(p: Offset) = Offset((p.x - ox) / scale, (p.y - oy) / scale)
    val percent get() = (scale * 100).toInt()
}

/** Takes over primary-button drags on a [ZoomCanvas]. Points are in image pixels. */
interface CanvasDragger {
    /** Returns true to receive the drag instead of panning. */
    fun press(p: Offset, tolerance: Float): Boolean
    fun drag(p: Offset)
    fun release()
    /** An AWT cursor type for a hovering pointer, or null for the default. */
    fun cursor(p: Offset, tolerance: Float): Int?
}

/**
 * The central drawing surface: mouse-wheel zoom around the pointer, drag to pan (left or middle
 * button), double-click to toggle fit, and a single click handed to [onClick] in image pixels
 * (used for the background eyedropper). [draw] paints in image coordinates.
 */
@Composable
fun ZoomCanvas(
    state: CanvasState,
    contentWidth: Int,
    contentHeight: Int,
    description: String,
    backdrop: Color,
    modifier: Modifier = Modifier,
    sampling: Boolean = false,
    dragger: CanvasDragger? = null,
    onClick: ((Int, Int) -> Unit)? = null,
    draw: DrawScope.(scale: Float) -> Unit
) {
    LaunchedEffect(contentWidth, contentHeight) { state.setContent(contentWidth, contentHeight) }
    var dragging by remember { mutableStateOf(false) }
    val click by rememberUpdatedState(onClick)
    val handler by rememberUpdatedState(dragger)
    var hover by remember { mutableStateOf<Int?>(null) }
    val bounds by rememberUpdatedState(IntSize(contentWidth, contentHeight))
    Box(modifier.clipToBounds().onSizeChanged { state.resized(it.width, it.height) }) {
        Canvas(
            Modifier.matchParentSize()
                .semantics { contentDescription = description }
                .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(
                    if (sampling) Cursor.CROSSHAIR_CURSOR else if (dragging) Cursor.MOVE_CURSOR else hover ?: Cursor.DEFAULT_CURSOR)))
                .pointerInput(state) {
                    awaitPointerEventScope {
                        var down: Offset? = null
                        var last: Offset? = null
                        var moved = false
                        var taken = false
                        var lastClick = 0L
                        var lastClickAt = Offset.Zero
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull() ?: continue
                            val pos = change.position
                            when (event.type) {
                                PointerEventType.Scroll -> {
                                    val delta = change.scrollDelta.y
                                    if (delta != 0f) state.zoomAt(exp(-delta * 0.18f), pos.x, pos.y)
                                    change.consume()
                                }
                                PointerEventType.Press -> {
                                    if (event.button == PointerButton.Primary || event.button == PointerButton.Tertiary) {
                                        down = pos; last = pos; moved = false
                                        taken = event.button == PointerButton.Primary && state.scale > 0f &&
                                            handler?.press(state.toImage(pos), 7f / state.scale) == true
                                    }
                                }
                                PointerEventType.Move -> {
                                    state.cursor = if (state.scale > 0f) state.toImage(pos) else null
                                    if (down == null && state.scale > 0f) hover = handler?.cursor(state.toImage(pos), 7f / state.scale)
                                    val from = last
                                    if (down != null && from != null) {
                                        if (!moved && (pos - down).getDistance() > 3f) { moved = true; dragging = !taken }
                                        if (moved && taken) handler?.drag(state.toImage(pos))
                                        else if (moved) { state.pan(pos.x - from.x, pos.y - from.y); last = pos }
                                    }
                                }
                                PointerEventType.Release -> {
                                    if (down != null && !moved && event.button == PointerButton.Primary) {
                                        val now = System.currentTimeMillis()
                                        if (now - lastClick < 400 && (pos - lastClickAt).getDistance() < 6f) {
                                            if (state.fitted) state.zoomAt(3f, pos.x, pos.y) else state.fit()
                                            lastClick = 0L
                                        } else {
                                            lastClick = now
                                            lastClickAt = pos
                                            val p = state.toImage(pos)
                                            if (p.x >= 0 && p.y >= 0 && p.x < bounds.width && p.y < bounds.height)
                                                click?.invoke(p.x.toInt(), p.y.toInt())
                                        }
                                    }
                                    if (taken) handler?.release()
                                    taken = false
                                    down = null; last = null; moved = false; dragging = false
                                }
                                PointerEventType.Exit -> state.cursor = null
                                else -> Unit
                            }
                        }
                    }
                }
        ) {
            drawRect(backdrop)
            val scale = state.scale
            if (scale <= 0f) return@Canvas
            val w = contentWidth.toFloat()
            val h = contentHeight.toFloat()
            withTransform({
                translate(state.ox, state.oy)
                scale(scale, scale, pivot = Offset.Zero)
            }) {
                val left = max(0f, -state.ox / scale)
                val top = max(0f, -state.oy / scale)
                val right = min(w, (size.width - state.ox) / scale)
                val bottom = min(h, (size.height - state.oy) / scale)
                if (right > left && bottom > top) checkerboard(left, top, right, bottom, 10f / scale)
                draw(scale)
            }
        }
    }
}

/** Colors the drawing uses for strokes and highlights. */
data class DrawingColors(val ink: Color, val accent: Color, val base: Color)

/** Draws [project] in image coordinates for the chosen [mode], exactly as the exporters write it. */
fun DrawScope.drawProject(
    project: Project, source: ImageBitmap?, paths: PathCache, mode: ViewMode, selectedId: String?,
    compare: Float, outlineBase: Boolean, scale: Float, colors: DrawingColors,
    displayState: EditState = project.state
) {
    val w = project.source.width.toFloat()
    val h = project.source.height.toFloat()
    fun fill(layer: EditableLayer, alpha: Float = 1f) = drawPath(paths.get(layer.rings), layer.rgb.toColor().copy(alpha = alpha))
    fun vectors() = displayState.layers.forEach { if (it.visible) fill(it) }
    fun original() = source?.let {
        drawImage(it, IntOffset.Zero, IntSize(it.width, it.height), IntOffset.Zero, IntSize(w.toInt(), h.toInt()),
            filterQuality = if (scale >= 2f) FilterQuality.None else FilterQuality.Low)
    }
    when (mode) {
        ViewMode.VECTOR -> vectors()
        ViewMode.ORIGINAL -> original()
        ViewMode.COMPARE -> {
            val split = w * compare
            clipRect(0f, 0f, split, h) { original() }
            clipRect(split, 0f, w, h) { vectors() }
            drawLine(colors.accent, Offset(split, 0f), Offset(split, h), strokeWidth = 2f / scale)
        }
        ViewMode.LAYER -> {
            displayState.layers.forEach { if (it.id != selectedId && it.visible) fill(it, 0.12f) }
            displayState.layer(selectedId ?: "")?.let { fill(it) }
        }
        ViewMode.OUTLINES -> {
            val stroke = Stroke(width = 1.1f / scale)
            displayState.layers.forEach { layer ->
                if (layer.visible && layer.id != selectedId) drawPath(paths.get(layer.rings), colors.ink.copy(alpha = 0.7f), style = stroke)
            }
            displayState.layer(selectedId ?: "")?.let { drawPath(paths.get(it.rings), colors.accent, style = Stroke(width = 2.2f / scale)) }
        }
    }
    // The backing silhouette's cut line, dashed, so it can be told apart from color layers in any view.
    val base = displayState.backing
    if (outlineBase && base != null && mode != ViewMode.ORIGINAL) {
        drawPath(paths.get(base.rings), colors.base, style = Stroke(width = 1.6f / scale,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f / scale, 4f / scale))))
    }
}

/** Interactive editing canvas with shape/node selection, live drag previews, and handle editing. */
@Composable
fun InteractiveProjectCanvas(
    appState: AppState,
    project: Project,
    colors: DrawingColors,
    backdrop: Color,
    modifier: Modifier = Modifier
) {
    val canvasState = appState.canvas
    val contentWidth = project.source.width
    val contentHeight = project.source.height
    LaunchedEffect(contentWidth, contentHeight) { canvasState.setContent(contentWidth, contentHeight) }
    val currentApp by rememberUpdatedState(appState)
    val currentProject by rememberUpdatedState(project)
    var panActive by remember { mutableStateOf(false) }

    Box(modifier.clipToBounds().onSizeChanged { canvasState.resized(it.width, it.height) }) {
        Canvas(
            Modifier.matchParentSize()
                .semantics { contentDescription = "${appState.viewMode.label} view of ${project.name}" }
                .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(
                    when {
                        panActive -> Cursor.MOVE_CURSOR
                        appState.editTool == EditTool.NODE || appState.editTool == EditTool.AREA -> Cursor.CROSSHAIR_CURSOR
                        else -> Cursor.DEFAULT_CURSOR
                    }
                )))
                .pointerInput(canvasState, project.id) {
                    awaitPointerEventScope {
                        var down: Offset? = null
                        var last: Offset? = null
                        var moved = false
                        var panning = false
                        var dragMode = 0 // 0=none, 1=moveShape, 2=resizeShape, 3=moveAnchor, 4=moveHandle, 5=area
                        var dragStartState: EditState? = null
                        var dragStartImg = Vec(0.0, 0.0)
                        var dragResizeBounds: Bounds? = null
                        var dragHandle: HandleHit? = null
                        var dragHandleMode: AnchorMode = AnchorMode.CORNER
                        var dragLayerId: String? = null
                        var dragSerial = 0
                        var pressedShape: ShapeRef? = null
                        var lastClick = 0L
                        var lastClickAt = Offset.Zero

                        fun toVec(pos: Offset): Vec {
                            val p = canvasState.toImage(pos)
                            return Vec(p.x.toDouble(), p.y.toDouble())
                        }

                        fun resizeScale(b: Bounds, p: Vec) =
                            ((b.width + p.x - dragStartImg.x) / b.width.coerceAtLeast(1.0)).coerceAtLeast(0.05) to
                                ((b.height + p.y - dragStartImg.y) / b.height.coerceAtLeast(1.0)).coerceAtLeast(0.05)

                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull() ?: continue
                            val pos = change.position
                            val app = currentApp
                            val proj = currentProject
                            val scale = canvasState.scale
                            val tool = app.editTool
                            val toggle = if (isMac) event.keyboardModifiers.isMetaPressed else event.keyboardModifiers.isCtrlPressed
                            val shift = event.keyboardModifiers.isShiftPressed
                            val alt = event.keyboardModifiers.isAltPressed
                            val additive = toggle || shift
                            val tolPx = if (scale > 0f) 9.0 / scale else 4.0

                            when (event.type) {
                                PointerEventType.Scroll -> {
                                    val delta = change.scrollDelta.y
                                    if (delta != 0f) canvasState.zoomAt(exp(-delta * 0.18f), pos.x, pos.y)
                                    change.consume()
                                }
                                PointerEventType.Press -> {
                                    if (event.button == PointerButton.Tertiary || event.button == PointerButton.Primary && tool == EditTool.INSPECT) {
                                        down = pos; last = pos; moved = false; panning = true; panActive = true
                                    } else if (event.button == PointerButton.Primary && scale > 0f) {
                                        val imgPt = toVec(pos)
                                        val baseState = proj.state
                                        val layer = app.selectedLayerId?.let { baseState.layer(it) }
                                        down = pos; last = pos; moved = false; dragMode = 0; panning = false
                                        dragStartImg = imgPt
                                        dragStartState = baseState
                                        dragLayerId = layer?.id
                                        dragSerial = app.dragSerial
                                        pressedShape = null

                                        if (tool == EditTool.AREA) {
                                            dragMode = 5
                                            app.marquee = listOf(imgPt)
                                        } else if (tool == EditTool.SHAPE) {
                                            val bounds = if (additive) null else DocumentCommands.boundsOf(baseState, app.selection)
                                            val holeHit = layer?.let { hitTestHole(it.rings, imgPt) }
                                            val hit = DocumentCommands.hitTest(baseState, imgPt, tolPx, prefer = layer?.id)
                                            when {
                                                bounds != null && (imgPt - Vec(bounds.maxX, bounds.maxY)).length() <= tolPx * 1.3 -> {
                                                    dragMode = 2
                                                    dragResizeBounds = bounds
                                                }
                                                // Modified drags draw a selection area; the click itself is handled on release.
                                                additive -> { dragMode = 5; app.marquee = listOf(imgPt) }
                                                holeHit != null && (alt || hit == null) -> app.selectHole(holeHit)
                                                hit != null -> {
                                                    if (hit in app.selection) pressedShape = hit else app.selectShape(hit)
                                                    dragLayerId = hit.layerId
                                                    if (app.selection.none { baseState.layer(it.layerId)?.locked == true }) dragMode = 1
                                                }
                                                else -> {
                                                    app.clearSelection()
                                                    panning = true; panActive = true
                                                }
                                            }
                                        } else if (layer == null) {
                                            panning = true; panActive = true
                                        } else if (tool == EditTool.NODE) {
                                            val visibleRings = app.visibleRingIndicesForNodeEdit()
                                            var handleHit: HandleHit? = null
                                            if (!layer.locked) {
                                                for (a in app.selectedAnchors) {
                                                    handleHit = hitTestHandle(layer.rings, a, imgPt, tolPx * 1.2)
                                                    if (handleHit != null) break
                                                }
                                            }
                                            if (handleHit != null) {
                                                dragMode = 4
                                                dragHandle = handleHit
                                                dragHandleMode = detectAnchorMode(layer.rings[handleHit.anchor.ringIndex], handleHit.anchor.anchorIndex)
                                            } else {
                                                val anchorHit = hitTestAnchor(layer.rings, visibleRings, imgPt, tolPx * 1.2)
                                                if (anchorHit != null) {
                                                    if (anchorHit !in app.selectedAnchors || additive) {
                                                        app.selectAnchor(anchorHit, additive)
                                                    }
                                                    if (!layer.locked) dragMode = 3
                                                } else {
                                                    val segHit = hitTestSegment(layer.rings, visibleRings, imgPt, tolPx)
                                                    if (segHit != null) {
                                                        app.selectedSegment = segHit.ringIndex to segHit.segmentIndex
                                                        app.selectedAnchors = emptySet()
                                                    } else {
                                                        // Allow picking another shape, on any layer, while in node mode.
                                                        val shapeHit = DocumentCommands.hitTest(baseState, imgPt, tolPx, prefer = layer.id)
                                                        if (shapeHit != null) app.selectShape(shapeHit)
                                                        else {
                                                            panning = true; panActive = true
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                PointerEventType.Move -> {
                                    canvasState.cursor = if (scale > 0f) canvasState.toImage(pos) else null
                                    val from = last
                                    if (down != null && from != null) {
                                        if (!moved && (pos - down).getDistance() > 3f) moved = true
                                        if (moved) {
                                            if (panning) {
                                                canvasState.pan(pos.x - from.x, pos.y - from.y)
                                                last = pos
                                            } else if (dragMode != 0 && dragSerial != app.dragSerial) {
                                                Unit // canceled with Esc
                                            } else if (dragMode == 5) {
                                                val p = toVec(pos)
                                                if (tool == EditTool.AREA && app.areaLasso) {
                                                    val outline = app.marquee.orEmpty()
                                                    if (outline.isEmpty() || (p - outline.last()).length() * scale >= 3) app.marquee = outline + p
                                                } else app.marquee = listOf(dragStartImg, Vec(p.x, dragStartImg.y), p, Vec(dragStartImg.x, p.y))
                                                last = pos
                                            } else if (dragMode != 0 && dragStartState != null && dragLayerId != null) {
                                                val imgPt = toVec(pos)
                                                val dx = imgPt.x - dragStartImg.x
                                                val dy = imgPt.y - dragStartImg.y
                                                val size = RasterSize(proj.source.width, proj.source.height)
                                                val layer = dragStartState.layer(dragLayerId)
                                                if (layer != null) {
                                                    val next = runCatching {
                                                        when (dragMode) {
                                                            1 -> DocumentCommands.transformed(dragStartState, app.selection) { it.translated(dx, dy, size) }
                                                            2 -> { // Resize from the top-left corner of the selection
                                                                val b = dragResizeBounds ?: return@runCatching null
                                                                val (sx, sy) = resizeScale(b, imgPt)
                                                                DocumentCommands.transformed(dragStartState, app.selection) { it.scaled(sx, sy, b.minX, b.minY, size) }
                                                            }
                                                            3 -> { // Move selected anchors
                                                                val byRing = app.selectedAnchors.groupBy({ it.ringIndex }, { it.anchorIndex })
                                                                val rings = layer.rings.mapIndexed { i, r ->
                                                                    val idxs = byRing[i]?.toSet()
                                                                    if (idxs.isNullOrEmpty()) r else moveRingAnchors(r, idxs, dx, dy, size)
                                                                }
                                                                EditState(dragStartState.layers.map { if (it.id == layer.id) it.copy(rings = rings) else it })
                                                            }
                                                            4 -> { // Move Bézier handle
                                                                val hh = dragHandle ?: return@runCatching null
                                                                val rings = layer.rings.toMutableList().also {
                                                                    it[hh.anchor.ringIndex] = moveAnchorHandle(it[hh.anchor.ringIndex], hh.anchor.anchorIndex, hh.outgoing, imgPt, dragHandleMode, size)
                                                                }
                                                                EditState(dragStartState.layers.map { if (it.id == layer.id) it.copy(rings = rings) else it })
                                                            }
                                                            else -> null
                                                        }
                                                    }.getOrNull()
                                                    if (next != null) app.updateDragPreview(next)
                                                }
                                                last = pos
                                            }
                                        }
                                    }
                                }
                                PointerEventType.Release -> {
                                    if (dragMode == 5) {
                                        val outline = app.marquee
                                        app.marquee = null
                                        if (outline != null && moved) app.selectRegion(outline, add = additive && !alt, subtract = alt)
                                        else if (outline != null && scale > 0f) {
                                            val hit = DocumentCommands.hitTest(proj.state, dragStartImg, tolPx, prefer = app.selectedLayerId)
                                            if (hit != null) app.selectShape(hit, additive) else {
                                                if (!additive) app.clearSelection()
                                                app.explainMiss(dragStartImg)
                                            }
                                        }
                                    } else if (moved && dragMode in 1..2 && app.previewState != null) {
                                        // Commit through the document commands, so that every layer involved is checked and one undo reverts it.
                                        val p = toVec(pos)
                                        val b = dragResizeBounds
                                        if (dragMode == 1) app.moveSelectedShapesBy(p.x - dragStartImg.x, p.y - dragStartImg.y)
                                        else if (b != null) resizeScale(b, p).let { (sx, sy) -> app.resizeSelectedShapes(sx, sy, Vec(b.minX, b.minY)) }
                                    } else if (moved && dragMode != 0 && app.previewState != null && dragLayerId != null) {
                                        app.commitPreviewEdit(dragLayerId, app.previewState!!)
                                    } else if (down != null && !moved && event.button == PointerButton.Primary) {
                                        pressedShape?.let { app.selectShape(it) }
                                        if (tool == EditTool.SHAPE && app.selection.isEmpty() && app.selectedHole == null && scale > 0f) app.explainMiss(toVec(pos))
                                        val now = System.currentTimeMillis()
                                        if (now - lastClick < 400 && (pos - lastClickAt).getDistance() < 6f) {
                                            if (tool == EditTool.NODE && scale > 0f) {
                                                val layer = app.selectedLayerId?.let { proj.state.layer(it) }
                                                val imgPt = toVec(pos)
                                                if (layer != null && !layer.locked) {
                                                    val segHit = hitTestSegment(layer.rings, app.visibleRingIndicesForNodeEdit(), imgPt, tolPx * 1.3)
                                                    if (segHit != null) app.insertAnchorAt(segHit.ringIndex, segHit.segmentIndex, segHit.t)
                                                }
                                            } else {
                                                if (canvasState.fitted) canvasState.zoomAt(3f, pos.x, pos.y) else canvasState.fit()
                                            }
                                            lastClick = 0L
                                        } else {
                                            lastClick = now
                                            lastClickAt = pos
                                        }
                                    }
                                    down = null; last = null; moved = false; panning = false; panActive = false
                                    dragMode = 0; dragStartState = null; dragResizeBounds = null; dragHandle = null
                                }
                                PointerEventType.Exit -> canvasState.cursor = null
                                else -> Unit
                            }
                        }
                    }
                }
        ) {
            drawRect(backdrop)
            val scale = canvasState.scale
            if (scale <= 0f) return@Canvas
            val w = contentWidth.toFloat()
            val h = contentHeight.toFloat()
            val activeState = appState.currentDisplayState ?: project.state
            withTransform({
                translate(canvasState.ox, canvasState.oy)
                scale(scale, scale, pivot = Offset.Zero)
            }) {
                val left = max(0f, -canvasState.ox / scale)
                val top = max(0f, -canvasState.oy / scale)
                val right = min(w, (size.width - canvasState.ox) / scale)
                val bottom = min(h, (size.height - canvasState.oy) / scale)
                if (right > left && bottom > top) checkerboard(left, top, right, bottom, 10f / scale)
                drawProject(
                    project, appState.sourceImage, appState.paths, appState.viewMode,
                    appState.selectedLayerId, appState.compareFraction, appState.outlineBase,
                    scale, colors, activeState
                )
                drawEditorOverlay(appState, activeState, scale, colors)
            }
        }
    }
}

private fun DrawScope.drawEditorOverlay(
    appState: AppState,
    state: EditState,
    scale: Float,
    colors: DrawingColors
) {
    val inv = 1f / scale
    drawRefineNodes(appState, state, inv, colors)
    appState.marquee?.takeIf { it.size > 2 }?.let { outline ->
        val path = androidx.compose.ui.graphics.Path().apply {
            outline.forEachIndexed { i, p -> if (i == 0) moveTo(p.x.toFloat(), p.y.toFloat()) else lineTo(p.x.toFloat(), p.y.toFloat()) }
            close()
        }
        drawPath(path, colors.accent.copy(alpha = 0.12f))
        drawPath(path, colors.accent, style = Stroke(width = 1.4f * inv, pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f * inv, 4f * inv))))
    }
    val layer = appState.selectedLayerId?.let { state.layer(it) } ?: return
    val rings = layer.rings

    // Optional small-fragment cleanup preview highlight.
    if (appState.previewFragments) {
        val frags = BooleanOps.findSmallFragments(rings, appState.fragmentThresholdPx2)
        val amber = Color(0xFFFF9800)
        for (frag in frags) {
            val b = frag.bounds
            drawRect(
                color = amber.copy(alpha = 0.28f),
                topLeft = Offset(b.minX.toFloat() - 2f * inv, b.minY.toFloat() - 2f * inv),
                size = androidx.compose.ui.geometry.Size(b.width.toFloat() + 4f * inv, b.height.toFloat() + 4f * inv)
            )
            drawRect(
                color = amber,
                topLeft = Offset(b.minX.toFloat() - 2f * inv, b.minY.toFloat() - 2f * inv),
                size = androidx.compose.ui.geometry.Size(b.width.toFloat() + 4f * inv, b.height.toFloat() + 4f * inv),
                style = Stroke(width = 1.6f * inv)
            )
        }
    }

    if (appState.editTool == EditTool.INSPECT) return

    // Highlight selected hole contour.
    appState.selectedHole?.let { hi ->
        rings.getOrNull(hi)?.let { hole ->
            drawPath(Geometry.composePath(listOf(hole)), Color(0xFFE91E63), style = Stroke(width = 2.4f * inv))
        }
    }

    // Highlight selected shapes on every layer + dashed bounding box + corner resize handle.
    if (appState.selection.isNotEmpty()) {
        val selectedRings = DocumentCommands.grouped(state, appState.selection).flatMap { (id, roots) ->
            val all = state.layer(id)!!.rings
            roots.flatMap { shapeDescendants(all, it) }.map { all[it] }
        }
        val outline = Geometry.composePath(selectedRings)
        // A light halo keeps the highlight visible on artwork of any color.
        drawPath(outline, Color.White.copy(alpha = 0.85f), style = Stroke(width = 4f * inv))
        drawPath(outline, colors.accent, style = Stroke(width = 2.0f * inv))
        if (appState.editTool == EditTool.SHAPE) {
            Bounds.unionAll(selectedRings.map { it.ringBounds() })?.let { b ->
                val dash = PathEffect.dashPathEffect(floatArrayOf(5f * inv, 4f * inv))
                drawRect(
                    color = colors.accent,
                    topLeft = Offset(b.minX.toFloat(), b.minY.toFloat()),
                    size = androidx.compose.ui.geometry.Size(b.width.toFloat(), b.height.toFloat()),
                    style = Stroke(width = 1.4f * inv, pathEffect = dash)
                )
                // Corner resize handle
                val hs = 6f * inv
                val cx = b.maxX.toFloat()
                val cy = b.maxY.toFloat()
                drawRect(Color.White, Offset(cx - hs, cy - hs), androidx.compose.ui.geometry.Size(hs * 2, hs * 2))
                drawRect(colors.accent, Offset(cx - hs, cy - hs), androidx.compose.ui.geometry.Size(hs * 2, hs * 2), style = Stroke(width = 1.5f * inv))
            }
        }
    }

    // Node editing overlay: ONLY for selected geometry to avoid cluttering complex artwork.
    if (appState.editTool == EditTool.NODE) {
        val visibleRings = appState.visibleRingIndicesForNodeEdit()
        for (ri in visibleRings) {
            val ring = rings.getOrNull(ri) ?: continue
            val segs = ring.toSegments()
            // Highlight selected segment
            appState.selectedSegment?.let { (sr, ss) ->
                if (sr == ri && ss in segs.indices) {
                    val s = segs[ss]
                    val p = androidx.compose.ui.graphics.Path().apply {
                        moveTo(s.a.x.toFloat(), s.a.y.toFloat())
                        val c1 = s.c1
                        val c2 = s.c2
                        if (c1 != null && c2 != null) {
                            cubicTo(c1.x.toFloat(), c1.y.toFloat(), c2.x.toFloat(), c2.y.toFloat(), s.b.x.toFloat(), s.b.y.toFloat())
                        } else {
                            lineTo(s.b.x.toFloat(), s.b.y.toFloat())
                        }
                    }
                    drawPath(p, Color(0xFFFF5722), style = Stroke(width = 3.0f * inv))
                }
            }
            // Control handles for selected anchors
            for (ai in segs.indices) {
                val ref = AnchorRef(ri, ai)
                val isSelected = ref in appState.selectedAnchors
                val prev = segs[(ai - 1 + segs.size) % segs.size]
                val next = segs[ai]
                val anchor = Offset(next.a.x.toFloat(), next.a.y.toFloat())
                if (isSelected) {
                    next.c1?.let { h ->
                        val ho = Offset(h.x.toFloat(), h.y.toFloat())
                        drawLine(colors.accent.copy(alpha = 0.8f), anchor, ho, strokeWidth = 1.2f * inv)
                        drawCircle(Color.White, radius = 4f * inv, center = ho)
                        drawCircle(colors.accent, radius = 4f * inv, center = ho, style = Stroke(width = 1.5f * inv))
                    }
                    prev.c2?.let { h ->
                        val ho = Offset(h.x.toFloat(), h.y.toFloat())
                        drawLine(colors.accent.copy(alpha = 0.8f), anchor, ho, strokeWidth = 1.2f * inv)
                        drawCircle(Color.White, radius = 4f * inv, center = ho)
                        drawCircle(colors.accent, radius = 4f * inv, center = ho, style = Stroke(width = 1.5f * inv))
                    }
                }
                val smooth = detectAnchorMode(ring, ai) == AnchorMode.SMOOTH
                val r = if (isSelected) 4.8f * inv else 3.4f * inv
                val fill = if (isSelected) colors.accent else Color.White
                if (smooth) {
                    drawCircle(fill, radius = r, center = anchor)
                    drawCircle(colors.accent, radius = r, center = anchor, style = Stroke(width = 1.3f * inv))
                } else {
                    drawRect(fill, Offset(anchor.x - r, anchor.y - r), androidx.compose.ui.geometry.Size(r * 2, r * 2))
                    drawRect(colors.accent, Offset(anchor.x - r, anchor.y - r), androidx.compose.ui.geometry.Size(r * 2, r * 2), style = Stroke(width = 1.3f * inv))
                }
            }
        }
    }
}

/** Node positions of the previewed result, so that the effect on editability is visible. */
private fun DrawScope.drawRefineNodes(appState: AppState, state: EditState, inv: Float, colors: DrawingColors) {
    val refine = appState.refine
    if (refine.tool == null || !refine.showNodes) return
    val layers = if (refine.scope == RefineScope.DOCUMENT) state.layers.filter { !it.locked }.map { it.id }.toSet()
        else if (refine.scope == RefineScope.LAYERS) appState.selectedLayers else null
    val points = ArrayList<Offset>()
    fun add(ring: dev.ghosticus.vectorlayers.core.Ring) = ring.toSegments().mapTo(points) { Offset(it.a.x.toFloat(), it.a.y.toFloat()) }
    if (layers != null) state.layers.forEach { l -> if (l.id in layers) l.rings.forEach(::add) }
    else DocumentCommands.grouped(state, appState.selection).forEach { (id, roots) ->
        val rings = state.layer(id)!!.rings
        roots.flatMap { shapeDescendants(rings, it) }.forEach { add(rings[it]) }
    }
    drawPoints(points, androidx.compose.ui.graphics.PointMode.Points, Color.White, strokeWidth = 6f * inv, cap = androidx.compose.ui.graphics.StrokeCap.Round)
    drawPoints(points, androidx.compose.ui.graphics.PointMode.Points, colors.accent, strokeWidth = 4f * inv, cap = androidx.compose.ui.graphics.StrokeCap.Round)
}

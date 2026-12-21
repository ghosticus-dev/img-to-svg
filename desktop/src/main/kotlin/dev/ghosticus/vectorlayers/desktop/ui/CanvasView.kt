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
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import dev.ghosticus.vectorlayers.core.project.EditableLayer
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.desktop.ViewMode
import dev.ghosticus.vectorlayers.desktop.platform.PathCache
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

    internal fun resized(width: Int, height: Int) {
        val oldW = viewWidth
        val oldH = viewHeight
        viewWidth = width
        viewHeight = height
        if (oldW == 0 || scale == 0f || fitted) fit() else {
            ox += (width - oldW) / 2f
            oy += (height - oldH) / 2f
        }
    }

    fun toImage(p: Offset) = Offset((p.x - ox) / scale, (p.y - oy) / scale)
    val percent get() = (scale * 100).toInt()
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
    onClick: ((Int, Int) -> Unit)? = null,
    draw: DrawScope.(scale: Float) -> Unit
) {
    LaunchedEffect(contentWidth, contentHeight) { state.setContent(contentWidth, contentHeight) }
    var dragging by remember { mutableStateOf(false) }
    val click by rememberUpdatedState(onClick)
    val bounds by rememberUpdatedState(IntSize(contentWidth, contentHeight))
    Box(modifier.clipToBounds().onSizeChanged { state.resized(it.width, it.height) }) {
        Canvas(
            Modifier.matchParentSize()
                .semantics { contentDescription = description }
                .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(
                    if (sampling) Cursor.CROSSHAIR_CURSOR else if (dragging) Cursor.MOVE_CURSOR else Cursor.DEFAULT_CURSOR)))
                .pointerInput(state) {
                    awaitPointerEventScope {
                        var down: Offset? = null
                        var last: Offset? = null
                        var moved = false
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
                                    }
                                }
                                PointerEventType.Move -> {
                                    state.cursor = if (state.scale > 0f) state.toImage(pos) else null
                                    val from = last
                                    if (down != null && from != null) {
                                        if (!moved && (pos - down).getDistance() > 3f) { moved = true; dragging = true }
                                        if (moved) { state.pan(pos.x - from.x, pos.y - from.y); last = pos }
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
    compare: Float, outlineBase: Boolean, scale: Float, colors: DrawingColors
) {
    val w = project.source.width.toFloat()
    val h = project.source.height.toFloat()
    fun fill(layer: EditableLayer, alpha: Float = 1f) = drawPath(paths.get(layer.rings), layer.rgb.toColor().copy(alpha = alpha))
    fun vectors() = project.state.layers.forEach { if (it.visible) fill(it) }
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
            project.state.layers.forEach { if (it.id != selectedId && it.visible) fill(it, 0.12f) }
            project.state.layer(selectedId ?: "")?.let { fill(it) }
        }
        ViewMode.OUTLINES -> {
            val stroke = Stroke(width = 1.1f / scale)
            project.state.layers.forEach { layer ->
                if (layer.visible && layer.id != selectedId) drawPath(paths.get(layer.rings), colors.ink.copy(alpha = 0.7f), style = stroke)
            }
            project.state.layer(selectedId ?: "")?.let { drawPath(paths.get(it.rings), colors.accent, style = Stroke(width = 2.2f / scale)) }
        }
    }
    // The backing silhouette's cut line, dashed, so it can be told apart from color layers in any view.
    val base = project.state.backing
    if (outlineBase && base != null && mode != ViewMode.ORIGINAL) {
        drawPath(paths.get(base.rings), colors.base, style = Stroke(width = 1.6f / scale,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f / scale, 4f / scale))))
    }
}

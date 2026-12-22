package dev.ghosticus.vectorlayers.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.PixelRect
import dev.ghosticus.vectorlayers.core.edit.AnchorMode
import dev.ghosticus.vectorlayers.core.edit.BooleanOps
import dev.ghosticus.vectorlayers.core.edit.DocumentCommands
import dev.ghosticus.vectorlayers.core.edit.isCubic
import dev.ghosticus.vectorlayers.core.edit.toSegments
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.core.workflow.BackgroundChoice
import dev.ghosticus.vectorlayers.core.workflow.ConversionProgress
import dev.ghosticus.vectorlayers.desktop.AppState
import dev.ghosticus.vectorlayers.desktop.EditTool
import dev.ghosticus.vectorlayers.desktop.RefineScope
import dev.ghosticus.vectorlayers.desktop.RefineTool
import dev.ghosticus.vectorlayers.desktop.SaveStatus
import dev.ghosticus.vectorlayers.desktop.StagedImage
import dev.ghosticus.vectorlayers.desktop.UiDialog
import dev.ghosticus.vectorlayers.desktop.ViewMode
import java.util.Locale
import kotlin.math.roundToInt

private val SidePanel = 340.dp
private val LayerPanel = 320.dp

/**
 * The editing workspace: settings or export on the left, the large canvas in the middle and
 * layers (or image facts) on the right, with a toolbar above and a status bar below.
 */
@Composable
fun Workspace(state: AppState) {
    val image = state.staged
    val project = state.project
    Column(Modifier.fillMaxSize()) {
        TopBar(state, project, image)
        HorizontalDivider()
        Row(Modifier.weight(1f).fillMaxWidth()) {
            val panel = MaterialTheme.colorScheme.surfaceContainerLow
            when {
                image != null -> {
                    if (state.sidePanelOpen) {
                        SettingsPanel(state, image, Modifier.width(SidePanel).fillMaxHeight().background(panel))
                        VerticalDivider()
                    }
                    Box(Modifier.weight(1f).fillMaxHeight()) { SourceCanvas(state, image) }
                    VerticalDivider()
                    ImageInfoPanel(image, Modifier.width(LayerPanel).fillMaxHeight().background(panel))
                }
                project != null -> {
                    if (state.sidePanelOpen) {
                        ProjectPanel(state, project, Modifier.width(SidePanel).fillMaxHeight().background(panel))
                        VerticalDivider()
                    }
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        ToolModeStrip(state, project)
                        HorizontalDivider()
                        if (state.editTool != EditTool.INSPECT) {
                            EditorToolbar(state, project)
                            HorizontalDivider()
                        }
                        if (state.backingWarnings.isNotEmpty()) {
                            BackingWarningBanner(state, project)
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            ProjectCanvas(state, project)
                            if (state.refine.tool != null) RefinePanel(state, project, Modifier.align(Alignment.TopEnd).padding(12.dp))
                        }
                        if (state.viewMode == ViewMode.COMPARE) CompareSlider(state)
                    }
                    VerticalDivider()
                    LayersPanel(state, project, Modifier.width(LayerPanel).fillMaxHeight().background(panel))
                }
                state.importing || state.opening -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(12.dp))
                        Text(if (state.importing) "Opening image…" else "Opening project…")
                    }
                }
                else -> ImportProblem(state)
            }
        }
        HorizontalDivider()
        StatusBar(state, project, image)
    }
}

@Composable
private fun TopBar(state: AppState, project: Project?, image: StagedImage?) {
    Row(Modifier.fillMaxWidth().height(52.dp).background(MaterialTheme.colorScheme.surface).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        ToolButton(Icons.Home, "Back to projects", "$primaryKey+W") { state.goToLibrary() }
        if (project != null || image != null) ToolButton(if (state.sidePanelOpen) Icons.PanelClose else Icons.PanelOpen,
            if (state.sidePanelOpen) "Collapse side panel" else "Expand side panel", "$primaryKey+\\") { state.toggleSidePanel() }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.widthIn(max = 230.dp)) {
            val title = project?.name ?: image?.let { state.options.name.ifBlank { it.source.suggestedName } } ?: "New project"
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = if (project != null) Modifier.clickable { state.dialog = UiDialog.RenameProject } else Modifier)
            Text(when {
                image != null && state.regenerating != null -> "Convert again · not converted yet"
                image != null -> "New project · not converted yet"
                project != null -> saveText(state.saveStatus)
                else -> ""
            }, style = MaterialTheme.typography.labelSmall,
                color = if (state.saveStatus == SaveStatus.FAILED && image == null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        if (project != null && image == null) {
            ToolButton(Icons.Undo, "Undo", "$primaryKey+Z", enabled = state.canUndo) { state.undo() }
            ToolButton(Icons.Redo, "Redo", redoKeys, enabled = state.canRedo) { state.redo() }
            VerticalDivider(Modifier.height(24.dp).padding(horizontal = 6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                ViewMode.entries.forEachIndexed { i, mode ->
                    Tip("${mode.help}  (${i + 1})") {
                        FilterChip(selected = state.viewMode == mode, onClick = { state.viewMode = mode },
                            label = { Text(mode.label, style = MaterialTheme.typography.labelSmall) })
                    }
                }
            }
            Spacer(Modifier.width(4.dp))
            if (project.state.backing != null)
                ToolButton(Icons.Base, if (state.outlineBase) "Hide base silhouette outline" else "Outline the base silhouette", "B",
                    selected = state.outlineBase) { state.outlineBase = !state.outlineBase }
        }
        Spacer(Modifier.weight(1f))
        if (project != null || image != null) {
            ToolButton(Icons.ZoomOut, "Zoom out", "$primaryKey+−") { state.canvas.zoomBy(1 / 1.25f) }
            Text("${state.canvas.percent}%", style = Mono, modifier = Modifier.width(46.dp).semantics { contentDescription = "Zoom" })
            ToolButton(Icons.ZoomIn, "Zoom in", "$primaryKey+=") { state.canvas.zoomBy(1.25f) }
            ToolButton(Icons.Fit, "Fit to view", "$primaryKey+0", selected = state.canvas.fitted) { state.canvas.fit() }
            ToolButton(Icons.Actual, "Actual pixels (100%)", "$primaryKey+1") { state.canvas.actualSize() }
        }
        Spacer(Modifier.width(4.dp))
        ToolButton(Icons.Keyboard, "Keyboard shortcuts", "F1") { state.dialog = UiDialog.Shortcuts }
        if (project != null && image == null) {
            Spacer(Modifier.width(4.dp))
            Button(onClick = { state.export() }, enabled = !state.exporting) { IconLabel(Icons.Export, "Export…") }
        }
    }
}

private fun saveText(status: SaveStatus) = when (status) {
    SaveStatus.SAVED -> "All changes saved"
    SaveStatus.PENDING -> "Saving…"
    SaveStatus.FAILED -> "Not saved: changes could not be written"
}

@Composable
private fun SourceCanvas(state: AppState, image: StagedImage) {
    val sampling = state.options.background == BackgroundChoice.MANUAL
    val progress by state.progress.collectAsState()
    val tools = state.sourceTools
    val o = state.options
    LaunchedEffect(image, tools.showBackground, o.background, o.manualRgb, o.backgroundTolerance, o.alphaThreshold, o.region) { tools.computeBackground() }
    val accent = MaterialTheme.colorScheme.primary
    Box(Modifier.fillMaxSize()) {
        ZoomCanvas(state.canvas, image.source.width, image.source.height, "Imported image ${image.source.displayName}",
            MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxSize(), sampling = sampling && !tools.choosingArea,
            dragger = tools, onClick = if (sampling) { x, y -> state.pickBackground(x, y) } else null) { scale ->
            val bitmap = image.preview
            val whole = IntSize(bitmap.width, bitmap.height)
            drawImage(bitmap, IntOffset.Zero, whole, IntOffset.Zero, whole,
                filterQuality = if (scale >= 2f) androidx.compose.ui.graphics.FilterQuality.None else androidx.compose.ui.graphics.FilterQuality.Low)
            tools.background?.overlay?.takeIf { tools.showBackground }?.let {
                val area = o.region ?: PixelRect(0, 0, maxOf(whole.width, PixelRect.MIN_SIDE), maxOf(whole.height, PixelRect.MIN_SIDE))
                clipRect(area.x.toFloat(), area.y.toFloat(), (area.x + area.width).toFloat(), (area.y + area.height).toFloat()) {
                    drawImage(it, IntOffset.Zero, IntSize(it.width, it.height), IntOffset.Zero, whole, filterQuality = androidx.compose.ui.graphics.FilterQuality.None)
                }
            }
            o.region?.let { drawArea(it, whole, scale, accent, handles = tools.choosingArea) }
        }
        val message = when {
            tools.choosingArea && o.region == null -> "Drag on the image to choose the area to convert"
            sampling -> "Click the background color to remove"
            else -> null
        }
        if (message != null) Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.inverseSurface,
            modifier = Modifier.align(Alignment.TopCenter).padding(12.dp)) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (tools.choosingArea && o.region == null) Icons.Fit else Icons.Dropper, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.inverseOnSurface)
                Spacer(Modifier.width(8.dp))
                Text(message, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.inverseOnSurface)
            }
        }
        progress?.let { ConvertingOverlay(it) { state.cancelConversion() } }
    }
}

/** Dims what will not be converted and outlines the area, with handles while it can be adjusted. */
private fun DrawScope.drawArea(area: PixelRect, whole: IntSize, scale: Float, accent: Color, handles: Boolean) {
    val x0 = area.x.toFloat(); val y0 = area.y.toFloat()
    val x1 = x0 + area.width; val y1 = y0 + area.height
    val w = whole.width.toFloat(); val h = whole.height.toFloat()
    val dim = Color.Black.copy(alpha = 0.5f)
    drawRect(dim, Offset.Zero, Size(w, y0))
    drawRect(dim, Offset(0f, y1), Size(w, h - y1))
    drawRect(dim, Offset(0f, y0), Size(x0, y1 - y0))
    drawRect(dim, Offset(x1, y0), Size(w - x1, y1 - y0))
    drawRect(Color.White, Offset(x0, y0), Size(x1 - x0, y1 - y0), style = Stroke(3.2f / scale))
    drawRect(accent, Offset(x0, y0), Size(x1 - x0, y1 - y0), style = Stroke(1.6f / scale))
    if (!handles) return
    val r = 4.5f / scale
    for (x in listOf(x0, (x0 + x1) / 2, x1)) for (y in listOf(y0, (y0 + y1) / 2, y1)) {
        if (x == (x0 + x1) / 2 && y == (y0 + y1) / 2) continue
        drawRect(Color.White, Offset(x - r, y - r), Size(2 * r, 2 * r))
        drawRect(accent, Offset(x - r, y - r), Size(2 * r, 2 * r), style = Stroke(1.4f / scale))
    }
}

@Composable
private fun ProjectCanvas(state: AppState, project: Project) {
    val colors = DrawingColors(MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)
    InteractiveProjectCanvas(state, project, colors, MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxSize())
}

@Composable
private fun ToolModeStrip(state: AppState, project: Project) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("Tool", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        EditTool.entries.forEach { tool ->
            FilterChip(
                selected = state.editTool == tool,
                onClick = { state.setTool(tool) },
                label = { Text(tool.label, style = MaterialTheme.typography.labelMedium) }
            )
        }
        VerticalDivider(Modifier.height(20.dp).padding(horizontal = 4.dp))
        Text("Refine", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        RefineTool.entries.forEach { tool ->
            Tip(tool.help) {
                FilterChip(selected = state.refine.tool == tool, label = { Text(tool.label + "…", style = MaterialTheme.typography.labelMedium) },
                    onClick = { if (state.refine.tool == tool) state.refine.close() else state.refine.open(tool) })
            }
        }
        Spacer(Modifier.weight(1f))
        if (project.state.backing?.locked == true) {
            Text("Base locked", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

@Composable
private fun BackingWarningBanner(state: AppState, project: Project) {
    val backing = project.state.backing
    Row(
        Modifier.fillMaxWidth().background(Color(0xFFFFF3E0)).padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Warning, null, Modifier.size(16.dp), tint = Color(0xFFE65100))
        Spacer(Modifier.width(8.dp))
        Text(state.backingWarnings.first().message, style = MaterialTheme.typography.bodySmall, color = Color(0xFF4E342E), modifier = Modifier.weight(1f))
        if (backing != null && !backing.locked) {
            TextButton(onClick = { state.regenerateBacking() }) { Text("Regenerate Base") }
        }
    }
}

@Composable
private fun EditorToolbar(state: AppState, project: Project) {
    val layer = state.selectedLayerId?.let { project.state.layer(it) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        // One row of constant height: a toolbar that wrapped would move the artwork in the middle of a drag.
        Row(
            Modifier.fillMaxWidth().height(44.dp).horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            when (state.editTool) {
                EditTool.SHAPE -> {
                    SelectionLabel(state, project, "Click a shape. $primaryKey+click adds, Shift+drag selects an area")
                    SelectionActions(state, project)
                    if (state.selectedHole != null && layer?.locked == false) {
                        Button(onClick = { state.fillSelectedHole() }) { Text("Fill Hole") }
                    }
                    if (layer != null && !layer.locked) {
                        val fragCount = remember(layer.rings, state.fragmentThresholdPx2) { BooleanOps.findSmallFragments(layer.rings, state.fragmentThresholdPx2).size }
                        FilterChip(
                            selected = state.previewFragments,
                            onClick = { state.previewFragments = !state.previewFragments },
                            label = { Text("Fragments ($fragCount)", style = MaterialTheme.typography.labelSmall) }
                        )
                        if (fragCount > 0) {
                            TextButton(onClick = { state.cleanupFragments() }) { Text("Clean up") }
                        }
                    }
                }
                EditTool.AREA -> {
                    Tip("Draw a rectangle around shapes") { ToolChip("Rectangle", !state.areaLasso) { state.areaLasso = false } }
                    Tip("Draw freely around shapes") { ToolChip("Lasso", state.areaLasso) { state.areaLasso = true } }
                    Tip("Off: only shapes that lie wholly inside. On: also shapes that cross or touch the area") {
                        ToolChip("Touching", state.areaIntersecting) { state.areaIntersecting = !state.areaIntersecting }
                    }
                    Tip("Off: only the layers selected in the list") { ToolChip("All layers", state.areaAllLayers) { state.areaAllLayers = !state.areaAllLayers } }
                    SelectionLabel(state, project, "Drag to select. Shift adds, Alt removes")
                    SelectionActions(state, project)
                }
                EditTool.NODE -> {
                    val locked = layer?.locked == true
                    val anchorCount = state.selectedAnchors.size
                    val seg = state.selectedSegment
                    Text(
                        when {
                            layer == null -> "Select a layer"
                            locked -> "“${layer.name}” is locked"
                            anchorCount > 0 -> "$anchorCount anchor${if (anchorCount == 1) "" else "s"}"
                            seg != null -> "Segment selected"
                            else -> "Select anchor or double-click edge"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!locked && layer != null) {
                        if (seg != null) {
                            val isCubic = layer.rings.getOrNull(seg.first)?.toSegments()?.getOrNull(seg.second)?.isCubic == true
                            SmallButton("Insert Node") { state.insertAnchorOnSelectedSegment(0.5) }
                            SmallButton(if (isCubic) "To Line" else "To Curve") { state.convertSelectedSegment(!isCubic) }
                        }
                        if (anchorCount > 0) {
                            SmallButton("Smooth") { state.convertSelectedAnchorMode(AnchorMode.SMOOTH) }
                            SmallButton("Corner") { state.convertSelectedAnchorMode(AnchorMode.CORNER) }
                            SmallButton("Delete Node") { state.deleteSelectedAnchors() }
                        }
                        if (state.projectLayerMode() == LayerMode.SEPARATED) {
                            FilterChip(
                                selected = state.linkSharedBoundaries,
                                onClick = { state.linkSharedBoundaries = !state.linkSharedBoundaries },
                                label = { Text("Link boundaries", style = MaterialTheme.typography.labelSmall) }
                            )
                        }
                    }
                }
                EditTool.INSPECT -> Unit
            }
        }
    }
}

@Composable
private fun ToolChip(label: String, selected: Boolean, onClick: () -> Unit) =
    FilterChip(selected = selected, onClick = onClick, label = { Text(label, style = MaterialTheme.typography.labelSmall) })

@Composable
private fun SelectionLabel(state: AppState, project: Project, empty: String) {
    val byLayer = DocumentCommands.grouped(project.state, state.selection)
    val count = byLayer.values.sumOf { it.size }
    val layer = state.selectedLayerId?.let { project.state.layer(it) }
    Text(when {
        state.selectedHole != null -> "Hole #${state.selectedHole!! + 1}" + if (layer?.locked == true) " · “${layer.name}” is locked" else ""
        count == 0 -> empty
        else -> "$count shape${if (count == 1) "" else "s"}" + if (byLayer.size > 1) " on ${byLayer.size} layers" else ""
    }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** What can be done with the selected shapes, from however many layers they come. */
@Composable
private fun SelectionActions(state: AppState, project: Project) {
    if (state.selection.isEmpty()) return
    val sources = project.state.layers.filter { l -> state.selection.any { it.layerId == l.id } }
    sources.firstOrNull { it.locked }?.let {
        Text("“${it.name}” is locked", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
        TextButton(onClick = { state.clearSelection() }) { Text("Clear") }
        return
    }
    var moveMenu by remember { mutableStateOf(false) }
    if (sources.none { it.isBacking }) Box {
        SmallButton("Move to layer…") { moveMenu = true }
        DropdownMenu(expanded = moveMenu, onDismissRequest = { moveMenu = false }) {
            DropdownMenuItem(text = { Text("New layer…") }, leadingIcon = { Icon(Icons.Add, null, Modifier.size(18.dp)) }, onClick = {
                moveMenu = false
                state.dialog = UiDialog.NewLayerFromSelection
            })
            HorizontalDivider()
            // Only layers that can receive shapes: not the base, and not the one they are all on already.
            project.state.layers.asReversed().filter { !it.isBacking && sources.singleOrNull()?.id != it.id }.forEach { target ->
                DropdownMenuItem(text = { Text(target.name + if (target.locked) " (locked)" else "") }, enabled = !target.locked,
                    leadingIcon = { Swatch(target.rgb, size = 18.dp) }, onClick = {
                        moveMenu = false
                        state.moveSelectedShapesToLayer(target.id)
                    })
            }
        }
    }
    if (state.selection.size >= 2 && sources.size == 1) {
        SmallButton("Union") { state.unionSelectedShapes() }
        SmallButton("Subtract") { state.subtractSelectedShapes() }
    }
    SmallButton("Delete") { state.deleteSelectedShapes() }
    SmallButton("Clear", "Clear the selection") { state.clearSelection() }
    SmallButton("←", "Nudge left") { state.moveSelectedShapesBy(-1.0, 0.0) }
    SmallButton("→", "Nudge right") { state.moveSelectedShapesBy(1.0, 0.0) }
    SmallButton("↑", "Nudge up") { state.moveSelectedShapesBy(0.0, -1.0) }
    SmallButton("↓", "Nudge down") { state.moveSelectedShapesBy(0.0, 1.0) }
    SmallButton("90%", "Scale to 90%") { state.resizeSelectedShapes(0.9, 0.9) }
    SmallButton("110%", "Scale to 110%") { state.resizeSelectedShapes(1.1, 1.1) }
}

@Composable
private fun SmallButton(label: String, description: String? = null, onClick: () -> Unit) {
    val button = @Composable {
        OutlinedButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.height(32.dp).widthIn(min = 36.dp)
            .semantics { if (description != null) contentDescription = description }) { Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1) }
    }
    if (description != null) Tip(description, button) else button()
}

/** Settings, node counts and apply for Simplify, Smooth and Round; the canvas shows the result live. */
@Composable
private fun RefinePanel(state: AppState, project: Project, modifier: Modifier) {
    val r = state.refine
    val tool = r.tool ?: return
    LaunchedEffect(tool, r.request, project.state, state.selection, state.selectedLayers, state.selectedAnchors, r.scope, r.tolerance, r.strength, r.keepCorners, r.radius, r.joined) { r.compute() }
    Card(modifier.width(300.dp)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${tool.label} paths", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                ToolButton(Icons.Close, "Close without applying", "Esc") { r.close() }
            }
            Hint(tool.help)
            Spacer(Modifier.height(8.dp))
            Segmented(RefineScope.entries.toList(), r.scope, { it.label }, { r.scope = it })
            when (tool) {
                RefineTool.SIMPLIFY -> LabeledSlider("Strength", r.tolerance.toFloat(), 0.1f..5f, { "%.1f px".format(Locale.ROOT, it) }, { r.tolerance = (it * 10).roundToInt() / 10.0 })
                RefineTool.SMOOTH -> {
                    LabeledSlider("Strength", r.strength.toFloat(), 0.05f..1f, { "%.0f%%".format(Locale.ROOT, it * 100) }, { r.strength = (it * 20).roundToInt() / 20.0 })
                    CheckRow("Keep sharp corners", r.keepCorners) { r.keepCorners = it }
                }
                RefineTool.ROUND -> {
                    LabeledSlider("Radius", r.radius.toFloat(), 0.5f..40f, { "%.1f px".format(Locale.ROOT, it) }, { r.radius = (it * 2).roundToInt() / 2.0 })
                    Hint(if (r.pickedCorners > 0) "Rounds the ${r.pickedCorners} selected node${if (r.pickedCorners == 1) "" else "s"}."
                        else "Rounds every sharp corner. Pick nodes with the Node tool to round only those.")
                }
            }
            CheckRow("Keep neighbors joined", r.joined, "Edges shared with other colors change on both sides, so no gap opens. Off changes only the chosen shapes.") { r.joined = it }
            CheckRow("Preview", r.showPreview, "Turn off to compare with the current artwork") { r.showPreview = it }
            CheckRow("Show nodes", r.showNodes) { r.showNodes = it }
            Spacer(Modifier.height(6.dp))
            val result = r.result
            Text(when {
                r.problem != null -> r.problem!!
                result == null -> "Calculating…"
                result.changedContours == 0 -> "Nothing changes at this setting."
                else -> {
                    val percent = if (result.nodesBefore == 0) 0 else ((result.nodesAfter - result.nodesBefore) * 100.0 / result.nodesBefore).roundToInt()
                    "%,d → %,d nodes".format(Locale.ROOT, result.nodesBefore, result.nodesAfter) + if (percent == 0) "" else " (%+d%%)".format(percent)
                }
            }, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.semantics { contentDescription = "Refine result" })
            if (result != null && result.limited > 0) Hint("${result.limited} contour${if (result.limited == 1) " was" else "s were"} changed less, to avoid crossing lines.")
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { r.close() }) { Text("Cancel") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { r.apply() }, enabled = result != null && result.changedContours > 0) { Text("Apply") }
            }
        }
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, help: String? = null, onChange: (Boolean) -> Unit) {
    val row = @Composable {
        Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked, onCheckedChange = null)
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (help != null) Tip(help, row) else row()
}

@Composable
private fun CompareSlider(state: AppState) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Original", style = MaterialTheme.typography.labelMedium)
        Slider(value = state.compareFraction, onValueChange = { state.compareFraction = it },
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp).semantics { contentDescription = "Comparison divider" })
        Text("Vector", style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun ConvertingOverlay(progress: ConversionProgress, onCancel: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.3f)), contentAlignment = Alignment.Center) {
        Card(Modifier.padding(32.dp).widthIn(min = 360.dp, max = 440.dp)) {
            Column(Modifier.padding(24.dp)) {
                Text("Converting", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(6.dp))
                Text(progress.stage, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(14.dp))
                LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Text("The project is saved automatically when conversion finishes.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onCancel, enabled = !progress.cancelling) { Text(if (progress.cancelling) "Canceling…" else "Cancel  (Esc)") }
                }
            }
        }
    }
}

@Composable
private fun ImportProblem(state: AppState) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 480.dp).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Warning, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(12.dp))
            Text("This image can’t be used", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text(state.importError ?: "No image selected.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(20.dp))
            Row {
                TextButton(onClick = { state.goToLibrary() }) { Text("Back to projects") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { state.openImageDialog() }) { IconLabel(Icons.Image, "Choose another image…") }
            }
        }
    }
}

@Composable
private fun StatusBar(state: AppState, project: Project?, image: StagedImage?) {
    Row(Modifier.fillMaxWidth().height(26.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        val style = MaterialTheme.typography.labelSmall
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        val w = project?.source?.width ?: image?.source?.width
        val h = project?.source?.height ?: image?.source?.height
        if (w != null && h != null) Text("$w × $h px", style = style, color = muted)
        state.canvas.cursor?.let { c ->
            if (w != null && h != null && c.x >= 0 && c.y >= 0 && c.x < w && c.y < h) {
                val px = c.x.toInt(); val py = c.y.toInt()
                val rgb = image?.source?.pixel(px, py)
                Text("x ${px}  y ${py}" + (rgb?.let { "  ${(it and 0xffffff).hex()}  α ${it ushr 24}" } ?: ""), style = Mono.copy(fontSize = style.fontSize), color = muted)
            }
        }
        if (project != null) {
            Text("${project.state.layers.size} layers · ${project.state.layers.sumOf { l -> l.rings.sumOf { it.anchorCount } }} nodes", style = style, color = muted)
            if (state.selection.isNotEmpty()) Text("${state.selection.size} selected", style = style, color = MaterialTheme.colorScheme.primary)
            Text(project.original.settings.let { "${presetLabel(it.preset)} · ${modeLabel(it.layerMode)}" }, style = style, color = muted)
        }
        state.lastConversion?.let {
            if (project != null) Text(String.format(Locale.ROOT, "Converted in %.2f s, peak heap %.0f MB", it.millis / 1000.0, it.peakHeapMb), style = style, color = muted)
        }
        Spacer(Modifier.weight(1f))
        Text("Zoom ${state.canvas.percent}%", style = style, color = muted)
        Text("Data: ${state.env.dataDir}", style = style, color = MaterialTheme.colorScheme.outline, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 360.dp))
    }
}

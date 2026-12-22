package dev.ghosticus.vectorlayers.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ghosticus.vectorlayers.core.edit.ShapeRef
import dev.ghosticus.vectorlayers.core.edit.shapesOf
import dev.ghosticus.vectorlayers.core.project.EditableLayer
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.desktop.AppState
import dev.ghosticus.vectorlayers.desktop.EditTool
import dev.ghosticus.vectorlayers.desktop.UiDialog
import dev.ghosticus.vectorlayers.desktop.ViewMode

/**
 * The layer stack, top layer first. The base silhouette sits apart at the bottom with its own
 * label and a dashed swatch outline matching the canvas, so it is always recognizable.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LayersPanel(state: AppState, project: Project, modifier: Modifier = Modifier) {
    val layers = project.state.layers
    val colors = layers.filter { !it.isBacking }.asReversed()
    val base = project.state.backing
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Layers", style = MaterialTheme.typography.titleMedium)
                Text("${layers.count { it.visible }} of ${layers.size} visible · top layer first", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp).padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val selected = state.selectedLayerId?.let { project.state.layer(it) }
            val several = state.selectedLayers.size > 1
            ToolButton(Icons.Add, "New layer", "$primaryKey+Shift+N") { state.dialog = UiDialog.NewLayer }
            ToolButton(Icons.Merge, "Merge selected layers", "$primaryKey+Shift+M", enabled = several) { state.dialog = UiDialog.MergeLayers }
            ToolButton(Icons.Up, "Move layer up", "Alt+↑", enabled = selected != null && !selected.isBacking && !several) { state.moveLayer(1) }
            ToolButton(Icons.Down, "Move layer down", "Alt+↓", enabled = selected != null && !selected.isBacking && !several) { state.moveLayer(-1) }
            ToolButton(Icons.Delete, if (several) "Delete ${state.selectedLayers.size} layers" else "Delete layer", enabled = selected != null) { state.deleteSelectedLayers() }
            Spacer(Modifier.weight(1f))
            if (several) Text("${state.selectedLayers.size} selected", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
        HorizontalDivider()
        val listState = rememberLazyListState()
        // Selecting on the canvas brings the layer into view here.
        LaunchedEffect(state.selectedLayerId) {
            val at = colors.indexOfFirst { it.id == state.selectedLayerId }
            if (at >= 0 && listState.layoutInfo.visibleItemsInfo.none { it.index == at }) listState.animateScrollToItem(at)
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState) {
            items(colors, key = { it.id }) { layer -> LayerRow(state, project, layer) }
        }
        val selected = state.selectedLayerId?.let { project.state.layer(it) }
        if (state.editTool != EditTool.INSPECT && selected != null && selected.rings.isNotEmpty()) {
            HorizontalDivider()
            ShapeList(state, selected)
        }
        if (base != null) {
            Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                HorizontalDivider()
                Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("BACKING", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.weight(1f))
                    TextButton(onClick = { state.regenerateBacking() }, enabled = !base.locked) {
                        Text("Regenerate", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(onClick = { state.showBaseAlone() }) { Text("Show alone", style = MaterialTheme.typography.labelMedium) }
                }
                LayerRow(state, project, base)
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { state.dialog = UiDialog.ConfirmReset }) { IconLabel(Icons.Reset, "Reset to original") }
            TextButton(onClick = { state.export(state.selectedLayerId) }, enabled = state.selectedLayerId != null && !state.exporting) {
                IconLabel(Icons.Export, "Export layer…")
            }
        }
    }
}

/** Shapes and holes of the active layer. Clicks select on the canvas too, and the other way round. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ShapeList(state: AppState, layer: EditableLayer) {
    val shapes = remember(layer.rings) { shapesOf(layer.rings) }
    val rows = remember(layer.rings) {
        val holes = layer.rings.indices.filter { layer.rings[it].hole }.groupBy { layer.rings[it].parent }
        shapes.flatMap { s -> listOf(s to null) + holes[s.rootIndex].orEmpty().map { s to it } }
    }
    val order = remember(layer.rings) { shapes.map { ShapeRef(layer.id, it.rootIndex) } }
    val chosen = state.selectedShapes
    val scheme = MaterialTheme.colorScheme
    val list = rememberLazyListState()
    LaunchedEffect(state.selection, state.selectedHole) {
        val at = rows.indexOfFirst { (s, hole) -> if (state.selectedHole != null) hole == state.selectedHole else hole == null && s.rootIndex in chosen }
        if (at >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == at }) list.scrollToItem(at)
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Shapes in “${layer.name}” (${shapes.size})", style = MaterialTheme.typography.labelSmall, color = scheme.secondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            TextButton(onClick = { state.selectAllInLayers() }) { Text("Select all", style = MaterialTheme.typography.labelMedium) }
        }
        LazyColumn(Modifier.fillMaxWidth().height(minOf(160, rows.size * 26).dp), state = list) {
            items(rows, key = { (s, hole) -> hole ?: s.rootIndex }) { (shape, hole) ->
                val isSelected = if (hole != null) hole == state.selectedHole else shape.rootIndex in chosen
                Row(
                    Modifier.fillMaxWidth().height(26.dp)
                        .background(if (isSelected) scheme.primaryContainer.copy(alpha = 0.7f) else Color.Transparent, RoundedCornerShape(4.dp))
                        .selectable { toggle, range ->
                            val ref = ShapeRef(layer.id, shape.rootIndex)
                            when {
                                hole != null -> state.selectHole(hole)
                                range -> state.selectShapeRange(ref, order)
                                else -> state.selectShape(ref, toggle)
                            }
                        }
                        .padding(start = if (hole != null) 24.dp else 6.dp, end = 6.dp)
                        .semantics { selected = isSelected },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(if (hole != null) "Hole ${hole + 1}" else "Shape ${shape.rootIndex + 1}", style = MaterialTheme.typography.bodySmall,
                        color = if (hole != null) scheme.onSurfaceVariant else scheme.onSurface,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f))
                    if (hole == null) Text("${shape.area.toInt()} px²", style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LayerRow(state: AppState, project: Project, layer: EditableLayer) {
    val active = layer.id == state.selectedLayerId
    val selected = layer.id in state.selectedLayers
    val scheme = MaterialTheme.colorScheme
    ContextMenuArea(items = {
        listOf(
            ContextMenuItem("Rename…  (F2)") { state.selectedLayerId = layer.id; state.dialog = UiDialog.RenameLayer(layer.id) },
            ContextMenuItem("Change color…  (C)") { state.selectedLayerId = layer.id; state.dialog = UiDialog.RecolorLayer(layer.id) },
            ContextMenuItem(if (layer.visible) "Hide  (H)" else "Show  (H)") { state.toggleVisible(layer.id) },
            ContextMenuItem(if (layer.locked) "Unlock  (L)" else "Lock  (L)") { state.toggleLocked(layer.id) },
            ContextMenuItem("Show alone") { state.selectedLayerId = layer.id; state.viewMode = ViewMode.LAYER },
            ContextMenuItem("Move up  (Alt+↑)") { state.moveLayer(1, layer.id) },
            ContextMenuItem("Move down  (Alt+↓)") { state.moveLayer(-1, layer.id) },
            ContextMenuItem("Export this layer…") { state.export(layer.id) },
            ContextMenuItem("Select all shapes  ($primaryKey+A)") { state.selectLayer(layer.id); state.selectAllInLayers() },
            ContextMenuItem("New layer above…") { state.selectedLayerId = layer.id; state.dialog = UiDialog.NewLayer },
            ContextMenuItem("Delete") { state.deleteLayer(layer.id) }
        ) + if (state.selectedLayers.size > 1 && layer.id in state.selectedLayers)
            listOf(ContextMenuItem("Merge ${state.selectedLayers.size} layers…  ($primaryKey+Shift+M)") { state.dialog = UiDialog.MergeLayers }) else emptyList()
    }) {
        Row(
            Modifier.fillMaxWidth().height(52.dp)
                .background(if (selected) scheme.primaryContainer.copy(alpha = if (active) 0.85f else 0.45f) else Color.Transparent)
                .selectable(onDoubleClick = { state.selectLayer(layer.id); state.dialog = UiDialog.RenameLayer(layer.id) }) { toggle, range ->
                    state.selectLayer(layer.id, toggle, range)
                }
                .padding(start = 6.dp, end = 6.dp)
                .semantics { contentDescription = "Layer ${layer.name}" + if (selected) ", selected" else "" },
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToolButton(if (layer.visible) Icons.Eye else Icons.EyeOff, if (layer.visible) "Hide ${layer.name}" else "Show ${layer.name}", "H",
                tint = if (layer.visible) scheme.onSurface else scheme.outline) { state.toggleVisible(layer.id) }
            LayerThumbnail(state, project, layer)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(layer.name, style = MaterialTheme.typography.bodyMedium,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (layer.visible) scheme.onSurface else scheme.outline,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    if (layer.isBacking) {
                        Spacer(Modifier.width(6.dp))
                        Surface(shape = RoundedCornerShape(4.dp), color = scheme.secondaryContainer) {
                            Text("BASE", style = MaterialTheme.typography.labelSmall, color = scheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp))
                        }
                    }
                }
                val shapes = layer.rings.count { !it.hole }
                val holes = layer.rings.count { it.hole }
                val nodes = layer.rings.sumOf { it.anchorCount }
                val picked = state.selection.count { it.layerId == layer.id }
                Text(if (picked > 0) "$picked of $shapes shape${if (shapes == 1) "" else "s"} selected" else if (shapes == 0) "Empty · ${layer.hex.uppercase()}" else "${layer.hex.uppercase()} · $shapes shape${if (shapes == 1) "" else "s"}" +
                    (if (holes > 0) " · $holes hole${if (holes == 1) "" else "s"}" else "") + " · $nodes nodes",
                    style = MaterialTheme.typography.bodySmall, color = if (picked > 0) scheme.primary else scheme.onSurfaceVariant, maxLines = 1)
            }
            Swatch(layer.rgb, description = "Color of ${layer.name}", onClick = {
                state.selectedLayerId = layer.id
                state.dialog = UiDialog.RecolorLayer(layer.id)
            })
            ToolButton(if (layer.locked) Icons.Lock else Icons.LockOpen, if (layer.locked) "Unlock ${layer.name}" else "Lock ${layer.name}", "L",
                tint = if (layer.locked) scheme.secondary else scheme.outline) { state.toggleLocked(layer.id) }
        }
    }
}

/** The layer's own shape at thumbnail size, from the same cached path as the canvas. */
@Composable
private fun LayerThumbnail(state: AppState, project: Project, layer: EditableLayer) {
    val outline = MaterialTheme.colorScheme.outlineVariant
    val baseColor = MaterialTheme.colorScheme.secondary
    Box(Modifier.size(38.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xFFF4F2EE))
        .border(1.dp, outline, RoundedCornerShape(6.dp))) {
        Canvas(Modifier.fillMaxSize().padding(3.dp)) {
            val w = project.source.width.toFloat()
            val h = project.source.height.toFloat()
            val s = minOf(size.width / w, size.height / h)
            withTransform({
                translate((size.width - w * s) / 2, (size.height - h * s) / 2)
                scale(s, s, pivot = Offset.Zero)
            }) {
                val path = state.paths.get(layer.rings)
                drawPath(path, layer.rgb.toColor().copy(alpha = if (layer.visible) 1f else 0.35f))
                if (layer.isBacking) drawPath(path, baseColor, style = Stroke(width = 1.4f / s,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f / s, 3f / s))))
            }
        }
    }
}

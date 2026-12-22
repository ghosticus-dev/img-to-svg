@file:OptIn(ExperimentalMaterial3Api::class)

package dev.ghosticus.vectorlayers.ui

import kotlinx.coroutines.delay
import dev.ghosticus.vectorlayers.core.edit.PathToolResult
import dev.ghosticus.vectorlayers.core.edit.PathTool
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.edit.AnchorMode
import dev.ghosticus.vectorlayers.core.edit.BooleanOps
import dev.ghosticus.vectorlayers.core.edit.isCubic
import dev.ghosticus.vectorlayers.core.edit.toSegments
import dev.ghosticus.vectorlayers.core.project.EditableLayer
import dev.ghosticus.vectorlayers.core.project.LayerEdit
import dev.ghosticus.vectorlayers.core.project.Project

@Composable
fun ReviewScreen(vm: AppViewModel, snackbar: SnackbarHostState, onExportPackage: (String) -> Unit = {}) {
    val project = vm.project ?: return
    var menu by remember { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(AppIcons.Back, contentDescription = "Back to projects") } },
                title = {
                    Column(Modifier.clickable { renaming = true }) {
                        Text(project.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(when (vm.saveStatus) {
                            SaveStatus.SAVED -> "Saved"
                            SaveStatus.PENDING -> "Saving…"
                            SaveStatus.FAILED -> "Not saved"
                        }, style = MaterialTheme.typography.labelSmall,
                            color = if (vm.saveStatus == SaveStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                actions = {
                    IconButton(onClick = { vm.undo() }, enabled = vm.canUndo) { Icon(AppIcons.Undo, contentDescription = "Undo") }
                    IconButton(onClick = { vm.redo() }, enabled = vm.canRedo) { Icon(AppIcons.Redo, contentDescription = "Redo") }
                    Box {
                        IconButton(onClick = { menu = true }) { Icon(AppIcons.More, contentDescription = "More options") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Rename project") }, leadingIcon = { Icon(AppIcons.Edit, null) },
                                onClick = { menu = false; renaming = true })
                            DropdownMenuItem(text = { Text("Export .imgsvg package") }, leadingIcon = { Icon(AppIcons.Export, null) },
                                onClick = { menu = false; onExportPackage(project.id) })
                            if (project.state.backing != null) {
                                DropdownMenuItem(text = { Text("Regenerate base silhouette") }, leadingIcon = { Icon(AppIcons.Refresh, null) },
                                    enabled = project.state.backing?.locked == false,
                                    onClick = { menu = false; vm.regenerateBacking() })
                            }
                            DropdownMenuItem(text = { Text("Reset to original") }, leadingIcon = { Icon(AppIcons.Reset, null) },
                                onClick = { menu = false; confirmReset = true })
                            DropdownMenuItem(text = { Text("Convert again…") }, leadingIcon = { Icon(AppIcons.Refresh, null) },
                                onClick = { menu = false; vm.regenerate() })
                        }
                    }
                    Button(onClick = { vm.openExport() }, modifier = Modifier.padding(end = 8.dp)) { IconLabel(AppIcons.Export, "Export") }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) }
    ) { padding ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
            val wide = maxWidth >= 720.dp || maxWidth > maxHeight
            val panelWidth = minOf(380.dp, maxWidth * 0.45f)
            if (wide) Row(Modifier.fillMaxSize()) {
                CanvasArea(vm, project, Modifier.weight(1f).fillMaxHeight())
                VerticalDivider()
                LayerPanel(vm, project, Modifier.width(panelWidth).fillMaxHeight())
            } else Column(Modifier.fillMaxSize()) {
                CanvasArea(vm, project, Modifier.weight(0.58f).fillMaxWidth())
                HorizontalDivider()
                LayerPanel(vm, project, Modifier.weight(0.42f).fillMaxWidth())
            }
        }
    }
    if (renaming) TextInputDialog("Rename project", project.name, onDismiss = { renaming = false }) {
        vm.renameOpenProject(it)
        renaming = false
    }
    if (confirmReset) ConfirmDialog("Reset to original?",
        "Layers return to the first conversion: names, colors, order, visibility and deleted layers. You can undo this.",
        "Reset", onDismiss = { confirmReset = false }) {
        vm.resetToOriginal()
        confirmReset = false
    }
}

@Composable
private fun CanvasArea(vm: AppViewModel, project: Project, modifier: Modifier) {
    Column(modifier) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            EditTool.entries.forEach { tool ->
                FilterChip(selected = vm.editTool == tool, onClick = { vm.setTool(tool) }, label = { Text(tool.label) })
            }
            Spacer(Modifier.width(4.dp))
            ViewMode.entries.forEach { mode ->
                FilterChip(selected = vm.viewMode == mode, onClick = { vm.viewMode = mode }, label = { Text(mode.label) },
                    enabled = mode != ViewMode.ORIGINAL && mode != ViewMode.COMPARE || vm.sourceBitmap != null)
            }
        }
        if (vm.editTool != EditTool.INSPECT) {
            MobileEditorBar(vm, project)
        }
        if (vm.backingWarnings.isNotEmpty()) {
            Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(vm.backingWarnings.first().message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    if (project.state.backing?.locked == false) {
                        androidx.compose.material3.TextButton(onClick = { vm.regenerateBacking() }) { Text("Regenerate") }
                    }
                }
            }
        }
        VectorCanvas(project, vm.sourceBitmap, vm.paths, vm.viewMode, vm.selectedLayerId, vm.compareFraction,
            { vm.compareFraction = it }, Modifier.weight(1f).fillMaxWidth(), vm = vm)
    }
}

@Composable
private fun MobileEditorBar(vm: AppViewModel, project: Project) {
    val layer = vm.selectedLayerId?.let { project.state.layer(it) }
    val locked = layer?.locked == true
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when (vm.editTool) {
            EditTool.SHAPE -> {
                if (locked) {
                    Text("Layer is locked", style = MaterialTheme.typography.labelMedium)
                } else if (layer != null) {
                    FilterChip(selected = vm.selectSeveral, onClick = { vm.selectSeveral = !vm.selectSeveral }, label = { Text("Select several") })
                    OutlinedButton(onClick = { vm.selectAllShapes() }) { Text("All") }
                    RefineMenu(vm)
                    if (vm.selectedShapes.isNotEmpty()) {
                        if (!layer.isBacking) MoveMenu(vm, project, layer)
                        OutlinedButton(onClick = { vm.moveSelectedShapesBy(-2.0, 0.0) }) { Text("←") }
                        OutlinedButton(onClick = { vm.moveSelectedShapesBy(2.0, 0.0) }) { Text("→") }
                        OutlinedButton(onClick = { vm.moveSelectedShapesBy(0.0, -2.0) }) { Text("↑") }
                        OutlinedButton(onClick = { vm.moveSelectedShapesBy(0.0, 2.0) }) { Text("↓") }
                        OutlinedButton(onClick = { vm.resizeSelectedShapes(0.9, 0.9) }) { Text("−10%") }
                        OutlinedButton(onClick = { vm.resizeSelectedShapes(1.1, 1.1) }) { Text("+10%") }
                        if (vm.selectedShapes.size >= 2) {
                            OutlinedButton(onClick = { vm.unionSelectedShapes() }) { Text("Union") }
                            OutlinedButton(onClick = { vm.subtractSelectedShapes() }) { Text("Subtract") }
                        }
                        OutlinedButton(onClick = { confirmDelete = true }) { Text("Delete") }
                    }
                    if (vm.selectedHole != null) {
                        Button(onClick = { vm.fillSelectedHole() }) { Text("Fill Hole") }
                    }
                    val frags = BooleanOps.findSmallFragments(layer.rings, vm.fragmentThresholdPx2).size
                    FilterChip(
                        selected = vm.previewFragments,
                        onClick = { vm.previewFragments = !vm.previewFragments },
                        label = { Text("Fragments ($frags)") }
                    )
                    if (frags > 0) OutlinedButton(onClick = { vm.cleanupFragments() }) { Text("Clean up") }
                }
            }
            EditTool.NODE -> {
                if (locked) {
                    Text("Layer is locked", style = MaterialTheme.typography.labelMedium)
                } else if (layer != null) {
                    val seg = vm.selectedSegment
                    if (seg != null) {
                        val isCubic = layer.rings.getOrNull(seg.first)?.toSegments()?.getOrNull(seg.second)?.isCubic == true
                        OutlinedButton(onClick = { vm.insertAnchorOnSelectedSegment(0.5) }) { Text("Insert Node") }
                        OutlinedButton(onClick = { vm.convertSelectedSegment(!isCubic) }) { Text(if (isCubic) "To Line" else "To Curve") }
                    }
                    if (vm.selectedAnchors.isNotEmpty()) {
                        OutlinedButton(onClick = { vm.convertSelectedAnchorMode(AnchorMode.SMOOTH) }) { Text("Smooth") }
                        OutlinedButton(onClick = { vm.convertSelectedAnchorMode(AnchorMode.CORNER) }) { Text("Corner") }
                        OutlinedButton(onClick = { vm.deleteSelectedAnchors() }) { Text("Delete Node") }
                    }
                    if (vm.projectLayerMode() == LayerMode.SEPARATED) {
                        FilterChip(
                            selected = vm.linkSharedBoundaries,
                            onClick = { vm.linkSharedBoundaries = !vm.linkSharedBoundaries },
                            label = { Text("Link edges") }
                        )
                    }
                }
            }
            EditTool.INSPECT -> Unit
        }
    }
    if (confirmDelete) ConfirmDialog(
        "Delete selected shape?",
        "You can restore it with Undo.",
        "Delete",
        onDismiss = { confirmDelete = false }
    ) {
        vm.deleteSelectedShapes()
        confirmDelete = false
    }
}

@Composable
private fun MoveMenu(vm: AppViewModel, project: Project, layer: EditableLayer) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("Move to…") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val targets = project.state.layers.asReversed().filter { !it.isBacking && it.id != layer.id }
            targets.forEach { target ->
                DropdownMenuItem(text = { Text(target.name) }, leadingIcon = { Swatch(target.rgb, size = 20.dp) }, enabled = !target.locked,
                    onClick = { open = false; vm.moveSelectedShapesToLayer(target.id) })
            }
            if (targets.isEmpty()) DropdownMenuItem(text = { Text("Add a layer first") }, enabled = false, onClick = {})
        }
    }
}

private enum class RefineKind(val label: String, val help: String) {
    SIMPLIFY("Simplify", "Fewer nodes. Corners and holes stay."),
    SMOOTH("Smooth", "Evens out bumps. Corners and the number of nodes stay."),
    ROUND("Round corners", "Replaces sharp corners with arcs.")
}

/** Path tools for the selected shapes, or the whole layer when none is selected. */
@Composable
private fun RefineMenu(vm: AppViewModel) {
    var open by remember { mutableStateOf(false) }
    var kind by remember { mutableStateOf<RefineKind?>(null) }
    Box {
        OutlinedButton(onClick = { open = true }) { Text("Refine…") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            RefineKind.entries.forEach { k -> DropdownMenuItem(text = { Text(k.label) }, onClick = { open = false; kind = k }) }
        }
    }
    kind?.let { k -> RefineDialog(vm, k) { kind = null } }
}

@Composable
private fun RefineDialog(vm: AppViewModel, kind: RefineKind, onDismiss: () -> Unit) {
    var amount by remember { mutableFloatStateOf(when (kind) { RefineKind.SIMPLIFY -> 1f; RefineKind.SMOOTH -> .5f; RefineKind.ROUND -> 4f }) }
    val tool = when (kind) {
        RefineKind.SIMPLIFY -> PathTool.Simplify(amount.toDouble())
        RefineKind.SMOOTH -> PathTool.Smooth(amount.toDouble())
        RefineKind.ROUND -> PathTool.Round(amount.toDouble())
    }
    var result by remember { mutableStateOf<PathToolResult?>(null) }
    LaunchedEffect(tool) { delay(60); result = vm.previewTool(tool) }
    DisposableEffect(Unit) { onDispose { vm.cancelDrag() } }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(kind.label) },
        text = {
            Column {
                Hint(kind.help + if (vm.selectedShapes.isEmpty()) " Works on the whole layer." else " Works on the selected shapes.")
                when (kind) {
                    RefineKind.SIMPLIFY -> LabeledSlider("Strength", amount, 0.1f..5f, { "%.1f px".format(it) }, { amount = it })
                    RefineKind.SMOOTH -> LabeledSlider("Strength", amount, 0.05f..1f, { "%.0f%%".format(it * 100) }, { amount = it })
                    RefineKind.ROUND -> LabeledSlider("Radius", amount, 0.5f..40f, { "%.1f px".format(it) }, { amount = it })
                }
                Text(vm.refineProblem ?: result?.let { if (it.changedContours == 0) "Nothing changes at this setting." else "${it.nodesBefore} → ${it.nodesAfter} nodes" } ?: "Calculating…")
            }
        },
        confirmButton = { TextButton(onClick = { vm.applyTool(tool); onDismiss() }, enabled = (result?.changedContours ?: 0) > 0) { Text("Apply") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
private fun LayerPanel(vm: AppViewModel, project: Project, modifier: Modifier) {
    var recoloring by rememberSaveable { mutableStateOf<String?>(null) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    val layers = project.state.layers
    Column(modifier.background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Layers, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("Layers", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(8.dp))
            Text("${layers.count { it.visible }} of ${layers.size} shown · top to bottom", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            IconButton(onClick = { adding = true }) { Icon(AppIcons.Add, contentDescription = "Add layer") }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            val ordered = layers.asReversed()
            items(ordered, key = { it.id }) { layer ->
                if (layer.isBacking && ordered.size > 1) HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                LayerRow(vm, project, layer, layers.indexOf(layer), onRecolor = { recoloring = layer.id }, onRename = { renaming = layer.id })
            }
            if (layers.isEmpty()) item {
                Text("All layers were deleted. Use Undo or Reset to original.", Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (adding) TextInputDialog("New layer", vm.suggestedLayerName(), "Add", onDismiss = { adding = false }) { vm.addLayer(it); adding = false }
    recoloring?.let { id ->
        val layer = project.state.layer(id)
        if (layer == null) recoloring = null else ColorPickerDialog("Color of ${layer.name}", layer.rgb,
            suggestions = project.state.layers.map { it.rgb }, onDismiss = { recoloring = null }) {
            vm.edit(LayerEdit.Recolor(id, it))
            recoloring = null
        }
    }
    renaming?.let { id ->
        val layer = project.state.layer(id)
        if (layer == null) renaming = null else TextInputDialog("Rename layer", layer.name, onDismiss = { renaming = null }) {
            vm.edit(LayerEdit.Rename(id, it))
            renaming = null
        }
    }
}

@Composable
private fun LayerRow(vm: AppViewModel, project: Project, layer: EditableLayer, index: Int, onRecolor: () -> Unit, onRename: () -> Unit) {
    val selected = vm.selectedLayerId == layer.id
    var menu by remember { mutableStateOf(false) }
    val sameAsBase = !layer.isBacking && project.state.backing?.let { it.rgb == layer.rgb } == true
    val shapes = layer.rings.count { !it.hole }
    val floor = if (project.state.backing != null) 1 else 0
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp)
            .padding(horizontal = 8.dp, vertical = 2.dp)
            .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                RoundedCornerShape(12.dp))
            .clickable { vm.selectLayer(layer.id) }
            .semantics { this.selected = selected; contentDescription = "Layer ${layer.name}" }
            .padding(start = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Swatch(layer.rgb, size = 34.dp, onClick = if (layer.locked) null else onRecolor, description = "Change color of ${layer.name}")
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (layer.isBacking) {
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(6.dp)) {
                        Text("BASE", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                }
                Text(layer.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(buildString {
                append(layer.rgb.hex())
                append(" · $shapes ${if (shapes == 1) "shape" else "shapes"}")
                if (layer.isBacking) append(" · solid, no holes")
                if (sameAsBase) append(if (layer.visible) " · same color as base" else " · same as base, hidden")
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
        IconButton(onClick = { vm.edit(LayerEdit.SetVisible(layer.id, !layer.visible)) }) {
            Icon(if (layer.visible) AppIcons.Eye else AppIcons.EyeOff,
                contentDescription = if (layer.visible) "Hide ${layer.name}" else "Show ${layer.name}",
                tint = if (layer.visible) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
        }
        IconButton(onClick = { vm.edit(LayerEdit.SetLocked(layer.id, !layer.locked)) }) {
            Icon(if (layer.locked) AppIcons.Lock else AppIcons.LockOpen,
                contentDescription = if (layer.locked) "Unlock ${layer.name}" else "Lock ${layer.name}",
                tint = if (layer.locked) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline)
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(AppIcons.More, contentDescription = "Options for ${layer.name}") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                val unlocked = !layer.locked
                DropdownMenuItem(text = { Text("Show this layer only") }, leadingIcon = { Icon(AppIcons.Eye, null) }, onClick = {
                    menu = false
                    vm.selectedLayerId = layer.id
                    vm.viewMode = ViewMode.LAYER
                })
                DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(AppIcons.Edit, null) }, enabled = unlocked,
                    onClick = { menu = false; onRename() })
                DropdownMenuItem(text = { Text("Change color") }, leadingIcon = { Icon(AppIcons.Palette, null) }, enabled = unlocked,
                    onClick = { menu = false; onRecolor() })
                if (!layer.isBacking) {
                    DropdownMenuItem(text = { Text("Move up") }, leadingIcon = { Icon(AppIcons.Up, null) },
                        enabled = unlocked && index < project.state.layers.lastIndex,
                        onClick = { menu = false; vm.edit(LayerEdit.Move(layer.id, 1)) })
                    DropdownMenuItem(text = { Text("Move down") }, leadingIcon = { Icon(AppIcons.Down, null) },
                        enabled = unlocked && index > floor,
                        onClick = { menu = false; vm.edit(LayerEdit.Move(layer.id, -1)) })
                    DropdownMenuItem(text = { Text("Merge with layer below") }, leadingIcon = { Icon(AppIcons.Layers, null) },
                        enabled = unlocked && index > floor,
                        onClick = { menu = false; vm.mergeDown(layer.id) })
                }
                DropdownMenuItem(text = { Text("Delete layer") }, leadingIcon = { Icon(AppIcons.Delete, null) }, enabled = unlocked,
                    onClick = {
                        menu = false
                        vm.edit(LayerEdit.Delete(layer.id))
                        vm.messages.tryEmit("Deleted “${layer.name}”. Undo restores it.")
                    })
            }
        }
    }
}

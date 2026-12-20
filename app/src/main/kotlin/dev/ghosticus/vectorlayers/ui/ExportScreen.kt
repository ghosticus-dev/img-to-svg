@file:OptIn(ExperimentalMaterial3Api::class)

package dev.ghosticus.vectorlayers.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dev.ghosticus.vectorlayers.core.Preset
import dev.ghosticus.vectorlayers.core.project.EditableLayer
import dev.ghosticus.vectorlayers.core.project.ExportPrefs
import dev.ghosticus.vectorlayers.core.project.ExportScope
import dev.ghosticus.vectorlayers.core.project.LengthUnit
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.core.project.VectorFormat
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

private fun format(value: Double) = BigDecimal(value).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

private fun chosenLayers(p: Project, scope: ExportScope, selected: String?): List<EditableLayer> = when (scope) {
    ExportScope.VISIBLE_COMBINED, ExportScope.EACH_VISIBLE_LAYER -> p.state.layers.filter { it.visible }
    ExportScope.SELECTED_LAYER -> listOfNotNull(selected?.let { p.state.layer(it) })
    ExportScope.BACKING_ONLY -> listOfNotNull(p.state.backing)
}

@Composable
fun ExportScreen(vm: AppViewModel, snackbar: SnackbarHostState) {
    val project = vm.project ?: return
    val prefs = project.export
    val svgSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(VectorFormat.SVG.mime)) { vm.onExportDestination(it) }
    val dxfSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(VectorFormat.DXF.mime)) { vm.onExportDestination(it) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { vm.onExportDestination(it) }
    val chosen = chosenLayers(project, prefs.scope, vm.selectedLayerId)
    val selected = vm.selectedLayerId?.let { project.state.layer(it) }
    val singlePassAllowed = prefs.format == VectorFormat.DXF && prefs.scope == ExportScope.VISIBLE_COMBINED &&
        chosen.size > 1 && chosen.none { it.isBacking } && project.original.settings.preset != Preset.REFERENCE
    LaunchedEffect(singlePassAllowed, prefs.singlePass) {
        if (prefs.singlePass && !singlePassAllowed) vm.updateExport(prefs.copy(singlePass = false))
    }
    fun update(next: ExportPrefs) = vm.updateExport(next)

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Export") },
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(AppIcons.Back, contentDescription = "Back to review") } })
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(exportSummary(project, prefs, chosen), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                    Button(
                        enabled = chosen.isNotEmpty() && !vm.exporting,
                        modifier = Modifier.heightIn(min = 52.dp),
                        onClick = {
                            vm.prepareExport { plan ->
                                if (plan.single) {
                                    if (prefs.format == VectorFormat.SVG) svgSaver.launch(plan.files.single().name)
                                    else dxfSaver.launch(plan.files.single().name)
                                } else folderPicker.launch(null)
                            }
                        }
                    ) {
                        if (vm.exporting) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else IconLabel(AppIcons.Export, if (prefs.scope == ExportScope.EACH_VISIBLE_LAYER && chosen.size > 1) "Choose folder…" else "Save…")
                    }
                }
            }
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
            ExportPreview(vm, project, chosen)

            SectionTitle("Format")
            Segmented(VectorFormat.entries.toList(), prefs.format, { it.name }, { update(prefs.copy(format = it)) })
            Hint(if (prefs.format == VectorFormat.SVG) "Editable curves for design and cutting software. Each layer is a named group."
                else "Closed polylines on named, colored CAD layers. Curves are flattened within the tolerance below.")

            SectionTitle("What to export")
            Column(Modifier.selectableGroup()) {
                val visible = project.state.layers.count { it.visible }
                ScopeOption("All visible layers in one file", "$visible layers, stacked in order", prefs.scope == ExportScope.VISIBLE_COMBINED, true) {
                    update(prefs.copy(scope = ExportScope.VISIBLE_COMBINED))
                }
                ScopeOption("One file per visible layer", "For cutting each material separately", prefs.scope == ExportScope.EACH_VISIBLE_LAYER, true) {
                    update(prefs.copy(scope = ExportScope.EACH_VISIBLE_LAYER))
                }
                ScopeOption("Selected layer", selected?.name ?: "Select a layer on the review screen", prefs.scope == ExportScope.SELECTED_LAYER,
                    selected != null) { update(prefs.copy(scope = ExportScope.SELECTED_LAYER)) }
                ScopeOption("Base silhouette only", if (project.state.backing != null) "The solid exterior shape" else "This project has no base",
                    prefs.scope == ExportScope.BACKING_ONLY, project.state.backing != null) { update(prefs.copy(scope = ExportScope.BACKING_ONLY)) }
            }

            SectionTitle("Size")
            SizeFields(project, prefs, ::update)

            if (prefs.format == VectorFormat.DXF) {
                SectionTitle("DXF")
                LabeledSlider("Curve flattening tolerance", prefs.flatnessPx.toFloat(), 0.01f..1f,
                    { "%.2f px".format(Locale.ROOT, it) }, { update(prefs.copy(flatnessPx = (it * 100).toInt().coerceAtLeast(1) / 100.0)) },
                    help = "Maximum distance between a curve and its straight-line approximation, in source pixels. Smaller is smoother and larger.")
                Column(Modifier.selectableGroup().padding(top = 8.dp)) {
                    ScopeOption("Layered", "Every layer keeps its own closed outlines. Use this for stacked or separate materials.",
                        !prefs.singlePass, true) { update(prefs.copy(singlePass = false)) }
                    ScopeOption("Single-pass (one sheet only)",
                        if (singlePassAllowed) "Shared edges are cut once. Layers lose closed outlines, so they cannot be cut as separate materials."
                        else "Unavailable: needs DXF, all visible layers in one file, no base layer and a curve preset.",
                        prefs.singlePass, singlePassAllowed) { update(prefs.copy(singlePass = true)) }
                }
            }
        }
    }
}

private fun exportSummary(p: Project, prefs: ExportPrefs, chosen: List<EditableLayer>): String {
    val files = if (prefs.scope == ExportScope.EACH_VISIBLE_LAYER) "${chosen.size} files" else "1 file"
    val size = prefs.width?.let {
        val height = it * p.source.height / p.source.width
        "${format(it)} × ${format(height)} ${prefs.unit.symbol}"
    } ?: "pixel units"
    return "$files · ${chosen.size} layers · $size"
}

@Composable
private fun ScopeOption(title: String, detail: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SizeFields(project: Project, prefs: ExportPrefs, update: (ExportPrefs) -> Unit) {
    val ratio = project.source.height.toDouble() / project.source.width
    var widthText by rememberSaveable(prefs.unit, prefs.width == null) { mutableStateOf(prefs.width?.let(::format) ?: "") }
    var heightText by rememberSaveable(prefs.unit, prefs.width == null) { mutableStateOf(prefs.width?.let { format(it * ratio) } ?: "") }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Physical size", style = MaterialTheme.typography.bodyMedium)
            Text(if (prefs.width == null) "Off: 1 unit per source pixel" else "Height follows the image’s aspect ratio",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = prefs.width != null, onCheckedChange = { on ->
            update(prefs.copy(width = if (on) (if (prefs.unit == LengthUnit.MILLIMETER) 150.0 else 6.0) else null))
        })
    }
    if (prefs.width != null) {
        Spacer(Modifier.size(8.dp))
        Segmented(LengthUnit.entries.toList(), prefs.unit, { if (it == LengthUnit.MILLIMETER) "Millimeters" else "Inches" }, { unit ->
            val current = prefs.width
            if (unit != prefs.unit && current != null) {
                val converted = current * prefs.unit.millimeters / unit.millimeters
                update(prefs.copy(unit = unit, width = BigDecimal(converted).setScale(3, RoundingMode.HALF_UP).toDouble()))
            }
        })
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            fun parse(text: String) = text.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 && it <= 100_000 }
            OutlinedTextField(value = widthText, onValueChange = { text ->
                widthText = text
                parse(text)?.let { w ->
                    heightText = format(w * ratio)
                    update(prefs.copy(width = w))
                }
            }, label = { Text("Width (${prefs.unit.symbol})") }, singleLine = true, isError = parse(widthText) == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
            OutlinedTextField(value = heightText, onValueChange = { text ->
                heightText = text
                parse(text)?.let { h ->
                    val w = h / ratio
                    widthText = format(w)
                    update(prefs.copy(width = w))
                }
            }, label = { Text("Height (${prefs.unit.symbol})") }, singleLine = true, isError = parse(heightText) == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
        }
        val width = prefs.width
        if (width != null) Hint("Source ${project.source.width} × ${project.source.height} px. " +
            "%.2f px per %s.".format(Locale.ROOT, project.source.width / width, prefs.unit.symbol))
    }
}

/** Shows exactly the layers the current choice will export. */
@Composable
private fun ExportPreview(vm: AppViewModel, project: Project, chosen: List<EditableLayer>) {
    val w = project.source.width.toFloat()
    val h = project.source.height.toFloat()
    Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.heightIn(max = 220.dp).widthIn(max = 420.dp).aspectRatio(w / h).clip(RoundedCornerShape(12.dp))) {
            checkerboard(size.width, size.height, 8.dp.toPx())
            val s = minOf(size.width / w, size.height / h)
            withTransform({ scale(s, s, pivot = androidx.compose.ui.geometry.Offset.Zero) }) {
                chosen.forEach { drawPath(vm.paths.get(it.rings).asComposePath(), it.rgb.toColor()) }
            }
        }
    }
}

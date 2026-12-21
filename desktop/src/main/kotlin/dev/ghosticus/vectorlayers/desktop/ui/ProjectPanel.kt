package dev.ghosticus.vectorlayers.desktop.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.ghosticus.vectorlayers.core.Preset
import dev.ghosticus.vectorlayers.core.project.EditableLayer
import dev.ghosticus.vectorlayers.core.project.ExportPrefs
import dev.ghosticus.vectorlayers.core.project.ExportScope
import dev.ghosticus.vectorlayers.core.project.LengthUnit
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.core.project.VectorFormat
import dev.ghosticus.vectorlayers.core.workflow.ConversionOptions
import dev.ghosticus.vectorlayers.desktop.AppState
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DateFormat
import java.util.Date
import java.util.Locale

fun chosenLayers(p: Project, scope: ExportScope, selectedId: String?): List<EditableLayer> = when (scope) {
    ExportScope.VISIBLE_COMBINED, ExportScope.EACH_VISIBLE_LAYER -> p.state.layers.filter { it.visible }
    ExportScope.SELECTED_LAYER -> listOfNotNull(selectedId?.let { p.state.layer(it) })
    ExportScope.BACKING_ONLY -> listOfNotNull(p.state.backing)
}

private fun format(value: Double) = BigDecimal(value).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

/** Export settings (saved with the project), the conversion used and project actions. */
@Composable
fun ProjectPanel(state: AppState, project: Project, modifier: Modifier = Modifier) {
    val prefs = project.export
    val chosen = chosenLayers(project, prefs.scope, state.selectedLayerId)
    val selected = state.selectedLayerId?.let { project.state.layer(it) }
    val singlePassAllowed = prefs.format == VectorFormat.DXF && prefs.scope == ExportScope.VISIBLE_COMBINED &&
        chosen.size > 1 && chosen.none { it.isBacking } && project.original.settings.preset != Preset.REFERENCE
    LaunchedEffect(singlePassAllowed, prefs.singlePass) {
        if (prefs.singlePass && !singlePassAllowed) state.updateExport(prefs.copy(singlePass = false))
    }
    fun update(next: ExportPrefs) = state.updateExport(next)
    Column(modifier) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Text("Export", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 14.dp))
            Hint("Files are made from your current edits. The project itself is never changed.")

            SectionTitle("Format")
            Segmented(VectorFormat.entries.toList(), prefs.format, { it.name }, { update(prefs.copy(format = it)) })
            Hint(if (prefs.format == VectorFormat.SVG) "Editable curves for design and cutting software. Each layer is a named group."
                else "Closed polylines on named, colored CAD layers. Curves are flattened within the tolerance below.")

            SectionTitle("What to export")
            val visible = project.state.layers.count { it.visible }
            Option("All visible layers in one file", "$visible layers, stacked in order", prefs.scope == ExportScope.VISIBLE_COMBINED, true) {
                update(prefs.copy(scope = ExportScope.VISIBLE_COMBINED))
            }
            Option("One file per visible layer", "For cutting each material separately", prefs.scope == ExportScope.EACH_VISIBLE_LAYER, true) {
                update(prefs.copy(scope = ExportScope.EACH_VISIBLE_LAYER))
            }
            Option("Selected layer", selected?.name ?: "Select a layer in the Layers panel", prefs.scope == ExportScope.SELECTED_LAYER,
                selected != null) { update(prefs.copy(scope = ExportScope.SELECTED_LAYER)) }
            Option("Base silhouette only", if (project.state.backing != null) "The solid exterior shape" else "This project has no base",
                prefs.scope == ExportScope.BACKING_ONLY, project.state.backing != null) { update(prefs.copy(scope = ExportScope.BACKING_ONLY)) }

            SectionTitle("Size")
            SizeFields(project, prefs, ::update)

            if (prefs.format == VectorFormat.DXF) {
                SectionTitle("DXF")
                LabeledSlider("Curve flattening tolerance", prefs.flatnessPx.toFloat(), 0.01f..1f,
                    { "%.2f px".format(Locale.ROOT, it) }, { update(prefs.copy(flatnessPx = (it * 100).toInt().coerceAtLeast(1) / 100.0)) },
                    help = "Maximum distance between a curve and its straight-line approximation, in source pixels.")
                Option("Layered", "Every layer keeps its own closed outlines. Use for stacked or separate materials.", !prefs.singlePass, true) {
                    update(prefs.copy(singlePass = false))
                }
                Option("Single-pass (one sheet only)",
                    if (singlePassAllowed) "Shared edges are cut once. Layers lose closed outlines."
                    else "Unavailable: needs all visible layers in one file, no base layer and a curve preset.",
                    prefs.singlePass, singlePassAllowed) { update(prefs.copy(singlePass = true)) }
            }

            HorizontalDivider(Modifier.padding(top = 18.dp))
            SectionTitle("Conversion")
            val options = ConversionOptions.from(project.original.settings, project.name)
            InfoRow("Quality", presetLabel(options.preset))
            InfoRow("Layers", modeLabel(options.layerMode))
            InfoRow("Background", options.background.label)
            InfoRow("Source", "${project.source.displayName} · ${project.source.width} × ${project.source.height}")
            OutlinedButton(onClick = { state.regenerate() }, modifier = Modifier.padding(top = 8.dp)) { IconLabel(Icons.Refresh, "Convert again…") }
            Hint("Makes a new project with different settings. This one is kept.")

            SectionTitle("Project")
            val dates = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            InfoRow("Created", dates.format(Date(project.createdAt)))
            InfoRow("Saved", dates.format(Date(project.modifiedAt)))
            Row(Modifier.padding(top = 6.dp)) {
                TextButton(onClick = { state.exportProjectPackage(project.id) }) { IconLabel(Icons.Package, "Save package…") }
                TextButton(onClick = { state.exportProjectFolder(project.id) }) { IconLabel(Icons.Folder, "Save folder…") }
            }
            Hint("A package (.imgsvg) or project folder opens in Img-to-SVG on another computer or device.")
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(exportSummary(project, prefs, chosen), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(10.dp))
            Button(onClick = { state.export() }, enabled = chosen.isNotEmpty() && !state.exporting,
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
                if (state.exporting) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else IconLabel(Icons.Export, if (prefs.scope == ExportScope.EACH_VISIBLE_LAYER && chosen.size > 1) "Export to folder…" else "Export ${prefs.format.name}…")
                Spacer(Modifier.width(8.dp))
                Text("$primaryKey+E", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

private fun exportSummary(p: Project, prefs: ExportPrefs, chosen: List<EditableLayer>): String {
    val files = if (prefs.scope == ExportScope.EACH_VISIBLE_LAYER) "${chosen.size} files" else "1 file"
    val size = prefs.width?.let { "${format(it)} × ${format(it * p.source.height / p.source.width)} ${prefs.unit.symbol}" } ?: "pixel units"
    return "$files · ${chosen.size} layer${if (chosen.size == 1) "" else "s"} · $size"
}

@Composable
private fun Option(title: String, detail: String, selected: Boolean, enabled: Boolean, onSelect: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onSelect),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SizeFields(project: Project, prefs: ExportPrefs, update: (ExportPrefs) -> Unit) {
    val ratio = project.source.height.toDouble() / project.source.width
    var widthText by remember(project.id, prefs.unit, prefs.width == null) { mutableStateOf(prefs.width?.let(::format) ?: "") }
    var heightText by remember(project.id, prefs.unit, prefs.width == null) { mutableStateOf(prefs.width?.let { format(it * ratio) } ?: "") }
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
        Row(Modifier.fillMaxWidth().padding(top = 10.dp)) {
            fun parse(text: String) = text.replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() && it > 0 && it <= 100_000 }
            OutlinedTextField(value = widthText, onValueChange = { text ->
                widthText = text
                parse(text)?.let { w -> heightText = format(w * ratio); update(prefs.copy(width = w)) }
            }, label = { Text("Width (${prefs.unit.symbol})") }, singleLine = true, isError = parse(widthText) == null,
                modifier = Modifier.weight(1f))
            Spacer(Modifier.width(10.dp))
            OutlinedTextField(value = heightText, onValueChange = { text ->
                heightText = text
                parse(text)?.let { h -> val w = h / ratio; widthText = format(w); update(prefs.copy(width = w)) }
            }, label = { Text("Height (${prefs.unit.symbol})") }, singleLine = true, isError = parse(heightText) == null,
                modifier = Modifier.weight(1f))
        }
    }
}

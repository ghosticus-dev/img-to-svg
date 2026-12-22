package dev.ghosticus.vectorlayers.desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.Preset
import dev.ghosticus.vectorlayers.core.Settings
import dev.ghosticus.vectorlayers.core.workflow.BackgroundChoice
import dev.ghosticus.vectorlayers.core.workflow.ConversionOptions
import dev.ghosticus.vectorlayers.desktop.AppState
import dev.ghosticus.vectorlayers.desktop.StagedImage
import java.util.Locale
import kotlin.math.roundToInt

fun presetLabel(p: Preset) = when (p) {
    Preset.CLEAN -> "Clean"
    Preset.BALANCED -> "Balanced"
    Preset.DETAILED -> "Detailed"
    Preset.REFERENCE -> "Reference"
}

fun presetHelp(p: Preset) = when (p) {
    Preset.CLEAN -> "Smoothest curves and fewest nodes. Merges subtle shading. Good for simple cut files."
    Preset.BALANCED -> "Smooth curves that keep most details. Recommended for most illustrations."
    Preset.DETAILED -> "Follows edges closely and keeps small features. More nodes and possible specks."
    Preset.REFERENCE -> "Exact pixel-grid tracing without curves. Useful for checking a result."
}

fun modeLabel(m: LayerMode) = when (m) {
    LayerMode.STACKED -> "Stacked"
    LayerMode.SEPARATED -> "Separated"
    LayerMode.OUTLINE -> "Outline only"
}

fun modeHelp(m: LayerMode) = when (m) {
    LayerMode.STACKED -> "A solid base silhouette sits under the color layers, so each color can be cut and glued on top."
    LayerMode.SEPARATED -> "Independent color layers that fit together edge to edge, with no base."
    LayerMode.OUTLINE -> "Only the solid exterior silhouette, for a single cut."
}

fun summary(o: ConversionOptions) = "${presetLabel(o.preset)} · ${modeLabel(o.layerMode)} · ${o.background.label} background" + (o.region?.let { " · ${it.width} × ${it.height} px area" } ?: "")

/** Conversion settings for a newly imported image, with the Convert action pinned at the bottom. */
@Composable
fun SettingsPanel(state: AppState, image: StagedImage, modifier: Modifier = Modifier) {
    val progress by state.progress.collectAsState()
    val enabled = progress == null
    val o = state.options
    fun update(change: ConversionOptions) { if (enabled) state.options = change }
    var pickingBacking by remember { mutableStateOf(false) }
    var pickingBackground by remember { mutableStateOf(false) }
    Column(modifier) {
        Column(Modifier.weight(1f).verticalScroll(state.settingsScroll).padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
            Text(if (state.regenerating != null) "Convert again" else "Conversion settings", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 14.dp))
            if (state.regenerating != null) Hint("Creates a new project from the same image. “${state.regenerating!!.name}” stays as it is.")
            OutlinedTextField(value = o.name, onValueChange = { update(o.copy(name = it.take(80))) }, label = { Text("Project name") },
                singleLine = true, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(top = 10.dp))

            SectionTitle("Quality")
            Segmented(Preset.entries.toList(), o.preset, ::presetLabel, { update(o.withPreset(it)) }, enabled)
            Hint(presetHelp(o.preset))

            SectionTitle("Layers")
            Segmented(LayerMode.entries.toList(), o.layerMode, ::modeLabel, { update(o.copy(layerMode = it)) }, enabled)
            Hint(modeHelp(o.layerMode))
            if (o.layerMode != LayerMode.SEPARATED) {
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Base color", style = MaterialTheme.typography.bodyMedium)
                        Text(if (o.autoBacking) "Automatic: the color along the outside edge" else o.backingRgb.hex(),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!o.autoBacking) Swatch(o.backingRgb, onClick = { pickingBacking = true }, description = "Base color")
                    Spacer(Modifier.width(10.dp))
                    Text("Auto", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.width(6.dp))
                    Switch(checked = o.autoBacking, enabled = enabled, onCheckedChange = { update(o.copy(autoBacking = it)) })
                }
            }

            SectionTitle("Background")
            Segmented(BackgroundChoice.entries.toList(), o.background, { it.label }, { update(o.copy(background = it)) }, enabled)
            Hint(o.background.description.replace("Tap the image", "Click the image"))
            if (o.background == BackgroundChoice.TRANSPARENT && !image.source.hasTransparency)
                Hint("This image has no transparent pixels, so the whole canvas will be kept.")
            if (o.background == BackgroundChoice.MANUAL || o.background == BackgroundChoice.PRESERVE) {
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Swatch(o.manualRgb, size = 30.dp, onClick = { pickingBackground = true }, description = "Background color")
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(if (o.background == BackgroundChoice.MANUAL) "Color to remove" else "Fill for transparent areas",
                            style = MaterialTheme.typography.bodyMedium)
                        Text(o.manualRgb.hex(), style = Mono, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (o.background == BackgroundChoice.MANUAL) Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Dropper, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(4.dp))
                        Text("Click the image", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            if (o.background == BackgroundChoice.AUTO || o.background == BackgroundChoice.MANUAL) {
                LabeledSlider("Background tolerance", o.backgroundTolerance.toFloat(), 0f..40f, { "%.0f".format(Locale.ROOT, it) },
                    { update(o.copy(backgroundTolerance = it.roundToInt().toDouble())) }, enabled = enabled,
                    help = "Higher removes more near-background shades, such as soft edges.")
            }

            if (o.background != BackgroundChoice.PRESERVE) {
                val tools = state.sourceTools
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Show what will be removed", style = MaterialTheme.typography.bodyMedium)
                        val found = tools.background?.takeIf { tools.showBackground }
                        Hint(when {
                            found == null -> "Marks the detected background on the image."
                            found.overlay == null -> "No background found. Everything will be kept."
                            else -> "Pink stripes: ${found.rgb?.hex() ?: "transparent pixels"}, ${"%.0f".format(Locale.ROOT, found.percent)}% of the area."
                        })
                    }
                    Switch(checked = tools.showBackground, onCheckedChange = { tools.showBackground = it })
                }
            }

            SectionTitle("Area to convert")
            Segmented(listOf(false, true), state.sourceTools.choosingArea, { if (it) "Selected area" else "Whole image" },
                { if (enabled) state.sourceTools.chooseArea(it) }, enabled)
            val area = o.region
            if (state.sourceTools.choosingArea) {
                Hint(if (area == null) "Drag on the image to draw a rectangle."
                    else "${area.width} × ${area.height} px at ${area.x}, ${area.y}. Drag the handles to adjust, inside to move, outside to redraw. Pan with the middle button.")
                Hint("Only this area is converted. The canvas keeps the size of the image, so the artwork stays in place.")
                if (area != null) TextButton(onClick = { state.sourceTools.setArea(null) }, enabled = enabled) { Text("Clear area") }
            }

            HorizontalDivider(Modifier.padding(top = 16.dp))
            Row(Modifier.fillMaxWidth().clickable { state.advancedOpen = !state.advancedOpen }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Advanced settings", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                Icon(if (state.advancedOpen) Icons.ChevronDown else Icons.ChevronRight,
                    contentDescription = if (state.advancedOpen) "Hide advanced settings" else "Show advanced settings", modifier = Modifier.size(18.dp))
            }
            if (state.advancedOpen) {
                LabeledSlider("Color tolerance", o.colorTolerance.toFloat(), 0f..20f, { "%.1f".format(Locale.ROOT, it) },
                    { update(o.copy(colorTolerance = (it * 10).roundToInt() / 10.0)) }, enabled = enabled,
                    help = "Higher merges similar shades into one layer.")
                LabeledSlider("Maximum colors", o.maxColors.toFloat(), 2f..64f, { it.roundToInt().toString() },
                    { update(o.copy(maxColors = it.roundToInt())) }, steps = 61, enabled = enabled)
                LabeledSlider("Minimum feature size", o.minPixels.toFloat(), 1f..64f, { if (it.roundToInt() <= 1) "Off" else "${it.roundToInt()} px²" },
                    { update(o.copy(minPixels = it.roundToInt())) }, enabled = enabled,
                    help = "Areas of one color with fewer pixels than this join their surroundings. 4 px² is a 2 × 2 dot.")
                if (o.preset == Preset.REFERENCE) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Diagonal shortcuts", style = MaterialTheme.typography.bodyMedium)
                            Hint("Replaces small stair steps with short diagonals.")
                        }
                        Switch(checked = o.diagonalShortcuts, enabled = enabled, onCheckedChange = { update(o.copy(diagonalShortcuts = it)) })
                    }
                } else {
                    LabeledSlider("Curve smoothing", o.curveTolerance.toFloat(), Settings.MIN_FIT.toFloat()..Settings.MAX_FIT.toFloat(),
                        { "%.2f px".format(Locale.ROOT, it) }, { update(o.copy(curveTolerance = (it * 100).roundToInt() / 100.0)) },
                        enabled = enabled, help = "How far curves may stray from the pixel edge. Higher gives fewer nodes.")
                }
                if (o.preset != Preset.REFERENCE) LabeledSlider("Round corners", o.cornerRadius.toFloat(), 0f..20f,
                    { if (it < 0.5f) "Off" else "%.1f px".format(Locale.ROOT, it) }, { update(o.copy(cornerRadius = (it * 2).roundToInt() / 2.0)) },
                    enabled = enabled, help = "Also available after converting, with a preview: Refine > Round.")
                LabeledSlider("Transparency cutoff", o.alphaThreshold.toFloat(), 1f..255f, { it.roundToInt().toString() },
                    { update(o.copy(alphaThreshold = it.roundToInt())) }, enabled = enabled,
                    help = "Pixels less opaque than this count as transparent.")
                OutlinedButton(onClick = { update(o.restoreAdvanced()) }, enabled = enabled, modifier = Modifier.padding(top = 8.dp)) {
                    IconLabel(Icons.Reset, "Restore defaults")
                }
            }
        }
        HorizontalDivider()
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text(summary(o), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            state.conversionError?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp))
            }
            Spacer(Modifier.height(10.dp))
            Button(onClick = { state.convert() }, enabled = enabled && (o.region != null || !state.sourceTools.choosingArea),
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)) {
                Text(if (o.region != null) "Convert area" else "Convert", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.width(8.dp))
                Text("$primaryKey+Enter", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    if (pickingBacking) ColorPickerDialog("Base color", o.backingRgb, onDismiss = { pickingBacking = false }) {
        update(o.copy(backingRgb = it)); pickingBacking = false
    }
    if (pickingBackground) ColorPickerDialog(if (o.background == BackgroundChoice.MANUAL) "Background color" else "Fill color",
        o.manualRgb, onDismiss = { pickingBackground = false }) {
        update(o.copy(manualRgb = it)); pickingBackground = false
    }
}

/** Facts about the imported image and a short guide, shown beside the settings. */
@Composable
fun ImageInfoPanel(image: StagedImage, modifier: Modifier = Modifier) {
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Image", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        val s = image.source
        InfoRow("File", s.displayName)
        InfoRow("Size", "${s.width} × ${s.height} px")
        InfoRow("Format", s.formatLabel)
        InfoRow("Transparency", if (s.hasTransparency) "Yes" else "No (opaque)")
        InfoRow("File size", "%.2f MB".format(Locale.ROOT, s.bytes.size / 1_048_576.0))
        SectionTitle("How it works")
        Steps(listOf(
            "Pick a quality preset. Balanced suits most illustrations.",
            "Stacked adds a solid base silhouette to glue the color layers onto.",
            "Convert. The project saves itself; you can edit layers afterwards.",
            "Export SVG for design or cutting software, or DXF for CAD."
        ))
        SectionTitle("Good input")
        Hint("Flat-color illustrations with clear edges convert best. Photos, gradients and fine shading do not.")
    }
}

@Composable
fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(96.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun Steps(steps: List<String>) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        steps.forEachIndexed { i, text ->
            Row {
                Box(Modifier.width(22.dp)) { Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary) }
                Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxSize())
            }
        }
    }
}

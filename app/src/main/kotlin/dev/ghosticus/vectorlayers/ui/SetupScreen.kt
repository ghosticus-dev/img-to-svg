@file:OptIn(ExperimentalMaterial3Api::class)

package dev.ghosticus.vectorlayers.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.ghosticus.vectorlayers.core.workflow.BackgroundChoice
import dev.ghosticus.vectorlayers.core.workflow.ConversionOptions
import dev.ghosticus.vectorlayers.core.workflow.ConversionProgress
import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.Preset
import dev.ghosticus.vectorlayers.core.Settings
import dev.ghosticus.vectorlayers.data.ImportedImage
import java.util.Locale
import kotlin.math.roundToInt

private fun presetLabel(p: Preset) = when (p) {
    Preset.CLEAN -> "Clean"
    Preset.BALANCED -> "Balanced"
    Preset.DETAILED -> "Detailed"
    Preset.REFERENCE -> "Reference"
}

private fun presetHelp(p: Preset) = when (p) {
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

private fun modeHelp(m: LayerMode) = when (m) {
    LayerMode.STACKED -> "A solid base silhouette sits under the color layers, so each color can be cut and glued on top."
    LayerMode.SEPARATED -> "Independent color layers that fit together edge to edge, with no base."
    LayerMode.OUTLINE -> "Only the solid exterior silhouette, for a single cut."
}

@Composable
fun SetupScreen(vm: AppViewModel, snackbar: SnackbarHostState, onImport: () -> Unit) {
    val image = vm.image
    val progress by vm.progress.collectAsState()
    val busy = progress != null
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (vm.isRegenerating) "Convert again" else "New project") },
                navigationIcon = { IconButton(onClick = { vm.back() }) { Icon(AppIcons.Back, contentDescription = "Back") } }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (image != null) Surface(tonalElevation = 3.dp) {
                Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(summary(vm.options), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { vm.convert() }, enabled = !busy, modifier = Modifier.heightIn(min = 52.dp)) {
                        Text("Convert", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                vm.importing -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text("Opening image…")
                }
                image == null -> ImportProblem(vm.importError ?: "No image selected.", onImport)
                else -> SettingsForm(vm, image, enabled = !busy)
            }
            progress?.let { ConvertingOverlay(it) { vm.cancelConversion() } }
        }
    }
}

private fun summary(o: ConversionOptions) =
    "${presetLabel(o.preset)} · ${modeLabel(o.layerMode)} · ${o.background.label} background"

@Composable
private fun ImportProblem(message: String, onImport: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("This image can’t be used", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
        Button(onClick = onImport) { IconLabel(AppIcons.Image, "Choose another image") }
    }
}

@Composable
private fun ConvertingOverlay(progress: ConversionProgress, onCancel: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.Center) {
        Card(Modifier.padding(32.dp).widthIn(max = 420.dp)) {
            Column(Modifier.padding(24.dp)) {
                Text("Converting", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                Text(progress.stage, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(16.dp))
                LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Text("Your project is saved automatically when conversion finishes.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onCancel, enabled = !progress.cancelling) { Text(if (progress.cancelling) "Canceling…" else "Cancel") }
                }
            }
        }
    }
}

@Composable
private fun SettingsForm(vm: AppViewModel, image: ImportedImage, enabled: Boolean) {
    val o = vm.options
    fun update(change: ConversionOptions) { if (enabled) vm.options = change }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var pickingBacking by rememberSaveable { mutableStateOf(false) }
    var pickingBackground by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
        ImagePreview(image, sampling = o.background == BackgroundChoice.MANUAL, onSample = { x, y -> if (enabled) vm.pickBackground(x, y) })
        Text(image.displayName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
        Text(buildString {
            append("${image.width} × ${image.height} px · ${image.formatLabel}")
            append(if (image.hasTransparency) " · has transparency" else " · opaque")
            append(" · ${"%.1f".format(Locale.ROOT, image.bytes.size / 1_048_576.0)} MB")
        }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

        OutlinedTextField(value = o.name, onValueChange = { update(o.copy(name = it.take(80))) }, label = { Text("Project name") },
            singleLine = true, enabled = enabled, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))

        SectionTitle("Quality")
        Segmented(Preset.entries.toList(), o.preset, ::presetLabel, { update(o.withPreset(it)) })
        Hint(presetHelp(o.preset))

        SectionTitle("Layers")
        Segmented(LayerMode.entries.toList(), o.layerMode, ::modeLabel, { update(o.copy(layerMode = it)) })
        Hint(modeHelp(o.layerMode))
        if (o.layerMode != LayerMode.SEPARATED) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Base color", style = MaterialTheme.typography.bodyMedium)
                    Text(if (o.autoBacking) "Automatic: the color along the outside edge" else o.backingRgb.hex(),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!o.autoBacking) Swatch(o.backingRgb, onClick = { pickingBacking = true }, description = "Base color")
                Spacer(Modifier.width(12.dp))
                Text("Auto", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.width(8.dp))
                Switch(checked = o.autoBacking, enabled = enabled, onCheckedChange = { update(o.copy(autoBacking = it)) })
            }
        }

        SectionTitle("Background")
        Segmented(BackgroundChoice.entries.toList(), o.background, { it.label }, { update(o.copy(background = it)) })
        Hint(o.background.description)
        if (o.background == BackgroundChoice.TRANSPARENT && !image.hasTransparency)
            Hint("This image has no transparent pixels, so the whole canvas will be kept.")
        if (o.background == BackgroundChoice.MANUAL || o.background == BackgroundChoice.PRESERVE) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Swatch(o.manualRgb, size = 36.dp, onClick = { pickingBackground = true }, description = "Background color")
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (o.background == BackgroundChoice.MANUAL) "Color to remove" else "Fill for transparent areas",
                        style = MaterialTheme.typography.bodyMedium)
                    Text(o.manualRgb.hex(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (o.background == BackgroundChoice.MANUAL) Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Dropper, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(4.dp))
                    Text("Tap image", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
        if (o.background == BackgroundChoice.AUTO || o.background == BackgroundChoice.MANUAL) {
            LabeledSlider("Background tolerance", o.backgroundTolerance.toFloat(), 0f..40f, { "%.0f".format(Locale.ROOT, it) },
                { update(o.copy(backgroundTolerance = it.roundToInt().toDouble())) },
                help = "Higher removes more near-background shades, such as soft edges.")
        }

        HorizontalDivider(Modifier.padding(top = 20.dp))
        Row(Modifier.fillMaxWidth().clickable { advanced = !advanced }.padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Advanced settings", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Icon(if (advanced) AppIcons.Up else AppIcons.Down, contentDescription = if (advanced) "Hide advanced settings" else "Show advanced settings")
        }
        AnimatedVisibility(advanced) {
            Column {
                LabeledSlider("Color tolerance", o.colorTolerance.toFloat(), 0f..20f, { "%.1f".format(Locale.ROOT, it) },
                    { update(o.copy(colorTolerance = (it * 10).roundToInt() / 10.0)) },
                    help = "Higher merges similar shades into one layer.")
                LabeledSlider("Maximum colors", o.maxColors.toFloat(), 2f..64f, { it.roundToInt().toString() },
                    { update(o.copy(maxColors = it.roundToInt())) }, steps = 61)
                LabeledSlider("Minimum feature size", o.minPixels.toFloat(), 1f..64f, { if (it.roundToInt() <= 1) "Off" else "${it.roundToInt()} px²" },
                    { update(o.copy(minPixels = it.roundToInt())) },
                    help = "Areas of one color with fewer pixels than this join their surroundings. 4 px² is a 2 × 2 dot.")
                if (o.preset == Preset.REFERENCE) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Diagonal shortcuts", style = MaterialTheme.typography.bodyMedium)
                            Text("Replaces small stair steps with short diagonals.", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = o.diagonalShortcuts, enabled = enabled, onCheckedChange = { update(o.copy(diagonalShortcuts = it)) })
                    }
                } else {
                    LabeledSlider("Curve smoothing", o.curveTolerance.toFloat(), Settings.MIN_FIT.toFloat()..Settings.MAX_FIT.toFloat(),
                        { "%.2f px".format(Locale.ROOT, it) }, { update(o.copy(curveTolerance = (it * 100).roundToInt() / 100.0)) },
                        help = "How far curves may stray from the pixel edge. Higher gives fewer nodes.")
                }
                LabeledSlider("Transparency cutoff", o.alphaThreshold.toFloat(), 1f..255f, { it.roundToInt().toString() },
                    { update(o.copy(alphaThreshold = it.roundToInt())) },
                    help = "Pixels less opaque than this count as transparent.")
                OutlinedButton(onClick = { update(o.restoreAdvanced()) }, enabled = enabled, modifier = Modifier.padding(top = 8.dp)) {
                    IconLabel(AppIcons.Reset, "Restore defaults")
                }
            }
        }
    }
    if (pickingBacking) ColorPickerDialog("Base color", o.backingRgb, onDismiss = { pickingBacking = false }) {
        update(o.copy(backingRgb = it))
        pickingBacking = false
    }
    if (pickingBackground) ColorPickerDialog(if (o.background == BackgroundChoice.MANUAL) "Background color" else "Fill color",
        o.manualRgb, onDismiss = { pickingBackground = false }) {
        update(o.copy(manualRgb = it))
        pickingBackground = false
    }
}

@Composable
private fun ImagePreview(image: ImportedImage, sampling: Boolean, onSample: (Int, Int) -> Unit) {
    val bitmap = androidx.compose.runtime.remember(image) { image.preview.asImageBitmap() }
    val ratio = image.width.toFloat() / image.height
    Box(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(max = 320.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = ratio < 1f).clip(RoundedCornerShape(12.dp))
            .pointerInput(sampling, image) {
                if (sampling) detectTapGestures { pos ->
                    onSample((pos.x / size.width * image.width).toInt(), (pos.y / size.height * image.height).toInt())
                }
            }) {
            val cell = 8.dp.toPx()
            checkerboard(size.width, size.height, cell)
            drawImage(bitmap, IntOffset.Zero, IntSize(image.width, image.height), IntOffset.Zero,
                IntSize(size.width.roundToInt(), size.height.roundToInt()),
                filterQuality = if (size.width > image.width * 2) FilterQuality.None else FilterQuality.Low)
            if (sampling) drawRect(Color(0xFF1F5F58), style = Stroke(3.dp.toPx()))
        }
    }
}

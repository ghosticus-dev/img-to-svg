package dev.ghosticus.vectorlayers.desktop.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.core.workflow.BackgroundChoice
import dev.ghosticus.vectorlayers.core.workflow.ConversionProgress
import dev.ghosticus.vectorlayers.desktop.AppState
import dev.ghosticus.vectorlayers.desktop.SaveStatus
import dev.ghosticus.vectorlayers.desktop.StagedImage
import dev.ghosticus.vectorlayers.desktop.UiDialog
import dev.ghosticus.vectorlayers.desktop.ViewMode
import java.util.Locale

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
                    SettingsPanel(state, image, Modifier.width(SidePanel).fillMaxHeight().background(panel))
                    VerticalDivider()
                    Box(Modifier.weight(1f).fillMaxHeight()) { SourceCanvas(state, image) }
                    VerticalDivider()
                    ImageInfoPanel(image, Modifier.width(LayerPanel).fillMaxHeight().background(panel))
                }
                project != null -> {
                    ProjectPanel(state, project, Modifier.width(SidePanel).fillMaxHeight().background(panel))
                    VerticalDivider()
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Box(Modifier.weight(1f).fillMaxWidth()) { ProjectCanvas(state, project) }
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
        ToolButton(Icons.Home, "Back to projects", "Ctrl+W") { state.goToLibrary() }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.widthIn(max = 320.dp)) {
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
        Spacer(Modifier.width(16.dp))
        if (project != null && image == null) {
            ToolButton(Icons.Undo, "Undo", "Ctrl+Z", enabled = state.canUndo) { state.undo() }
            ToolButton(Icons.Redo, "Redo", "Ctrl+Y", enabled = state.canRedo) { state.redo() }
            VerticalDivider(Modifier.height(28.dp).padding(horizontal = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                ViewMode.entries.forEachIndexed { i, mode ->
                    Tip("${mode.help}  (${i + 1})") {
                        FilterChip(selected = state.viewMode == mode, onClick = { state.viewMode = mode },
                            label = { Text(mode.label, style = MaterialTheme.typography.labelMedium) })
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            if (project.state.backing != null)
                ToolButton(Icons.Base, if (state.outlineBase) "Hide base silhouette outline" else "Outline the base silhouette", "B",
                    selected = state.outlineBase) { state.outlineBase = !state.outlineBase }
        }
        Spacer(Modifier.weight(1f))
        if (project != null || image != null) {
            ToolButton(Icons.ZoomOut, "Zoom out", "Ctrl+−") { state.canvas.zoomBy(1 / 1.25f) }
            Text("${state.canvas.percent}%", style = Mono, modifier = Modifier.width(52.dp).semantics { contentDescription = "Zoom" })
            ToolButton(Icons.ZoomIn, "Zoom in", "Ctrl+=") { state.canvas.zoomBy(1.25f) }
            ToolButton(Icons.Fit, "Fit to view", "Ctrl+0", selected = state.canvas.fitted) { state.canvas.fit() }
            ToolButton(Icons.Actual, "Actual pixels (100%)", "Ctrl+1") { state.canvas.actualSize() }
        }
        Spacer(Modifier.width(8.dp))
        ToolButton(Icons.Keyboard, "Keyboard shortcuts", "F1") { state.dialog = UiDialog.Shortcuts }
        if (project != null && image == null) {
            Spacer(Modifier.width(8.dp))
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
    Box(Modifier.fillMaxSize()) {
        ZoomCanvas(state.canvas, image.source.width, image.source.height, "Imported image ${image.source.displayName}",
            MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxSize(), sampling = sampling,
            onClick = if (sampling) { x, y -> state.pickBackground(x, y) } else null) { scale ->
            val bitmap = image.preview
            drawImage(bitmap, IntOffset.Zero, IntSize(bitmap.width, bitmap.height), IntOffset.Zero, IntSize(bitmap.width, bitmap.height),
                filterQuality = if (scale >= 2f) androidx.compose.ui.graphics.FilterQuality.None else androidx.compose.ui.graphics.FilterQuality.Low)
        }
        if (sampling) Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.inverseSurface,
            modifier = Modifier.align(Alignment.TopCenter).padding(12.dp)) {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Dropper, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.inverseOnSurface)
                Spacer(Modifier.width(8.dp))
                Text("Click the background color to remove", style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.inverseOnSurface)
            }
        }
        progress?.let { ConvertingOverlay(it) { state.cancelConversion() } }
    }
}

@Composable
private fun ProjectCanvas(state: AppState, project: Project) {
    val colors = DrawingColors(MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)
    ZoomCanvas(state.canvas, project.source.width, project.source.height, "${state.viewMode.label} view of ${project.name}",
        MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxSize()) { scale ->
        drawProject(project, state.sourceImage, state.paths, state.viewMode, state.selectedLayerId, state.compareFraction,
            state.outlineBase, scale, colors)
    }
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

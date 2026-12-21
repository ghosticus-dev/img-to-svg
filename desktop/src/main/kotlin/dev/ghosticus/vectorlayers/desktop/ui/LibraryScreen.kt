package dev.ghosticus.vectorlayers.desktop.ui

import androidx.compose.foundation.ContextMenuArea
import androidx.compose.foundation.ContextMenuItem
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ghosticus.vectorlayers.core.project.ProjectSummary
import dev.ghosticus.vectorlayers.desktop.AppState
import dev.ghosticus.vectorlayers.desktop.UiDialog
import java.text.DateFormat
import java.util.Date

/** Project library: recent work, import actions and a drop target for new images. */
@Composable
fun LibraryScreen(state: AppState) {
    val listing = state.library
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Projects", style = MaterialTheme.typography.titleLarge)
                Text("Turn flat-color illustrations into layered SVG and DXF cut files. Everything stays on this computer.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedButton(onClick = { state.importProjectDialog() }) { IconLabel(Icons.Import, "Import project…") }
            Spacer(Modifier.width(12.dp))
            Button(onClick = { state.openImageDialog() }) { IconLabel(Icons.Add, "New from image…") }
        }
        when {
            listing == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Loading projects…") }
            listing.projects.isEmpty() && listing.damaged.isEmpty() -> EmptyLibrary(state)
            else -> {
                val last = listing.projects.firstOrNull { it.id == state.lastOpenedId }
                LazyVerticalGrid(GridCells.Adaptive(220.dp), Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 32.dp, end = 32.dp, bottom = 32.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (last != null) item(span = { GridItemSpan(maxLineSpan) }) { ContinueCard(state, last) }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("All projects (${listing.projects.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    }
                    items(listing.projects, key = { it.id }) { ProjectCard(state, it) }
                    if (listing.damaged.isNotEmpty()) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Column(Modifier.padding(top = 16.dp)) {
                                Text("Unreadable projects", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error)
                                for (d in listing.damaged) Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("${d.id.take(8)}… ${d.reason}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    TextButton(onClick = { state.dialog = UiDialog.DeleteLibraryProject(d.id, "this unreadable project") }) { Text("Delete") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyLibrary(state: AppState) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 560.dp).clip(RoundedCornerShape(20.dp))
            .border(2.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp))
            .padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(Icons.Layers, contentDescription = null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
            Text("Drop a PNG, JPEG or WebP image here", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            Text("Img-to-SVG separates each color into its own vector layer and adds a solid base silhouette underneath, " +
                "ready for a cutter, laser or CAD.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(20.dp))
            Row {
                Button(onClick = { state.openImageDialog() }) { IconLabel(Icons.Image, "Choose image…") }
                Spacer(Modifier.width(12.dp))
                OutlinedButton(onClick = { state.importProjectDialog() }) { IconLabel(Icons.Import, "Import project…") }
            }
            Spacer(Modifier.height(16.dp))
            Text("$primaryKey+O opens an image · F1 lists keyboard shortcuts", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline)
        }
    }
}

@Composable
private fun thumbnailOf(state: AppState, summary: ProjectSummary): ImageBitmap? {
    val image by produceState<ImageBitmap?>(null, summary.id, summary.modifiedAt) { value = state.loadThumbnail(summary) }
    return image
}

@Composable
private fun ContinueCard(state: AppState, summary: ProjectSummary) {
    Card(onClick = { state.openProject(summary.id) }, modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Thumb(thumbnailOf(state, summary), Modifier.size(96.dp))
            Spacer(Modifier.width(20.dp))
            Column(Modifier.weight(1f)) {
                Text("Continue where you left off", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(summary.name, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(details(summary), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            Button(onClick = { state.openProject(summary.id) }) { Text("Open") }
        }
    }
}

private fun details(s: ProjectSummary) = "${s.width} × ${s.height} px · ${s.layerCount} layers" +
    (if (s.hasBacking) " incl. base" else "") + " · " +
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(s.modifiedAt))

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ProjectCard(state: AppState, summary: ProjectSummary) {
    ContextMenuArea(items = {
        listOf(
            ContextMenuItem("Open") { state.openProject(summary.id) },
            ContextMenuItem("Rename…") { state.dialog = UiDialog.RenameLibraryProject(summary.id, summary.name) },
            ContextMenuItem("Duplicate") { state.duplicateProject(summary.id) },
            ContextMenuItem("Save as package (.imgsvg)…") { state.exportProjectPackage(summary.id) },
            ContextMenuItem("Save as project folder…") { state.exportProjectFolder(summary.id) },
            ContextMenuItem("Delete…") { state.dialog = UiDialog.DeleteLibraryProject(summary.id, summary.name) }
        )
    }) {
        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth().combinedClickable(onClick = { state.openProject(summary.id) })
                .semantics { contentDescription = "Project ${summary.name}" }) {
            Column(Modifier.padding(10.dp)) {
                Thumb(thumbnailOf(state, summary), Modifier.fillMaxWidth().aspectRatio(1f))
                Spacer(Modifier.height(8.dp))
                Text(summary.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(details(summary), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2)
            }
        }
    }
}

@Composable
private fun Thumb(image: ImageBitmap?, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest), contentAlignment = Alignment.Center) {
        if (image != null) Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        else Icon(Icons.Layers, contentDescription = null, tint = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.size(40.dp))
    }
}

@file:OptIn(ExperimentalMaterial3Api::class)

package dev.ghosticus.vectorlayers.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.ghosticus.vectorlayers.core.project.ProjectSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path
import java.text.DateFormat
import java.util.Date

@Composable
fun LibraryScreen(
    vm: AppViewModel,
    snackbar: SnackbarHostState,
    onImport: () -> Unit,
    onImportPackage: () -> Unit = {},
    onExportPackage: (String) -> Unit = {}
) {
    val listing = vm.library
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Img-to-SVG", fontWeight = FontWeight.SemiBold) },
                actions = {
                    TextButton(onClick = onImportPackage) { Text("Import .imgsvg") }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (listing?.projects?.isNotEmpty() == true) ExtendedFloatingActionButton(
                onClick = onImport,
                // The animated label is not always exposed to accessibility services; name the button itself.
                modifier = Modifier.semantics { contentDescription = "New project" },
                icon = { Icon(AppIcons.Add, contentDescription = null) },
                text = { Text("New project") }
            )
        }
    ) { padding ->
        when {
            listing == null || vm.opening -> Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            listing.projects.isEmpty() && listing.damaged.isEmpty() -> EmptyLibrary(Modifier.padding(padding), onImport)
            else -> {
                val resume = listing.projects.firstOrNull { it.id == vm.lastOpenedId } ?: listing.projects.firstOrNull()
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(168.dp),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 4.dp, bottom = 96.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    if (resume != null) item(span = { GridItemSpan(maxLineSpan) }) {
                        ResumeCard(resume) { vm.openProject(resume.id) }
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("All projects", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(top = 8.dp))
                    }
                    items(listing.projects, key = { it.id }) { p ->
                        ProjectCard(p, onOpen = { vm.openProject(p.id) }, onRename = { renaming = p.id },
                            onDuplicate = { vm.duplicateProject(p.id) }, onExportPackage = { onExportPackage(p.id) },
                            onDelete = { deleting = p.id })
                    }
                    if (listing.damaged.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                        Column {
                            Text("Cannot be opened", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 8.dp, bottom = 8.dp))
                            listing.damaged.forEach { d ->
                                OutlinedCard(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Text(d.reason, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                        TextButton(onClick = { deleting = d.id }) { Text("Delete") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    renaming?.let { id ->
        val current = listing?.projects?.firstOrNull { it.id == id }?.name ?: ""
        TextInputDialog("Rename project", current, onDismiss = { renaming = null }) {
            vm.renameProject(id, it)
            renaming = null
        }
    }
    deleting?.let { id ->
        val name = listing?.projects?.firstOrNull { it.id == id }?.name ?: "this project"
        ConfirmDialog("Delete project?", "“$name”, its imported image and all edits will be removed from this device. Exported files are not affected.",
            "Delete", onDismiss = { deleting = null }) {
            vm.deleteProject(id)
            deleting = null
        }
    }
}

@Composable
private fun EmptyLibrary(modifier: Modifier, onImport: () -> Unit) {
    Column(modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        StackGlyph(Modifier.size(140.dp))
        Spacer(Modifier.height(24.dp))
        Text("Turn artwork into cut-ready layers", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text("Import a flat-color PNG, JPEG or WebP illustration. You get a solid base silhouette and one vector layer per color, " +
            "ready to export as SVG or DXF.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
        Button(onClick = onImport, contentPadding = PaddingValues(horizontal = 28.dp, vertical = 14.dp)) {
            IconLabel(AppIcons.Image, "Import an image")
        }
        Spacer(Modifier.height(12.dp))
        Text("Everything stays on this device.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Offset sheets: the app's visual shorthand for stacked layers. */
@Composable
fun StackGlyph(modifier: Modifier) {
    val base = MaterialTheme.colorScheme.onSurface
    val mid = MaterialTheme.colorScheme.secondary
    val top = MaterialTheme.colorScheme.primaryContainer
    Canvas(modifier) {
        val s = size.minDimension
        fun sheet(color: Color, dx: Float, dy: Float) = drawRoundRect(color, Offset(s * (0.1f + dx), s * (0.18f + dy)),
            Size(s * 0.62f, s * 0.5f), androidx.compose.ui.geometry.CornerRadius(s * 0.08f))
        sheet(base, 0.16f, 0.16f)
        sheet(mid, 0.08f, 0.08f)
        sheet(top, 0f, 0f)
    }
}

@Composable
private fun thumbnail(path: Path?, key: Long): ImageBitmap? {
    val state = produceState<ImageBitmap?>(null, path, key) {
        value = path?.let { p ->
            withContext(Dispatchers.IO) { runCatching { BitmapFactory.decodeFile(p.toString())?.asImageBitmap() }.getOrNull() }
        }
    }
    return state.value
}

@Composable
private fun Thumb(p: ProjectSummary, modifier: Modifier) {
    val image = thumbnail(p.thumbnail, p.modifiedAt)
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest), contentAlignment = Alignment.Center) {
        if (image != null) Image(image, contentDescription = "Preview of ${p.name}", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        else StackGlyph(Modifier.size(56.dp))
    }
}

private fun describe(p: ProjectSummary) = buildString {
    append("${p.layerCount} layers")
    if (p.hasBacking) append(" · base")
    append(" · ${p.width}×${p.height}")
}

@Composable
private fun ResumeCard(p: ProjectSummary, onOpen: () -> Unit) {
    Card(onClick = onOpen, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Thumb(p, Modifier.size(96.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text("Continue editing", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(p.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("Saved ${DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(p.modifiedAt))}",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun ProjectCard(
    p: ProjectSummary,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDuplicate: () -> Unit,
    onExportPackage: () -> Unit,
    onDelete: () -> Unit
) {
    var menu by remember { mutableStateOf(false) }
    OutlinedCard(Modifier.fillMaxWidth().clickable(onClick = onOpen)) {
        Thumb(p, Modifier.fillMaxWidth().aspectRatio(1f).padding(8.dp))
        Row(Modifier.padding(start = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(describe(p), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(p.modifiedAt)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box {
                IconButton(onClick = { menu = true }) { Icon(AppIcons.More, contentDescription = "Options for ${p.name}") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(AppIcons.Edit, null) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("Duplicate") }, leadingIcon = { Icon(AppIcons.Copy, null) }, onClick = { menu = false; onDuplicate() })
                    DropdownMenuItem(text = { Text("Export .imgsvg") }, leadingIcon = { Icon(AppIcons.Export, null) }, onClick = { menu = false; onExportPackage() })
                    DropdownMenuItem(text = { Text("Delete") }, leadingIcon = { Icon(AppIcons.Delete, null) }, onClick = { menu = false; onDelete() })
                }
            }
        }
    }
}

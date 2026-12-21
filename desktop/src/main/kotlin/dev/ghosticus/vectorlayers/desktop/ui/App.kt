@file:OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)

package dev.ghosticus.vectorlayers.desktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import dev.ghosticus.vectorlayers.desktop.platform.isMac
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import dev.ghosticus.vectorlayers.core.project.LayerEdit
import dev.ghosticus.vectorlayers.desktop.AppState
import dev.ghosticus.vectorlayers.desktop.Screen
import dev.ghosticus.vectorlayers.desktop.UiDialog
import dev.ghosticus.vectorlayers.desktop.ViewMode
import java.awt.datatransfer.DataFlavor
import java.io.File

/** Root of the window: the current screen, dialogs, notices and the drop target for files. */
@Composable
fun App(state: AppState) {
    val snackbar = remember { SnackbarHostState() }
    var dropping by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        state.notices.collect { notice ->
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(notice.text, notice.actionLabel, withDismissAction = notice.actionLabel == null,
                duration = if (notice.actionLabel != null) SnackbarDuration.Long else SnackbarDuration.Short)
            if (result == SnackbarResult.ActionPerformed) notice.action?.invoke()
        }
    }
    val target = remember {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { dropping = true }
            override fun onExited(event: DragAndDropEvent) { dropping = false }
            override fun onEnded(event: DragAndDropEvent) { dropping = false }
            override fun onDrop(event: DragAndDropEvent): Boolean {
                dropping = false
                val transferable = event.awtTransferable
                if (!transferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return false
                @Suppress("UNCHECKED_CAST")
                val files = transferable.getTransferData(DataFlavor.javaFileListFlavor) as List<File>
                state.handleDrop(files.map { it.toPath() })
                return true
            }
        }
    }
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
        .dragAndDropTarget(shouldStartDragAndDrop = { true }, target = target)) {
        when (state.screen) {
            Screen.LIBRARY -> LibraryScreen(state)
            Screen.WORKSPACE -> Workspace(state)
        }
        if (dropping) DropOverlay()
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp)) { Snackbar(it) }
    }
    DialogHost(state)
}

@Composable
private fun DropOverlay() {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)).padding(24.dp)
        .border(3.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(24.dp)), contentAlignment = Alignment.Center) {
        Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primary) {
            Row(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Import, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onPrimary)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Drop to open", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimary)
                    Text("PNG, JPEG or WebP starts a new project · .imgsvg or a project folder is imported",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimary)
                }
            }
        }
    }
}

@Composable
private fun DialogHost(state: AppState) {
    val close = { state.dialog = null }
    when (val d = state.dialog) {
        null -> Unit
        is UiDialog.RenameLayer -> state.project?.state?.layer(d.id)?.let { layer ->
            TextInputDialog("Rename layer", layer.name, onDismiss = close) { state.edit(LayerEdit.Rename(layer.id, it)); close() }
        } ?: close()
        is UiDialog.RecolorLayer -> state.project?.let { p ->
            val layer = p.state.layer(d.id)
            if (layer == null) close() else
                ColorPickerDialog("Color of “${layer.name}”", layer.rgb, p.state.layers.map { it.rgb }, onDismiss = close) {
                    state.edit(LayerEdit.Recolor(layer.id, it)); close()
                }
        } ?: close()
        UiDialog.RenameProject -> state.project?.let { p ->
            TextInputDialog("Rename project", p.name, onDismiss = close) { state.renameOpenProject(it); close() }
        } ?: close()
        UiDialog.ConfirmReset -> ConfirmDialog("Reset to original?",
            "All layers return to the first conversion. You can undo this.", "Reset", onDismiss = close) { state.resetToOriginal(); close() }
        is UiDialog.RenameLibraryProject -> TextInputDialog("Rename project", d.name, onDismiss = close) { state.renameProject(d.id, it); close() }
        is UiDialog.DeleteLibraryProject -> ConfirmDialog("Delete “${d.name}”?",
            "The project, its source image and its edits are removed from this computer. Exported files are not affected. This cannot be undone.",
            "Delete", onDismiss = close) { state.deleteProject(d.id); close() }
        UiDialog.Shortcuts -> ShortcutsDialog(close)
        UiDialog.About -> AboutDialog(state, close)
    }
}

val SHORTCUTS = listOf(
    "Files" to listOf(
        "$primaryKey+O" to "New project from an image",
        "$primaryKey+Shift+O" to "Import a project (.imgsvg or folder)",
        "$primaryKey+Enter" to "Convert",
        "$primaryKey+S" to "Save now (projects also save automatically)",
        "$primaryKey+E" to "Export with the current settings",
        "$primaryKey+Shift+E" to "Export the selected layer",
        "$primaryKey+W" to "Close project and return to projects",
        "Drag and drop" to "Drop an image, .imgsvg package or project folder on the window"
    ),
    "Editing" to listOf(
        "$primaryKey+Z" to "Undo",
        (if (isMac) redoKeys else "Ctrl+Y or Ctrl+Shift+Z") to "Redo",
        "↑ / ↓" to "Select the layer above or below",
        "Alt+↑ / Alt+↓" to "Move the selected layer up or down",
        "H" to "Hide or show the selected layer",
        "L" to "Lock or unlock the selected layer",
        "F2" to "Rename the selected layer",
        "C" to "Change the selected layer's color",
        "Delete" to "Delete selected anchor, shape, or layer (undo restores it)",
        "Esc" to "Cancel active drag, clear selection, or cancel conversion"
    ),
    "View" to listOf(
        "1 – 5" to "Vector, Original, Compare, Layer, Outlines",
        "B" to "Outline the base silhouette",
        "Mouse wheel" to "Zoom around the pointer",
        "Drag (left or middle button)" to "Pan",
        "Double-click" to "Zoom in, or fit when zoomed",
        "$primaryKey+= / $primaryKey+−" to "Zoom in / out",
        "$primaryKey+0" to "Fit to view",
        "$primaryKey+1" to "Actual pixels (100%)",
        "Esc" to "Cancel a running conversion",
        "F1" to "This list"
    )
)

@Composable
private fun ShortcutsDialog(onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose, title = { Text("Keyboard and mouse") },
        text = {
            Column(Modifier.widthIn(min = 520.dp).verticalScroll(rememberScrollState())) {
                for ((group, items) in SHORTCUTS) {
                    SectionTitle(group)
                    for ((keys, action) in items) Row(Modifier.padding(vertical = 2.dp)) {
                        Text(keys, style = Mono, modifier = Modifier.width(210.dp))
                        Text(action, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } })
}

@Composable
private fun AboutDialog(state: AppState, onClose: () -> Unit) {
    AlertDialog(onDismissRequest = onClose, title = { Text("Img-to-SVG ${appVersion()}") },
        text = {
            Column(Modifier.widthIn(min = 460.dp)) {
                Text("Layered vector artwork from flat-color illustrations, for cutters, lasers and CAD. Works offline; " +
                    "nothing is uploaded.", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                InfoRow("Projects", state.env.projectsDir.toString())
                InfoRow("Java", "${System.getProperty("java.vendor")} ${System.getProperty("java.version")}")
                InfoRow("Runtime", System.getProperty("java.home"))
                Spacer(Modifier.height(12.dp))
                Hint("Third-party components and their licenses are listed in THIRD-PARTY-NOTICES.txt next to Img-to-SVG.exe.")
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } })
}

fun appVersion(): String = System.getProperty("jpackage.app-version") ?: "development build"

/**
 * Single-key shortcuts for the workspace. Modified combinations are menu accelerators instead, so
 * they work everywhere; plain keys are handled here only when no text field has used them.
 */
fun handleKey(state: AppState, event: KeyEvent): Boolean {
    if (event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isMetaPressed || state.dialog != null) return false
    if (event.key == Key.F1) { state.dialog = UiDialog.Shortcuts; return true }
    if (event.key == Key.Escape) {
        if (state.previewState != null) { state.cancelDrag(); return true }
        if (state.selectedAnchors.isNotEmpty() || state.selectedShapes.isNotEmpty() || state.selectedHole != null || state.selectedSegment != null) {
            state.clearSelection()
            return true
        }
        if (state.converting) { state.cancelConversion(); return true }
    }
    if (state.screen != Screen.WORKSPACE || state.project == null || state.staged != null) return false
    val id = state.selectedLayerId
    when (event.key) {
        Key.DirectionUp -> if (event.isAltPressed) state.moveLayer(1) else state.selectAdjacent(1)
        Key.DirectionDown -> if (event.isAltPressed) state.moveLayer(-1) else state.selectAdjacent(-1)
        Key.Backspace -> if (isMac) state.deleteContextual() else return false
        Key.Delete -> state.deleteContextual()
        Key.H -> state.toggleVisible()
        Key.L -> state.toggleLocked()
        Key.B -> state.outlineBase = !state.outlineBase
        Key.F2 -> state.dialog = id?.let { UiDialog.RenameLayer(it) }
        Key.C -> state.dialog = id?.let { UiDialog.RecolorLayer(it) }
        Key.One, Key.NumPad1 -> state.viewMode = ViewMode.VECTOR
        Key.Two, Key.NumPad2 -> state.viewMode = ViewMode.ORIGINAL
        Key.Three, Key.NumPad3 -> state.viewMode = ViewMode.COMPARE
        Key.Four, Key.NumPad4 -> state.viewMode = ViewMode.LAYER
        Key.Five, Key.NumPad5 -> state.viewMode = ViewMode.OUTLINES
        else -> return false
    }
    return true
}

/** Primary shortcuts that are not menu accelerators (alternate keys for the same commands). */
fun handlePrimaryKey(state: AppState, event: KeyEvent): Boolean {
    if (event.type != KeyEventType.KeyDown || !(if (isMac) event.isMetaPressed else event.isCtrlPressed) || state.dialog != null) return false
    return when {
        !isMac && event.key == Key.Z && event.isShiftPressed -> { state.redo(); true }
        event.key == Key.Plus || event.key == Key.NumPadAdd -> { state.canvas.zoomBy(1.25f); true }
        event.key == Key.NumPadSubtract -> { state.canvas.zoomBy(1 / 1.25f); true }
        event.key == Key.NumPadEnter -> { state.convert(); true }
        else -> false
    }
}

internal val primaryKey get() = if (isMac) "Cmd" else "Ctrl"
internal val redoKeys get() = if (isMac) "Cmd+Shift+Z" else "Ctrl+Y"

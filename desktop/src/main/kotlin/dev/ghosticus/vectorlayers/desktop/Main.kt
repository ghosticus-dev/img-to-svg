package dev.ghosticus.vectorlayers.desktop

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.MenuBar
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import dev.ghosticus.vectorlayers.desktop.platform.DesktopEnvironment
import dev.ghosticus.vectorlayers.desktop.platform.NativeDialogs
import dev.ghosticus.vectorlayers.desktop.ui.App
import dev.ghosticus.vectorlayers.desktop.ui.AppTheme
import dev.ghosticus.vectorlayers.desktop.ui.Logo
import dev.ghosticus.vectorlayers.desktop.ui.handlePrimaryKey
import dev.ghosticus.vectorlayers.desktop.ui.handleKey
import dev.ghosticus.vectorlayers.desktop.ui.primaryKey
import dev.ghosticus.vectorlayers.desktop.platform.isMac
import java.awt.Desktop
import java.awt.Dimension
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import java.nio.file.Path
import kotlin.system.exitProcess

/**
 * Entry point.
 *
 *     Img-to-SVG.exe [file]                     open an image, .imgsvg package or project folder
 *     Img-to-SVG.exe --data-dir <folder> ...    keep projects and settings in <folder>
 *     Img-to-SVG.exe --self-check <report-dir> [images...]
 *                                               verify decoding, conversion, projects and export
 *                                               headlessly, then exit (0 = passed)
 */
fun main(args: Array<String>) {
    var dataDir: String? = null
    var selfCheck: String? = null
    val files = mutableListOf<String>()
    var i = 0
    while (i < args.size) {
        when (val a = args[i]) {
            "--data-dir" -> dataDir = args.getOrNull(++i)
            "--self-check" -> selfCheck = args.getOrNull(++i) ?: "."
            else -> files += a
        }
        i++
    }
    if (selfCheck != null) exitProcess(SelfCheck.run(Path.of(selfCheck), files.map { Path.of(it) }, dataDir))

    val env = DesktopEnvironment(DesktopEnvironment.resolveDataDir(dataDir))
    env.log("start ${System.getProperty("jpackage.app-version") ?: "dev"} java=${System.getProperty("java.version")} home=${System.getProperty("java.home")}")
    var frame: Frame? = null
    val state = AppState(env, NativeDialogs { frame })

    application(exitProcessOnExit = true) {
        val scope = rememberCoroutineScope()
        val closing = remember { java.util.concurrent.atomic.AtomicBoolean() }
        val closeApp: () -> Unit = {
            if (closing.compareAndSet(false, true)) scope.launch {
                state.shutdown()
                exitApplication()
            }
        }
        if (isMac) DisposableEffect(Unit) {
            val desktop = Desktop.getDesktop()
            desktop.setQuitHandler { _, response ->
                // Defer termination to the same asynchronous save used by window close.
                response.cancelQuit()
                closeApp()
            }
            onDispose { desktop.setQuitHandler(null) }
        }
        val bounds = remember {
            if (isMac) GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
            else null
        }
        val width = minOf(1440, bounds?.width ?: 1440)
        val height = minOf(900, bounds?.height ?: 900)
        val windowState = rememberWindowState(size = DpSize(width.dp, height.dp), position = WindowPosition(Alignment.Center))
        val title = state.project?.name?.let { "$it — Img-to-SVG" }
            ?: state.staged?.let { "New project — Img-to-SVG" } ?: "Img-to-SVG"
        Window(
            onCloseRequest = closeApp,
            state = windowState,
            title = title,
            icon = rememberVectorPainter(Logo.vector),
            onPreviewKeyEvent = { handlePrimaryKey(state, it) },
            onKeyEvent = { handleKey(state, it) }
        ) {
            remember {
                frame = window
                window.minimumSize = Dimension(minOf(1100, width), minOf(680, height))
            }
            LaunchedEffect(Unit) {
                state.refreshLibrary()
                files.firstOrNull()?.let { Path.of(it) }?.takeIf { Files.exists(it) }?.let { state.handleDrop(listOf(it)) }
            }
            val inProject = state.project != null && state.staged == null
            MenuBar {
                Menu("File", mnemonic = 'F') {
                    Item("New from image…", shortcut = shortcut(Key.O), enabled = !state.converting) { state.openImageDialog() }
                    Item("Import project…", shortcut = shortcut(Key.O, shift = true)) { state.importProjectDialog() }
                    Separator()
                    Item("Convert", shortcut = shortcut(Key.Enter), enabled = state.staged != null && !state.converting) { state.convert() }
                    Item("Save", shortcut = shortcut(Key.S), enabled = inProject) { state.saveNow() }
                    Item("Export…", shortcut = shortcut(Key.E), enabled = inProject) { state.export() }
                    Item("Export selected layer…", shortcut = shortcut(Key.E, shift = true),
                        enabled = inProject && state.selectedLayerId != null) { state.export(state.selectedLayerId) }
                    Separator()
                    Item("Save project as package (.imgsvg)…", enabled = inProject) { state.project?.let { state.exportProjectPackage(it.id) } }
                    Item("Save project as folder…", enabled = inProject) { state.project?.let { state.exportProjectFolder(it.id) } }
                    Separator()
                    Item("Close project", shortcut = shortcut(Key.W), enabled = state.screen == Screen.WORKSPACE) { state.goToLibrary() }
                    Item("Exit", onClick = closeApp)
                }
                Menu("Edit", mnemonic = 'E') {
                    Item("Undo", shortcut = shortcut(Key.Z), enabled = inProject && state.canUndo) { state.undo() }
                    Item("Redo", shortcut = if (isMac) shortcut(Key.Z, shift = true) else shortcut(Key.Y), enabled = inProject && state.canRedo) { state.redo() }
                    Separator()
                    Item("Select all in layer  ($primaryKey+A)", enabled = inProject) { state.selectAllInLayers() }
                    Item("Clear selection  ($primaryKey+Shift+A)", enabled = inProject && state.selection.isNotEmpty()) { state.clearSelection() }
                    Item("Delete selected shapes", enabled = inProject && state.selection.isNotEmpty()) { state.deleteSelectedShapes() }
                    Separator()
                    Item("Rename project…", enabled = inProject) { state.dialog = UiDialog.RenameProject }
                    Item("Reset to original…", enabled = inProject) { state.dialog = UiDialog.ConfirmReset }
                    Item("Convert again with other settings…", enabled = inProject) { state.regenerate() }
                }
                Menu("View", mnemonic = 'V') {
                    for (mode in ViewMode.entries) RadioButtonItem(mode.label, selected = state.viewMode == mode, enabled = inProject) {
                        state.viewMode = mode
                    }
                    Separator()
                    CheckboxItem("Side panel", checked = state.sidePanelOpen, shortcut = shortcut(Key.Backslash), enabled = state.screen == Screen.WORKSPACE) { state.toggleSidePanel() }
                    CheckboxItem("Outline base silhouette", checked = state.outlineBase, enabled = inProject) { state.outlineBase = it }
                    Separator()
                    Item("Zoom in", shortcut = shortcut(Key.Equals)) { state.canvas.zoomBy(1.25f) }
                    Item("Zoom out", shortcut = shortcut(Key.Minus)) { state.canvas.zoomBy(1 / 1.25f) }
                    Item("Fit to view", shortcut = shortcut(Key.Zero)) { state.canvas.fit() }
                    Item("Actual pixels", shortcut = shortcut(Key.One)) { state.canvas.actualSize() }
                }
                Menu("Layer", mnemonic = 'L') {
                    val layer = state.selectedLayerId?.let { state.project?.state?.layer(it) }
                    val has = inProject && layer != null
                    val several = state.selectedLayers.size > 1
                    Item("New layer…", shortcut = shortcut(Key.N, shift = true), enabled = inProject) { state.dialog = UiDialog.NewLayer }
                    Item("Merge selected layers…", shortcut = shortcut(Key.M, shift = true), enabled = inProject && several) { state.dialog = UiDialog.MergeLayers }
                    Separator()
                    Item("Rename…", shortcut = KeyShortcut(Key.F2), enabled = has) { state.dialog = layer?.let { UiDialog.RenameLayer(it.id) } }
                    Item("Change color…", enabled = has) { state.dialog = layer?.let { UiDialog.RecolorLayer(it.id) } }
                    Item(if (layer?.visible == false) "Show" else "Hide", enabled = has) { state.toggleVisible() }
                    Item(if (layer?.locked == true) "Unlock" else "Lock", enabled = has) { state.toggleLocked() }
                    Separator()
                    Item("Move up", enabled = has && !layer!!.isBacking) { state.moveLayer(1) }
                    Item("Move down", enabled = has && !layer!!.isBacking) { state.moveLayer(-1) }
                    Item("Show base silhouette alone", enabled = inProject && state.project?.state?.backing != null) { state.showBaseAlone() }
                    Separator()
                    Item(if (several) "Delete ${state.selectedLayers.size} layers" else "Delete", enabled = has) { state.deleteSelectedLayers() }
                }
                Menu("Path", mnemonic = 'P') {
                    for (tool in EditTool.entries) RadioButtonItem("${tool.label} tool", selected = state.editTool == tool, enabled = inProject) { state.setTool(tool) }
                    Separator()
                    for (tool in RefineTool.entries) Item("${tool.label}…", enabled = inProject) { state.refine.open(tool) }
                }
                Menu("Help", mnemonic = 'H') {
                    Item("Keyboard shortcuts", shortcut = KeyShortcut(Key.F1)) { state.dialog = UiDialog.Shortcuts }
                    Item("Open projects folder") { state.reveal(env.projectsDir) }
                    Item("About Img-to-SVG") { state.dialog = UiDialog.About }
                }
            }
            AppTheme { App(state) }
        }
    }
}

private fun shortcut(key: Key, shift: Boolean = false) =
    KeyShortcut(key, ctrl = !isMac, meta = isMac, shift = shift)

package dev.ghosticus.vectorlayers.desktop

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
import dev.ghosticus.vectorlayers.desktop.ui.handleCtrlKey
import dev.ghosticus.vectorlayers.desktop.ui.handleKey
import java.awt.Dimension
import java.awt.Frame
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
        val windowState = rememberWindowState(size = DpSize(1440.dp, 900.dp), position = WindowPosition(Alignment.Center))
        val title = state.project?.name?.let { "$it — Img-to-SVG" }
            ?: state.staged?.let { "New project — Img-to-SVG" } ?: "Img-to-SVG"
        Window(
            onCloseRequest = closeApp,
            state = windowState,
            title = title,
            icon = rememberVectorPainter(Logo.vector),
            onPreviewKeyEvent = { handleCtrlKey(state, it) },
            onKeyEvent = { handleKey(state, it) }
        ) {
            remember { frame = window; window.minimumSize = Dimension(1100, 680) }
            LaunchedEffect(Unit) {
                state.refreshLibrary()
                files.firstOrNull()?.let { Path.of(it) }?.takeIf { Files.exists(it) }?.let { state.handleDrop(listOf(it)) }
            }
            val inProject = state.project != null && state.staged == null
            MenuBar {
                Menu("File", mnemonic = 'F') {
                    Item("New from image…", shortcut = KeyShortcut(Key.O, ctrl = true), enabled = !state.converting) { state.openImageDialog() }
                    Item("Import project…", shortcut = KeyShortcut(Key.O, ctrl = true, shift = true)) { state.importProjectDialog() }
                    Separator()
                    Item("Convert", shortcut = KeyShortcut(Key.Enter, ctrl = true), enabled = state.staged != null && !state.converting) { state.convert() }
                    Item("Save", shortcut = KeyShortcut(Key.S, ctrl = true), enabled = inProject) { state.saveNow() }
                    Item("Export…", shortcut = KeyShortcut(Key.E, ctrl = true), enabled = inProject) { state.export() }
                    Item("Export selected layer…", shortcut = KeyShortcut(Key.E, ctrl = true, shift = true),
                        enabled = inProject && state.selectedLayerId != null) { state.export(state.selectedLayerId) }
                    Separator()
                    Item("Save project as package (.imgsvg)…", enabled = inProject) { state.project?.let { state.exportProjectPackage(it.id) } }
                    Item("Save project as folder…", enabled = inProject) { state.project?.let { state.exportProjectFolder(it.id) } }
                    Separator()
                    Item("Close project", shortcut = KeyShortcut(Key.W, ctrl = true), enabled = state.screen == Screen.WORKSPACE) { state.goToLibrary() }
                    Item("Exit", onClick = closeApp)
                }
                Menu("Edit", mnemonic = 'E') {
                    Item("Undo", shortcut = KeyShortcut(Key.Z, ctrl = true), enabled = inProject && state.canUndo) { state.undo() }
                    Item("Redo", shortcut = KeyShortcut(Key.Y, ctrl = true), enabled = inProject && state.canRedo) { state.redo() }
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
                    CheckboxItem("Outline base silhouette", checked = state.outlineBase, enabled = inProject) { state.outlineBase = it }
                    Separator()
                    Item("Zoom in", shortcut = KeyShortcut(Key.Equals, ctrl = true)) { state.canvas.zoomBy(1.25f) }
                    Item("Zoom out", shortcut = KeyShortcut(Key.Minus, ctrl = true)) { state.canvas.zoomBy(1 / 1.25f) }
                    Item("Fit to view", shortcut = KeyShortcut(Key.Zero, ctrl = true)) { state.canvas.fit() }
                    Item("Actual pixels", shortcut = KeyShortcut(Key.One, ctrl = true)) { state.canvas.actualSize() }
                }
                Menu("Layer", mnemonic = 'L') {
                    val layer = state.selectedLayerId?.let { state.project?.state?.layer(it) }
                    val has = inProject && layer != null
                    Item("Rename…", shortcut = KeyShortcut(Key.F2), enabled = has) { state.dialog = layer?.let { UiDialog.RenameLayer(it.id) } }
                    Item("Change color…", enabled = has) { state.dialog = layer?.let { UiDialog.RecolorLayer(it.id) } }
                    Item(if (layer?.visible == false) "Show" else "Hide", enabled = has) { state.toggleVisible() }
                    Item(if (layer?.locked == true) "Unlock" else "Lock", enabled = has) { state.toggleLocked() }
                    Separator()
                    Item("Move up", enabled = has && !layer!!.isBacking) { state.moveLayer(1) }
                    Item("Move down", enabled = has && !layer!!.isBacking) { state.moveLayer(-1) }
                    Item("Show base silhouette alone", enabled = inProject && state.project?.state?.backing != null) { state.showBaseAlone() }
                    Separator()
                    Item("Delete", enabled = has) { state.deleteLayer() }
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

package dev.ghosticus.vectorlayers.desktop

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import dev.ghosticus.vectorlayers.core.Converter
import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.Vec
import dev.ghosticus.vectorlayers.core.edit.AnchorMode
import dev.ghosticus.vectorlayers.core.edit.AnchorRef
import dev.ghosticus.vectorlayers.core.edit.BooleanOps
import dev.ghosticus.vectorlayers.core.edit.DocumentCommands
import dev.ghosticus.vectorlayers.core.edit.GeometryCommandResult
import dev.ghosticus.vectorlayers.core.edit.GeometryCommands
import dev.ghosticus.vectorlayers.core.edit.GeometryValidator
import dev.ghosticus.vectorlayers.core.edit.HandleHit
import dev.ghosticus.vectorlayers.core.edit.LayerResult
import dev.ghosticus.vectorlayers.core.edit.RegionMode
import dev.ghosticus.vectorlayers.core.edit.ShapeRef
import dev.ghosticus.vectorlayers.core.edit.ValidationIssue
import dev.ghosticus.vectorlayers.core.edit.detectAnchorMode
import dev.ghosticus.vectorlayers.core.edit.hitTestShape
import dev.ghosticus.vectorlayers.core.edit.shapeDescendants
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.EditResult
import dev.ghosticus.vectorlayers.core.project.EditState
import dev.ghosticus.vectorlayers.core.project.ExportPlan
import dev.ghosticus.vectorlayers.core.project.ExportPrefs
import dev.ghosticus.vectorlayers.core.project.ExportRequest
import dev.ghosticus.vectorlayers.core.project.ExportScope
import dev.ghosticus.vectorlayers.core.project.LayerEdit
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.core.project.ProjectExport
import dev.ghosticus.vectorlayers.core.project.ProjectFormatException
import dev.ghosticus.vectorlayers.core.project.ProjectListing
import dev.ghosticus.vectorlayers.core.project.ProjectPackage
import dev.ghosticus.vectorlayers.core.project.ProjectStore
import dev.ghosticus.vectorlayers.core.project.ProjectSummary
import dev.ghosticus.vectorlayers.core.project.apply
import dev.ghosticus.vectorlayers.core.workflow.BackgroundChoice
import dev.ghosticus.vectorlayers.core.workflow.ConversionMessages
import dev.ghosticus.vectorlayers.core.workflow.ConversionOptions
import dev.ghosticus.vectorlayers.core.workflow.ConversionProgress
import dev.ghosticus.vectorlayers.core.workflow.ImageImport
import dev.ghosticus.vectorlayers.core.workflow.ImportException
import dev.ghosticus.vectorlayers.core.workflow.ImportedSource
import dev.ghosticus.vectorlayers.core.workflow.ProjectSession
import dev.ghosticus.vectorlayers.desktop.platform.DesktopDialogs
import dev.ghosticus.vectorlayers.desktop.platform.DesktopEnvironment
import dev.ghosticus.vectorlayers.desktop.platform.DesktopFiles
import dev.ghosticus.vectorlayers.desktop.platform.Images
import dev.ghosticus.vectorlayers.desktop.platform.PathCache
import dev.ghosticus.vectorlayers.desktop.platform.SkiaRasterDecoder
import dev.ghosticus.vectorlayers.desktop.platform.Thumbnails
import dev.ghosticus.vectorlayers.desktop.ui.CanvasState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale

enum class Screen { LIBRARY, WORKSPACE }

enum class EditTool(val label: String) {
    INSPECT("Inspect"),
    SHAPE("Shape"),
    AREA("Area"),
    NODE("Node")
}

enum class ViewMode(val label: String, val help: String) {
    VECTOR("Vector", "All visible layers, as they will be exported"),
    ORIGINAL("Original", "The imported image"),
    COMPARE("Compare", "Original on the left, vector on the right of the divider"),
    LAYER("Layer", "The selected layer alone, with the others faint"),
    OUTLINES("Outlines", "Cut paths only; the selected layer is highlighted")
}

enum class SaveStatus { SAVED, PENDING, FAILED }

/** A message for the status area, with an optional action such as revealing an exported file. */
data class Notice(val id: Int, val text: String, val actionLabel: String? = null, val action: (() -> Unit)? = null)

/** Dialogs any part of the window (or a keyboard shortcut) can ask for; one shows at a time. */
sealed interface UiDialog {
    data class RenameLayer(val id: String) : UiDialog
    data class RecolorLayer(val id: String) : UiDialog
    data object NewLayer : UiDialog
    data object NewLayerFromSelection : UiDialog
    data object MergeLayers : UiDialog
    data object RenameProject : UiDialog
    data object ConfirmReset : UiDialog
    data class RenameLibraryProject(val id: String, val name: String) : UiDialog
    data class DeleteLibraryProject(val id: String, val name: String) : UiDialog
    data object Shortcuts : UiDialog
    data object About : UiDialog
}

/** A decoded image waiting for conversion, with a displayable preview. */
class StagedImage(val source: ImportedSource, val preview: ImageBitmap)

internal val Project.size get() = RasterSize(source.width, source.height)

/** What the last conversion cost, for the status bar and the log. */
data class ConversionStats(val millis: Long, val peakHeapMb: Double, val layers: Int)

/**
 * The desktop application's state and actions. Everything the window shows is Compose state read
 * on the UI thread; slow work (decoding, conversion, saving, export) runs on background
 * dispatchers. All rules and data handling come from `core`; this class only sequences them
 * and supplies the desktop adapters: Skia decoding, native file dialogs and a per-user store.
 */
class AppState(
    val env: DesktopEnvironment,
    private val dialogs: DesktopDialogs,
    private val main: CoroutineDispatcher = Dispatchers.Main,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    private val saveDelayMs: Long = 350
) {
    val store = ProjectStore(env.projectsDir)
    val paths = PathCache()
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val background = CoroutineScope(SupervisorJob() + io)

    var screen by mutableStateOf(Screen.LIBRARY)
        private set

    // ---- Notices ----
    val notices = MutableSharedFlow<Notice>(extraBufferCapacity = 16)
    var lastNotice by mutableStateOf<Notice?>(null)
        private set
    private var noticeCount = 0

    fun say(text: String, actionLabel: String? = null, action: (() -> Unit)? = null) {
        val notice = Notice(++noticeCount, text, actionLabel, action)
        lastNotice = notice
        notices.tryEmit(notice)
    }

    var dialog by mutableStateOf<UiDialog?>(null)

    // ---- Library ----
    var library by mutableStateOf<ProjectListing?>(null)
        private set
    var lastOpenedId by mutableStateOf(env.setting(LAST_PROJECT))
        private set
    private val thumbnailCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, ImageBitmap?>>()
    private var recovered = false

    fun refreshLibrary(): Job = scope.launch {
        library = try {
            withContext(io) {
                if (!recovered) { store.recover(); recovered = true }
                store.list()
            }
        } catch (e: Exception) {
            say("Could not read saved projects: ${e.message}")
            ProjectListing(emptyList(), emptyList())
        }
    }

    /** The project's stored thumbnail, decoded once per modification. */
    suspend fun loadThumbnail(summary: ProjectSummary): ImageBitmap? {
        thumbnailCache[summary.id]?.let { (modified, image) -> if (modified == summary.modifiedAt) return image }
        val path = summary.thumbnail ?: return null
        val image = withContext(io) { runCatching { Images.decode(Files.readAllBytes(path)) }.getOrNull() }
        thumbnailCache[summary.id] = summary.modifiedAt to image
        return image
    }

    fun renameProject(id: String, name: String) = libraryAction("Renamed") { store.rename(id, name) }
    fun duplicateProject(id: String) = libraryAction("Duplicated") { store.duplicate(id) }
    fun deleteProject(id: String) = libraryAction("Deleted") {
        store.delete(id)
        if (lastOpenedId == id) {
            env.setSetting(LAST_PROJECT, null)
            lastOpenedId = null
        }
    }

    private fun libraryAction(done: String, action: () -> Unit): Job = scope.launch {
        try {
            withContext(io) { action() }
            say(done)
        } catch (e: IllegalArgumentException) {
            say(e.message ?: "Invalid input")
        } catch (e: Exception) {
            say("That did not work: ${e.message}")
        }
        refreshLibrary().join()
    }

    // ---- Moving projects between libraries and platforms ----
    fun importProjectDialog(): Job? {
        val path = dialogs.openProject(env.setting(LAST_PROJECT_DIR)?.let { Path.of(it) }) ?: return null
        return importProject(path)
    }

    /** Adds a package (.imgsvg), a project folder, or the folder of a chosen project.json, then opens it. */
    fun importProject(path: Path): Job = scope.launch {
        try {
            val imported = withContext(io) {
                val name = path.fileName?.toString().orEmpty()
                when {
                    Files.isDirectory(path) -> ProjectPackage.importFolder(store, path)
                    name.equals(ProjectStore.STATE, ignoreCase = true) -> ProjectPackage.importFolder(store, path.toAbsolutePath().parent)
                    else -> Files.newInputStream(path).buffered().use { ProjectPackage.read(store, it) }
                }
            }
            env.setSetting(LAST_PROJECT_DIR, path.toAbsolutePath().parent?.toString())
            say(if (imported.newId) "Imported “${imported.project.name}” as a copy; the library already had this project."
                else "Imported “${imported.project.name}”")
            refreshLibrary().join()
            openProject(imported.project.id).join()
        } catch (e: ProjectFormatException) {
            say("This project could not be imported: ${e.message}")
        } catch (e: Exception) {
            say("This project could not be imported: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Saves project [id] as a single portable package. */
    fun exportProjectPackage(id: String): Job? {
        val name = runCatching { store.load(id).project.name }.getOrNull() ?: return null
        val target = dialogs.saveFile(env.setting(LAST_PROJECT_DIR)?.let { Path.of(it) },
            "${ProjectExport.fileStem(name)}.${ProjectPackage.EXTENSION}", ProjectPackage.EXTENSION) ?: return null
        return scope.launch {
            if (project?.id == id) flushSave()
            try {
                withContext(io) {
                    val tmp = target.resolveSibling(".${target.fileName}.${System.nanoTime()}.tmp")
                    try {
                        Files.newOutputStream(tmp).buffered().use { ProjectPackage.write(store, id, it) }
                        Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    } finally {
                        Files.deleteIfExists(tmp)
                    }
                }
                env.setSetting(LAST_PROJECT_DIR, target.parent?.toString())
                say("Saved package ${target.fileName}", "Show") { reveal(target) }
            } catch (e: Exception) {
                say("The package could not be written: ${e.message}")
            }
        }
    }

    /** Copies project [id] as a plain project folder (the same layout every platform stores). */
    fun exportProjectFolder(id: String): Job? {
        val name = runCatching { store.load(id).project.name }.getOrNull() ?: return null
        val requested = dialogs.saveFolder(env.setting(LAST_PROJECT_DIR)?.let { Path.of(it) },
            "${ProjectExport.fileStem(name)}-project") ?: return null
        return scope.launch {
            if (project?.id == id) flushSave()
            try {
                val folder = withContext(io) {
                    var target = requested
                    var n = 2
                    while (Files.exists(target)) target = requested.resolveSibling("${requested.fileName} (${n++})")
                    ProjectPackage.writeFolder(store, id, target)
                    target
                }
                say("Saved project folder ${folder.fileName}", "Show") { reveal(folder) }
            } catch (e: Exception) {
                say("The project folder could not be written: ${e.message}")
            }
        }
    }

    // ---- Import and conversion settings ----
    var importing by mutableStateOf(false)
        private set
    var staged by mutableStateOf<StagedImage?>(null)
        private set
    var importError by mutableStateOf<String?>(null)
        private set
    var options by mutableStateOf(ConversionOptions())
    val progress = MutableStateFlow<ConversionProgress?>(null)
    var conversionError by mutableStateOf<String?>(null)
        private set
    var lastConversion by mutableStateOf<ConversionStats?>(null)
        private set
    private var convertJob: Job? = null
    var regenerating by mutableStateOf<Project?>(null)
        private set
    val converting get() = convertJob?.isActive == true

    fun openImageDialog(): Job? {
        if (importing || converting) return null
        val path = dialogs.openImage(env.setting(LAST_IMAGE_DIR)?.let { Path.of(it) }) ?: return null
        return importImage(path)
    }

    /** Reads and validates an image file, then shows the conversion settings for it. */
    fun importImage(path: Path): Job? {
        if (importing || converting) return null
        importing = true
        importError = null
        conversionError = null
        return scope.launch {
            if (project != null) closeProject(toLibrary = false).join()
            regenerating = null
            staged = null
            screen = Screen.WORKSPACE
            try {
                val image = withContext(io) {
                    val bytes = DesktopFiles.readImage(path)
                    val source = ImageImport.decode(bytes, path.fileName.toString(), SkiaRasterDecoder)
                    StagedImage(source, Images.preview(source.raster))
                }
                staged = image
                options = ConversionOptions(name = image.source.suggestedName)
                sourceTools.reset()
                env.setSetting(LAST_IMAGE_DIR, path.toAbsolutePath().parent?.toString())
            } catch (e: ImportException) {
                importError = e.message
            } catch (e: OutOfMemoryError) {
                importError = "Not enough memory to open this image."
            } catch (e: Exception) {
                importError = "The image could not be opened."
                env.log("import failed: $e")
            } finally {
                importing = false
            }
        }
    }

    /** Files dropped on the window: an image starts a new project; a package or project folder is imported. */
    fun handleDrop(paths: List<Path>) {
        val path = paths.firstOrNull() ?: return
        val name = path.fileName?.toString().orEmpty().lowercase(Locale.ROOT)
        when {
            Files.isDirectory(path) || name.endsWith(".${ProjectPackage.EXTENSION}") || name == ProjectStore.STATE -> importProject(path)
            else -> importImage(path)
        }
        if (paths.size > 1) say("Only the first of ${paths.size} dropped files was opened.")
    }

    fun pickBackground(x: Int, y: Int) {
        val img = staged ?: return
        if (converting || x !in 0 until img.source.width || y !in 0 until img.source.height) return
        options = options.copy(background = BackgroundChoice.MANUAL, manualRgb = img.source.pixel(x, y) and 0xffffff)
    }

    fun convert(): Job? {
        val img = staged ?: return null
        if (converting) return null
        val name = try { Project.cleanName(options.name.ifBlank { "Untitled" }) } catch (e: IllegalArgumentException) {
            conversionError = e.message
            return null
        }
        val settings = options.toSettings()
        val previous = regenerating
        conversionError = null
        progress.value = ConversionProgress("Preparing", 0f)
        val job = scope.launch {
            val sampler = MemorySampler().also { it.start() }
            val started = System.nanoTime()
            try {
                val (created, stats) = withContext(compute) {
                    val job = coroutineContext.job
                    val result = Converter().convert(img.source.raster, settings) { stage, fraction ->
                        job.ensureActive()
                        progress.value = ConversionProgress.of(stage, fraction)
                    }
                    ensureActive()
                    val millis = (System.nanoTime() - started) / 1_000_000
                    sampler.finish()
                    progress.value = ConversionProgress("Saving project", 0.95f)
                    // Saving is atomic; once started it completes even if the conversion is canceled.
                    val project = withContext(io + NonCancellable) {
                        store.create(name, img.source.toSourceImage(), img.source.bytes, result.original,
                            previous?.export ?: ExportPrefs())
                    }
                    val stats = ConversionStats(millis, sampler.peakMb, result.original.layers.size)
                    env.log(String.format(Locale.ROOT, "convert %s %dx%d %s/%s layers=%d segment=%.0fms trace=%.0fms total=%dms heapPeak=%.1fMB heapBase=%.1fMB",
                        img.source.formatLabel, img.source.width, img.source.height, settings.preset, settings.layerMode,
                        stats.layers, result.segmentationNs / 1e6, result.tracingNs / 1e6, millis, sampler.peakMb, sampler.baseMb))
                    project to stats
                }
                writeThumbnail(created)
                progress.value = null
                lastConversion = stats
                regenerating = null
                staged = null
                show(created, img.preview, recovered = false)
                say(if (previous != null) "New version saved. “${previous.name}” is unchanged."
                    else String.format(Locale.ROOT, "Converted in %.1f s and saved", stats.millis / 1000.0))
            } catch (e: CancellationException) {
                progress.value = null
                say("Conversion canceled")
            } catch (e: OutOfMemoryError) {
                progress.value = null
                conversionError = ConversionMessages.OUT_OF_MEMORY
            } catch (e: Exception) {
                progress.value = null
                conversionError = ConversionMessages.describe(e)
                env.log("conversion failed: $e")
            } finally {
                sampler.finish()
            }
        }
        convertJob = job
        return job
    }

    fun cancelConversion() {
        val job = convertJob ?: return
        if (!job.isActive) return
        progress.value = progress.value?.copy(stage = "Canceling", cancelling = true)
        job.cancel()
    }

    /** Opens the conversion settings for the open project's source. The project itself is left unchanged. */
    fun regenerate(): Job? {
        val current = project ?: return null
        if (converting) return null
        return scope.launch {
            flushSave()
            try {
                val image = withContext(io) {
                    val source = ImageImport.decode(store.readSource(current.id), current.source.displayName, SkiaRasterDecoder)
                    StagedImage(source, sourceImage ?: Images.preview(source.raster))
                }
                regenerating = current
                staged = image
                importError = null
                conversionError = null
                options = ConversionOptions.from(current.original.settings, ConversionMessages.regeneratedName(current.name, Project.MAX_NAME))
                detachProject()
                sourceTools.reset()
                screen = Screen.WORKSPACE
            } catch (e: Exception) {
                say("The stored image could not be read: ${e.message}")
            }
        }
    }

    /** Leaves the settings for a new conversion: back to the project being reconverted, or to the library. */
    fun discardStaged(): Job = scope.launch {
        if (converting) cancelConversion()
        val back = regenerating
        staged = null
        importError = null
        conversionError = null
        regenerating = null
        if (back != null) openProject(back.id).join() else goToLibrary()
    }

    // ---- Open project ----
    var project by mutableStateOf<Project?>(null)
        private set
    @Volatile private var session: ProjectSession? = null
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    private var activeLayer by mutableStateOf<String?>(null)
    /** The layer that commands and node editing act on. Setting it also makes it the only selected layer. */
    var selectedLayerId: String?
        get() = activeLayer
        set(id) {
            activeLayer = id
            selectedLayers = setOfNotNull(id)
            layerPivot = id
        }
    /** Every layer selected in the list, including the active one. */
    var selectedLayers by mutableStateOf<Set<String>>(emptySet())
        private set
    private var layerPivot: String? = null
    var viewMode by mutableStateOf(ViewMode.VECTOR)
    var compareFraction by mutableFloatStateOf(0.5f)
    var outlineBase by mutableStateOf(true)
    // ---- Interactive Vector Editing (Phase III) ----
    var editTool by mutableStateOf(EditTool.INSPECT)
    /** Selected shapes on any layer; the canvas and the shape list both read this. */
    var selection by mutableStateOf<Set<ShapeRef>>(emptySet())
        private set
    private var shapePivot: ShapeRef? = null
    /** The selected shapes of the active layer, by exterior contour. */
    val selectedShapes: Set<Int> get() = selection.filter { it.layerId == activeLayer }.mapTo(LinkedHashSet()) { it.root }
    /** Area tool: freeform instead of rectangle, shapes that only touch, and all layers or the selected ones. */
    var areaLasso by mutableStateOf(false)
    var areaIntersecting by mutableStateOf(false)
    var areaAllLayers by mutableStateOf(true)
    /** Outline being drawn with the area tool, in image pixels. */
    var marquee by mutableStateOf<List<Vec>?>(null)
    /** Simplify, smooth and round, with their preview. */
    val refine = RefineState(this)
    /** Conversion area and background preview for an image that is not converted yet. */
    val sourceTools = SourceTools(this, compute)
    var selectedHole by mutableStateOf<Int?>(null)
    var selectedAnchors by mutableStateOf<Set<AnchorRef>>(emptySet())
    var selectedSegment by mutableStateOf<Pair<Int, Int>?>(null)
    var linkSharedBoundaries by mutableStateOf(false)
    var fragmentThresholdPx2 by mutableStateOf(25.0)
    var previewFragments by mutableStateOf(false)
    var backingWarnings by mutableStateOf<List<ValidationIssue>>(emptyList())
        private set
    /** Transient preview state while dragging; never adds undo entries or triggers saves. */
    var previewState by mutableStateOf<EditState?>(null)
        private set
    val currentDisplayState: EditState? get() = previewState ?: refine.preview ?: project?.state
    /** Changes when a drag is canceled, so the canvas stops following it. */
    var dragSerial = 0
        private set

    // ---- Panels ----
    /** The left panel's settings live in this class, so collapsing it loses nothing. */
    var sidePanelOpen by mutableStateOf(env.setting(SIDE_PANEL) != "collapsed")
        private set
    var advancedOpen by mutableStateOf(false)
    val settingsScroll = ScrollState(0)
    val exportScroll = ScrollState(0)

    fun toggleSidePanel() {
        canvas.keepRightEdge()
        sidePanelOpen = !sidePanelOpen
        env.setSetting(SIDE_PANEL, if (sidePanelOpen) null else "collapsed")
    }
    var sourceImage by mutableStateOf<ImageBitmap?>(null)
        private set
    var saveStatus by mutableStateOf(SaveStatus.SAVED)
        private set
    var opening by mutableStateOf(false)
        private set
    /** Zoom and pan of the central canvas, shared by the toolbar, status bar and shortcuts. */
    val canvas = CanvasState()

    private val saveLock = Mutex()
    private var pendingSave: Job? = null

    fun openProject(id: String): Job = scope.launch {
        if (opening) return@launch
        if (project?.id == id && staged == null) { screen = Screen.WORKSPACE; return@launch }
        opening = true
        try {
            if (project != null) closeProject(toLibrary = false).join()
            val (loaded, image) = withContext(io) {
                val loaded = store.load(id)
                val bytes = store.readSource(id)
                val image = try { Images.preview(SkiaRasterDecoder.decode(bytes)) } catch (e: Exception) { null }
                loaded to image
            }
            staged = null
            regenerating = null
            show(loaded.project, image, loaded.recoveredFromBackup)
        } catch (e: OutOfMemoryError) {
            say("Not enough memory to open this project.")
        } catch (e: Exception) {
            say("This project could not be opened: ${e.message}")
            refreshLibrary()
        } finally {
            opening = false
        }
    }

    private fun show(p: Project, image: ImageBitmap?, recovered: Boolean) {
        paths.clear()
        project = p
        session = ProjectSession(p)
        syncHistory()
        sourceImage = image
        selectedLayerId = p.state.layers.lastOrNull { it.visible }?.id ?: p.state.layers.lastOrNull()?.id
        viewMode = ViewMode.VECTOR
        editTool = EditTool.INSPECT
        refine.close()
        clearSelection()
        refreshBackingWarnings(p)
        saveStatus = SaveStatus.SAVED
        screen = Screen.WORKSPACE
        lastOpenedId = p.id
        env.setSetting(LAST_PROJECT, p.id)
        canvas.fit()
        if (recovered) say("The last save was incomplete. The previous saved state was restored.")
    }

    fun edit(edit: LayerEdit): EditResult {
        val s = session ?: return EditResult.Unchanged
        val result = s.apply(edit)
        when (result) {
            EditResult.Applied -> commit()
            EditResult.Unchanged -> Unit
            is EditResult.Rejected -> say(result.reason)
        }
        return result
    }

    fun undo() { if (session?.undo() == true) commit() }
    fun redo() { if (session?.redo() == true) commit() }

    fun resetToOriginal() {
        val s = session ?: return
        if (s.resetToOriginal() == EditResult.Applied) commit()
        say("Reset to the original conversion. Undo restores your edits.")
    }

    fun renameOpenProject(name: String) {
        val s = session ?: return
        try { s.rename(name) } catch (e: IllegalArgumentException) {
            say(e.message ?: "Invalid name")
            return
        }
        commit()
    }

    // Layer shortcuts used by the panel, the menus and the keyboard.
    private fun selected() = selectedLayerId?.let { project?.state?.layer(it) }
    fun toggleVisible(id: String? = selectedLayerId) { project?.state?.layer(id ?: return)?.let { edit(LayerEdit.SetVisible(it.id, !it.visible)) } }
    fun toggleLocked(id: String? = selectedLayerId) { project?.state?.layer(id ?: return)?.let { edit(LayerEdit.SetLocked(it.id, !it.locked)) } }
    fun moveLayer(offset: Int, id: String? = selectedLayerId) { edit(LayerEdit.Move(id ?: return, offset)) }
    fun deleteLayer(id: String? = selectedLayerId) {
        val layer = project?.state?.layer(id ?: return) ?: return
        if (edit(LayerEdit.Delete(layer.id)) == EditResult.Applied) say("Deleted “${layer.name}”", "Undo") { undo() }
    }

    /** Moves the selection through the stack; positive goes up (toward the top layer). */
    fun selectAdjacent(direction: Int) {
        val layers = project?.state?.layers ?: return
        if (layers.isEmpty()) return
        val index = layers.indexOfFirst { it.id == selectedLayerId }
        selectedLayerId = layers[(if (index < 0) layers.lastIndex else index + direction).coerceIn(0, layers.lastIndex)].id
    }

    fun showBaseAlone() {
        val base = project?.state?.backing ?: run { say("This project has no base silhouette"); return }
        selectedLayerId = base.id
        clearSelection()
        viewMode = ViewMode.LAYER
    }

    // ---- Phase III Editing Commands ----

    fun projectSize(): RasterSize? = project?.let { RasterSize(it.source.width, it.source.height) }
    fun projectLayerMode(): LayerMode = project?.original?.settings?.layerMode ?: LayerMode.STACKED

    /**
     * Selects a layer in the list. [toggle] adds or removes it from a multiple selection and [range]
     * extends the selection from the last layer clicked. The last layer picked becomes the active one.
     */
    fun selectLayer(id: String, toggle: Boolean = false, range: Boolean = false) {
        val layers = project?.state?.layers ?: return
        when {
            range -> {
                val from = layers.indexOfFirst { it.id == (layerPivot ?: activeLayer) }
                val to = layers.indexOfFirst { it.id == id }
                if (from < 0 || to < 0) { selectedLayerId = id; return }
                activeLayer = id
                selectedLayers = layers.subList(minOf(from, to), maxOf(from, to) + 1).mapTo(LinkedHashSet()) { it.id }
            }
            toggle -> {
                val next = if (id in selectedLayers) selectedLayers - id else selectedLayers + id
                activeLayer = if (id in next) id else next.lastOrNull()
                selectedLayers = next
                layerPivot = id
            }
            else -> {
                if (activeLayer != id) clearSelection()
                selectedLayerId = id
            }
        }
    }

    fun clearSelection() {
        selection = emptySet()
        selectedHole = null
        selectedAnchors = emptySet()
        selectedSegment = null
        previewState = null
    }

    fun setTool(tool: EditTool) {
        if (editTool != tool) {
            cancelDrag()
            editTool = tool
            if (tool != EditTool.NODE) {
                selectedAnchors = emptySet()
                selectedSegment = null
            }
            if (tool == EditTool.INSPECT) clearSelection() else if (tool == EditTool.NODE && selectedShapes.isEmpty()) {
                // Auto-select first shape if layer has few shapes so anchors are immediately accessible.
                val layer = selected()
                if (layer != null && layer.rings.count { !it.hole } == 1) {
                    val root = layer.rings.indexOfFirst { !it.hole }
                    if (root >= 0) selection = setOf(ShapeRef(layer.id, root))
                }
            }
        }
    }

    /** Selects a shape on any layer and makes its layer active, so the canvas and the lists agree. */
    fun selectShape(ref: ShapeRef, toggle: Boolean = false) {
        selectShapes(if (!toggle) setOf(ref) else if (ref in selection) selection - ref else selection + ref,
            active = if (toggle && ref in selection) null else ref.layerId)
        shapePivot = ref
    }

    fun selectShape(rootIndex: Int, additive: Boolean = false) { selectedLayerId?.let { selectShape(ShapeRef(it, rootIndex), additive) } }

    /** Extends the selection in the shape list from the last shape clicked to [ref]. */
    fun selectShapeRange(ref: ShapeRef, order: List<ShapeRef>) {
        val from = order.indexOf(shapePivot ?: selection.lastOrNull { it.layerId == ref.layerId })
        val to = order.indexOf(ref)
        if (from < 0 || to < 0) return selectShape(ref)
        selectShapes(selection + order.subList(minOf(from, to), maxOf(from, to) + 1), ref.layerId)
    }

    fun selectShapes(refs: Set<ShapeRef>, active: String? = refs.lastOrNull()?.layerId) {
        selectedHole = null
        selectedAnchors = emptySet()
        selectedSegment = null
        selection = refs
        if (active != null && active != activeLayer) selectedLayerId = active
    }

    /** Selects every shape of the selected layers. */
    fun selectAllInLayers() {
        val p = project ?: return
        if (editTool == EditTool.INSPECT || editTool == EditTool.NODE) setTool(EditTool.SHAPE)
        val refs = p.state.layers.filter { it.id in selectedLayers }.flatMapTo(LinkedHashSet()) { DocumentCommands.shapesIn(it) }
        if (refs.isEmpty()) say("The selected layer is empty.") else selectShapes(refs, activeLayer)
    }

    /** Selects by a drawn outline, in image pixels. Hidden and locked layers are left out. */
    fun selectRegion(outline: List<Vec>, add: Boolean = false, subtract: Boolean = false) {
        val state = project?.state ?: return
        val found = DocumentCommands.shapesInRegion(state, outline, if (areaIntersecting) RegionMode.INTERSECTING else RegionMode.ENCLOSED,
            if (areaAllLayers) null else selectedLayers)
        if (found.isEmpty() && !areaIntersecting && !add && !subtract)
            say("No whole shape lies inside that area. Turn on “Touching” to include shapes that cross it.")
        selectShapes(when { subtract -> selection - found; add -> selection + found; else -> found },
            active = if (subtract) null else found.lastOrNull()?.layerId?.takeIf { id -> found.none { it.layerId == activeLayer } || id == activeLayer })
    }

    fun selectHole(holeIndex: Int?) {
        selectedHole = holeIndex
        if (holeIndex != null) {
            selection = emptySet()
            selectedAnchors = emptySet()
            selectedSegment = null
        }
    }

    fun selectAnchor(ref: AnchorRef, additive: Boolean = false) {
        selectedSegment = null
        selectedAnchors = if (additive) {
            if (ref in selectedAnchors) selectedAnchors - ref else selectedAnchors + ref
        } else {
            setOf(ref)
        }
    }

    fun visibleRingIndicesForNodeEdit(): Set<Int> {
        val layer = selected() ?: return emptySet()
        if (selectedShapes.isNotEmpty()) {
            return selectedShapes.flatMap { shapeDescendants(layer.rings, it) }.toSet()
        }
        val hole = selectedHole
        if (hole != null && hole in layer.rings.indices) return setOf(hole)
        // Only show all rings if there are at most 3 contours to avoid clutter.
        return if (layer.rings.size <= 3) layer.rings.indices.toSet() else emptySet()
    }

    fun updateDragPreview(next: EditState?) {
        previewState = next
    }

    fun cancelDrag() {
        previewState = null
        marquee = null
        dragSerial++
    }

    internal fun applyCommand(result: GeometryCommandResult, onApplied: (() -> Unit)? = null): Boolean {
        previewState = null
        return when (result) {
            is GeometryCommandResult.Ready -> {
                val res = edit(result.edit)
                if (res == EditResult.Applied) {
                    result.selection?.let { chosen -> selectShapes(chosen, chosen.lastOrNull()?.layerId?.takeIf { id -> chosen.none { it.layerId == activeLayer } }) }
                    onApplied?.invoke()
                    if (result.warnings.isNotEmpty()) say(result.warnings.first().message)
                    true
                } else {
                    false
                }
            }
            is GeometryCommandResult.Rejected -> {
                say(result.reason)
                false
            }
        }
    }

    fun commitPreviewEdit(layerId: String, nextState: EditState) {
        val size = projectSize() ?: return
        val mode = projectLayerMode()
        val p = project ?: return
        val updatedLayer = nextState.layer(layerId)
        previewState = null
        if (updatedLayer == null) return
        val report = if (linkSharedBoundaries && mode == LayerMode.SEPARATED) {
            GeometryValidator.validateState(nextState, size, mode, checkBackingContainment = false)
        } else {
            GeometryValidator.validateLayer(updatedLayer, size)
        }
        if (!report.isValid) {
            say(report.errors.first().message)
            return
        }
        val editCmd = if (linkSharedBoundaries && mode == LayerMode.SEPARATED) {
            LayerEdit.Replace(nextState)
        } else {
            LayerEdit.ReplaceRings(layerId, updatedLayer.rings)
        }
        if (edit(editCmd) == EditResult.Applied) {
            val warn = if (mode == LayerMode.STACKED && nextState.backing != null) {
                GeometryValidator.checkOverlaysWithinBacking(nextState, size)
            } else emptyList()
            if (warn.isNotEmpty()) say(warn.first().message)
        }
    }

    fun moveSelectedShapesBy(dx: Double, dy: Double) {
        val p = project ?: return
        applyCommand(DocumentCommands.translateShapes(p.state, selection, dx, dy, p.size, projectLayerMode()))
    }

    /** Scales the selection about [origin], or its own center. */
    fun resizeSelectedShapes(sx: Double, sy: Double, origin: Vec? = null) {
        val p = project ?: return
        applyCommand(DocumentCommands.scaleShapes(p.state, selection, sx, sy, p.size, projectLayerMode(), origin))
    }

    fun deleteSelectedShapes() {
        val p = project ?: return
        val count = selection.size
        if (applyCommand(DocumentCommands.deleteShapes(p.state, selection, p.size, projectLayerMode()))) {
            clearSelection()
            say("Deleted ${shapes(count)}", "Undo") { undo() }
        }
    }

    /** Moves the selected shapes, from any layers, to another layer and keeps them selected there. */
    fun moveSelectedShapesToLayer(targetLayerId: String) {
        val p = project ?: return
        val count = selection.count { it.layerId != targetLayerId }
        if (applyCommand(DocumentCommands.moveToLayer(p.state, selection, targetLayerId, p.size, projectLayerMode())))
            project?.state?.layer(targetLayerId)?.let { target ->
                say("Moved ${shapes(count)} to “${target.name}”" + if (target.visible) "" else ", which is hidden", "Undo") { undo() }
            }
    }

    /** After a click on nothing selectable: a hidden layer that matches the base looks as if it were there. */
    fun explainMiss(p: Vec) {
        val state = project?.state ?: return
        val hidden = state.layers.lastOrNull { !it.visible && hitTestShape(it.rings, p, 0.0) != null } ?: return
        say("That shape is on “${hidden.name}”, which is hidden. Show the layer to select it.", "Show") { edit(LayerEdit.SetVisible(hidden.id, true)) }
    }

    /** Creates a layer holding the selected shapes, as one undoable step. */
    fun moveSelectedShapesToNewLayer(name: String) {
        val p = project ?: return
        val count = selection.size
        val added = when (val r = newLayer(p, name)) {
            is LayerResult.Rejected -> { say(r.reason); return }
            is LayerResult.Ready -> r
        }
        if (applyCommand(DocumentCommands.moveToLayer(p.state.apply(added.edit), selection, added.layerId!!, p.size, projectLayerMode())))
            say("Moved ${shapes(count)} to “${project?.state?.layer(added.layerId!!)?.name}”", "Undo") { undo() }
    }

    private fun shapes(count: Int) = "$count shape${if (count == 1) "" else "s"}"

    // ---- Layer management ----
    private fun newLayer(p: Project, name: String): LayerResult = DocumentCommands.addLayer(p.state, name, NEW_LAYER_RGB,
        selectedLayerId, p.original.layers.mapTo(HashSet()) { it.id })

    fun suggestedLayerName(): String = project?.state?.let { DocumentCommands.uniqueName(it, "New layer") } ?: "New layer"

    fun addLayer(name: String) {
        val p = project ?: return
        applyLayers(newLayer(p, name))
    }

    fun mergeSelectedLayers(name: String, rgb: Int) {
        val p = project ?: return
        val count = selectedLayers.size
        if (applyLayers(DocumentCommands.mergeLayers(p.state, selectedLayers, name, rgb))) {
            clearSelection()
            say("Merged $count layers", "Undo") { undo() }
        }
    }

    fun deleteSelectedLayers() {
        if (selectedLayers.size < 2) return deleteLayer()
        val p = project ?: return
        val count = selectedLayers.size
        if (applyLayers(DocumentCommands.deleteLayers(p.state, selectedLayers))) say("Deleted $count layers", "Undo") { undo() }
    }

    private fun applyLayers(result: LayerResult): Boolean = when (result) {
        is LayerResult.Rejected -> { say(result.reason); false }
        is LayerResult.Ready -> {
            previewState = null
            (edit(result.edit) == EditResult.Applied).also { if (it && result.layerId != null) selectedLayerId = result.layerId }
        }
    }

    fun unionSelectedShapes() {
        val p = project ?: return
        val id = selectedLayerId ?: return
        val size = projectSize() ?: return
        if (applyCommand(GeometryCommands.unionSelectedShapes(p.state, id, selectedShapes, size, projectLayerMode()))) {
            clearSelection()
            say("Unioned shapes")
        }
    }

    fun subtractSelectedShapes() {
        val p = project ?: return
        val id = selectedLayerId ?: return
        val size = projectSize() ?: return
        if (selectedShapes.size < 2) {
            say("Select at least 2 shapes (first selected is kept, others subtracted)")
            return
        }
        val subject = selectedShapes.min()
        val clips = selectedShapes - subject
        if (applyCommand(GeometryCommands.subtractSelectedShapes(p.state, id, subject, clips, size, projectLayerMode()))) {
            clearSelection()
            say("Subtracted shapes")
        }
    }

    fun fillSelectedHole() {
        val p = project ?: return
        val id = selectedLayerId ?: return
        val holeIdx = selectedHole ?: return
        val size = projectSize() ?: return
        if (applyCommand(GeometryCommands.fillHole(p.state, id, holeIdx, size, projectLayerMode()))) {
            selectedHole = null
            say("Filled hole")
        }
    }

    fun cleanupFragments() {
        val p = project ?: return
        val id = selectedLayerId ?: return
        val size = projectSize() ?: return
        val count = p.state.layer(id)?.let { BooleanOps.findSmallFragments(it.rings, fragmentThresholdPx2).size } ?: 0
        if (applyCommand(GeometryCommands.removeSmallFragments(p.state, id, fragmentThresholdPx2, size, projectLayerMode()))) {
            clearSelection()
            previewFragments = false
            say("Removed $count small fragment${if (count == 1) "" else "s"}", "Undo") { undo() }
        }
    }

    fun regenerateBacking() {
        val p = project ?: return
        val size = projectSize() ?: return
        if (applyCommand(GeometryCommands.regenerateBacking(p.state, size))) {
            say("Regenerated base silhouette")
        }
    }

    fun insertAnchorOnSelectedSegment(t: Double = 0.5) {
        val p = project ?: return
        val id = selectedLayerId ?: return
        val (ringIdx, segIdx) = selectedSegment ?: return
        val size = projectSize() ?: return
        if (applyCommand(GeometryCommands.insertAnchor(p.state, id, ringIdx, segIdx, t, size, projectLayerMode()))) {
            selectedAnchors = setOf(AnchorRef(ringIdx, segIdx + 1))
            selectedSegment = null
            say("Inserted anchor")
        }
    }

    fun insertAnchorAt(ringIdx: Int, segIdx: Int, t: Double) {
        val p = project ?: return
        val id = selectedLayerId ?: return
        val size = projectSize() ?: return
        if (applyCommand(GeometryCommands.insertAnchor(p.state, id, ringIdx, segIdx, t, size, projectLayerMode()))) {
            selectedAnchors = setOf(AnchorRef(ringIdx, segIdx + 1))
            selectedSegment = null
        }
    }

    /** Runs one node command per selected node and commits them together. */
    private fun forEachAnchor(command: (EditState, String, AnchorRef) -> GeometryCommandResult): Boolean {
        val p = project ?: return false
        val id = selectedLayerId ?: return false
        if (selectedAnchors.isEmpty()) return false
        var state = p.state
        // From the end, so that deleting a node does not renumber the ones still to come.
        for (anchor in selectedAnchors.sortedByDescending { it.anchorIndex }) when (val r = command(state, id, anchor)) {
            is GeometryCommandResult.Rejected -> return applyCommand(r)
            is GeometryCommandResult.Ready -> state = state.apply(r.edit)
        }
        return applyCommand(GeometryCommandResult.Ready(LayerEdit.ReplaceRings(id, state.layer(id)!!.rings)))
    }

    fun deleteSelectedAnchors() {
        val size = projectSize() ?: return
        val count = selectedAnchors.size
        if (forEachAnchor { state, id, anchor -> GeometryCommands.deleteAnchor(state, id, anchor, size, projectLayerMode()) }) {
            selectedAnchors = emptySet()
            say(if (count == 1) "Deleted node" else "Deleted $count nodes", "Undo") { undo() }
        }
    }

    fun convertSelectedSegment(toCurve: Boolean) {
        val p = project ?: return
        val id = selectedLayerId ?: return
        val (ringIdx, segIdx) = selectedSegment ?: return
        val size = projectSize() ?: return
        applyCommand(GeometryCommands.convertSegment(p.state, id, ringIdx, segIdx, toCurve, size, projectLayerMode()))
    }

    fun convertSelectedAnchorMode(mode: AnchorMode) {
        val size = projectSize() ?: return
        forEachAnchor { state, id, anchor -> GeometryCommands.convertAnchorMode(state, id, anchor, mode, size, projectLayerMode()) }
    }

    /** Delete acts on what the current tool works with: nodes, whole shapes, or layers in Inspect. */
    fun deleteContextual() {
        when (editTool) {
            EditTool.NODE -> if (selectedAnchors.isNotEmpty()) deleteSelectedAnchors()
                else say("Select a node to delete. Use the Shape tool to delete whole shapes.")
            EditTool.SHAPE, EditTool.AREA -> when {
                selectedHole != null -> fillSelectedHole()
                selection.isNotEmpty() -> deleteSelectedShapes()
                else -> say("No shapes selected. To delete a layer, use the Layers panel or the Inspect tool.")
            }
            EditTool.INSPECT -> deleteSelectedLayers()
        }
    }

    private fun refreshBackingWarnings(p: Project) {
        backingWarnings = if (p.original.settings.layerMode == LayerMode.STACKED && p.state.backing != null) {
            GeometryValidator.checkOverlaysWithinBacking(p.state, RasterSize(p.source.width, p.source.height))
        } else emptyList()
    }


    private fun commit() {
        val s = session ?: return
        val before = project?.state
        project = s.project
        syncHistory()
        val state = s.project.state
        if (before != null) pruneSelection(before, state)
        if (selectedLayerId == null || state.layer(selectedLayerId!!) == null) selectedLayerId = state.layers.lastOrNull()?.id
        else if (selectedLayers.any { state.layer(it) == null }) selectedLayers = selectedLayers.filterTo(LinkedHashSet()) { state.layer(it) != null }
        refreshBackingWarnings(s.project)
        if (s.isDirty) scheduleSave()
    }

    /** Contour numbers only stay meaningful while a layer keeps the same contours; drop the rest. */
    private fun pruneSelection(before: EditState, after: EditState) {
        val changed = before.layers.filter { old ->
            val new = after.layer(old.id)
            new == null || new.rings !== old.rings && (new.rings.size != old.rings.size || new.rings.indices.any { new.rings[it].hole != old.rings[it].hole })
        }.mapTo(HashSet()) { it.id }
        if (selection.any { it.layerId in changed }) selection = selection.filterTo(LinkedHashSet()) { it.layerId !in changed }
        val active = activeLayer ?: return
        val old = before.layer(active)?.rings
        val new = after.layer(active)?.rings
        if (old === new) return
        if (active in changed) selectedHole = null
        fun kept(ring: Int) = old?.getOrNull(ring)?.anchorCount == new?.getOrNull(ring)?.anchorCount
        if (active in changed || selectedAnchors.any { !kept(it.ringIndex) }) selectedAnchors = emptySet()
        if (active in changed || selectedSegment?.let { !kept(it.first) } == true) selectedSegment = null
    }

    private fun syncHistory() {
        canUndo = session?.canUndo == true
        canRedo = session?.canRedo == true
    }

    private fun scheduleSave() {
        saveStatus = SaveStatus.PENDING
        pendingSave?.cancel()
        pendingSave = background.launch {
            delay(saveDelayMs)
            flushSave()
        }
    }

    /** Writes the latest state if it changed. Safe to call from any coroutine. */
    suspend fun flushSave(): Unit = withContext(io) {
        saveLock.withLock {
            val s = session ?: return@withLock
            val ticket = s.saveTicket() ?: return@withLock
            try {
                val stored = store.save(ticket.project)
                s.saved(ticket, stored)
                withContext(main) {
                    if (session === s) {
                        project = s.project
                        saveStatus = if (s.isDirty) SaveStatus.PENDING else SaveStatus.SAVED
                    }
                }
                writeThumbnail(stored)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                env.log("save failed: $e")
                withContext(main) {
                    saveStatus = SaveStatus.FAILED
                    say("Changes could not be saved: ${e.message}")
                }
            }
        }
    }

    /** Saves now (Ctrl+S). Projects also save automatically after every change. */
    fun saveNow(): Job = scope.launch {
        pendingSave?.cancel()
        flushSave()
        if (project != null && saveStatus == SaveStatus.SAVED) say("All changes are saved")
    }

    private suspend fun writeThumbnail(p: Project) = withContext(io) {
        try { store.writeThumbnail(p.id, Thumbnails.render(p)) } catch (e: Exception) { env.log("thumbnail failed: $e") }
    }

    private fun detachProject() {
        project = null
        refine.close()
        clearSelection()
        session = null
        sourceImage = null
        paths.clear()
        canUndo = false
        canRedo = false
    }

    fun closeProject(toLibrary: Boolean = true): Job = scope.launch {
        pendingSave?.cancel()
        flushSave()
        detachProject()
        if (toLibrary) {
            screen = Screen.LIBRARY
            refreshLibrary().join()
        }
    }

    fun goToLibrary() {
        when {
            staged != null || importError != null || importing -> {
                if (converting) cancelConversion()
                staged = null
                importError = null
                regenerating = null
                screen = Screen.LIBRARY
                refreshLibrary()
            }
            project != null -> closeProject()
            else -> { screen = Screen.LIBRARY; refreshLibrary() }
        }
    }

    // ---- Export ----
    var exporting by mutableStateOf(false)
        private set
    var lastExport by mutableStateOf<Path?>(null)
        private set

    fun updateExport(prefs: ExportPrefs) {
        val s = session ?: return
        if (s.updateExport(prefs)) commit()
    }

    /**
     * Renders the files in memory from the current edits, asks where to put them and writes them.
     * With [layerId], exports that one layer with the current format and size settings.
     */
    fun export(layerId: String? = null): Job? {
        val p = project ?: return null
        if (exporting) return null
        exporting = true
        return scope.launch {
            try {
                val selected = layerId ?: selectedLayerId
                val plan = withContext(compute) {
                    if (layerId == null) ExportPlan.of(p, selected) else {
                        val prefs = p.export
                        val files = ProjectExport.render(p, ExportRequest(prefs.format, ExportScope.SELECTED_LAYER, prefs.unit,
                            prefs.width, prefs.flatnessPx, false, layerId))
                        ExportPlan(files, null)
                    }
                }
                val startDir = env.setting(LAST_EXPORT_DIR)?.let { Path.of(it) }
                val ext = p.export.format.extension
                if (plan.single) {
                    val file = plan.files.single()
                    val target = dialogs.saveFile(startDir, file.name, ext)
                    if (target == null) { say("Export canceled. Nothing was written."); return@launch }
                    withContext(io) { DesktopFiles.writeSingle(target, file) }
                    env.setSetting(LAST_EXPORT_DIR, target.parent?.toString())
                    lastExport = target
                    say("Exported ${target.fileName}", "Show") { reveal(target) }
                } else {
                    val requested = dialogs.saveFolder(startDir, plan.folderName ?: "export")
                    if (requested == null) { say("Export canceled. Nothing was written."); return@launch }
                    val folder = withContext(io) { DesktopFiles.writeFolder(requested, plan.files) }
                    env.setSetting(LAST_EXPORT_DIR, folder.parent?.toString())
                    lastExport = folder
                    say("Exported ${plan.files.size} files to “${folder.fileName}”", "Show") { reveal(folder) }
                }
                env.log("export ${plan.files.joinToString { "${it.name}:${it.text.length}" }}")
            } catch (e: IllegalArgumentException) {
                say(e.message ?: "Export failed")
            } catch (e: DesktopFiles.WriteException) {
                say(e.message ?: "Export failed")
            } catch (e: Exception) {
                say("Export failed: ${e.message}")
            } finally {
                exporting = false
            }
        }
    }

    /** Opens Explorer with [path] selected. */
    fun reveal(path: Path) {
        try {
            if (System.getProperty("os.name").startsWith("Windows")) {
                ProcessBuilder("explorer.exe", if (Files.isDirectory(path)) path.toString() else "/select,$path").start()
            } else java.awt.Desktop.getDesktop().open((if (Files.isDirectory(path)) path else path.parent).toFile())
        } catch (e: Exception) {
            say("Could not open the folder: ${e.message}")
        }
    }

    // ---- Lifecycle ----
    /** Called when the window closes: stops work and writes any unsaved change before exit. */
    suspend fun shutdown() {
        convertJob?.cancel()
        pendingSave?.cancel()
        withTimeoutOrNull(15_000) { flushSave() }
        scope.cancel()
        background.cancel()
    }

    /** Samples heap use during a conversion, as the Android app does for its log. */
    private class MemorySampler : Thread("conversion-memory") {
        init { isDaemon = true }
        @Volatile private var running = true
        private val runtime = Runtime.getRuntime()
        private fun used() = runtime.totalMemory() - runtime.freeMemory()
        val baseMb = used() / 1e6
        @Volatile var peakMb = baseMb

        override fun run() {
            while (running) {
                peakMb = maxOf(peakMb, used() / 1e6)
                try { sleep(5) } catch (e: InterruptedException) { return }
            }
        }

        fun finish() { running = false }
    }

    companion object {
        private const val NEW_LAYER_RGB = 0x7b776e
        const val SIDE_PANEL = "sidePanel"
        const val LAST_PROJECT = "lastProject"
        const val LAST_IMAGE_DIR = "lastImageFolder"
        const val LAST_EXPORT_DIR = "lastExportFolder"
        const val LAST_PROJECT_DIR = "lastProjectFolder"
    }
}

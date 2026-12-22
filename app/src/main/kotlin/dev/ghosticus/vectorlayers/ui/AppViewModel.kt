package dev.ghosticus.vectorlayers.ui

import android.app.Application
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.ghosticus.vectorlayers.ImgToSvgApplication
import dev.ghosticus.vectorlayers.core.Converter
import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.edit.AnchorMode
import dev.ghosticus.vectorlayers.core.edit.AnchorRef
import dev.ghosticus.vectorlayers.core.edit.BooleanOps
import dev.ghosticus.vectorlayers.core.edit.DocumentCommands
import dev.ghosticus.vectorlayers.core.edit.GeometryCommandResult
import dev.ghosticus.vectorlayers.core.edit.LayerResult
import dev.ghosticus.vectorlayers.core.edit.PathTool
import dev.ghosticus.vectorlayers.core.edit.PathToolResult
import dev.ghosticus.vectorlayers.core.edit.PathTools
import dev.ghosticus.vectorlayers.core.edit.ShapeRef
import dev.ghosticus.vectorlayers.core.edit.GeometryCommands
import dev.ghosticus.vectorlayers.core.edit.GeometryValidator
import dev.ghosticus.vectorlayers.core.edit.ValidationIssue
import dev.ghosticus.vectorlayers.core.edit.shapeDescendants
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.EditResult
import dev.ghosticus.vectorlayers.core.project.EditState
import dev.ghosticus.vectorlayers.core.project.ExportPlan
import dev.ghosticus.vectorlayers.core.project.ExportPrefs
import dev.ghosticus.vectorlayers.core.project.LayerEdit
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.core.project.ProjectExport
import dev.ghosticus.vectorlayers.core.project.ProjectFormatException
import dev.ghosticus.vectorlayers.core.project.ProjectListing
import dev.ghosticus.vectorlayers.core.project.ProjectPackage
import dev.ghosticus.vectorlayers.core.project.ProjectStore
import dev.ghosticus.vectorlayers.core.workflow.BackgroundChoice
import dev.ghosticus.vectorlayers.core.workflow.ConversionMessages
import dev.ghosticus.vectorlayers.core.workflow.ConversionOptions
import dev.ghosticus.vectorlayers.core.workflow.ConversionProgress
import dev.ghosticus.vectorlayers.core.workflow.ImportException
import dev.ghosticus.vectorlayers.core.workflow.ProjectSession
import dev.ghosticus.vectorlayers.data.ExportWriter
import dev.ghosticus.vectorlayers.data.ImageImporter
import dev.ghosticus.vectorlayers.data.ImportedImage
import dev.ghosticus.vectorlayers.data.PathCache
import dev.ghosticus.vectorlayers.data.Thumbnails
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale

enum class Screen { LIBRARY, SETUP, REVIEW, EXPORT }

enum class EditTool(val label: String) {
    INSPECT("Inspect"),
    SHAPE("Shape"),
    NODE("Node")
}

enum class ViewMode(val label: String) {
    VECTOR("Vector"), ORIGINAL("Original"), COMPARE("Compare"), LAYER("Layer"), OUTLINES("Outlines")
}

enum class SaveStatus { SAVED, PENDING, FAILED }

class AppViewModel(app: Application, private val saved: SavedStateHandle) : AndroidViewModel(app) {
    private val application = app as ImgToSvgApplication
    private val store: ProjectStore get() = application.store
    private val prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE)
    val paths = PathCache()

    var screen by mutableStateOf(Screen.LIBRARY)
        private set
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    private fun say(text: String) { messages.tryEmit(text) }

    // ---- Library ----
    var library by mutableStateOf<ProjectListing?>(null)
        private set
    var lastOpenedId by mutableStateOf(prefs.getString(LAST_PROJECT, null))
        private set

    fun refreshLibrary() {
        viewModelScope.launch {
            library = try {
                withContext(Dispatchers.IO) {
                    store.recover()
                    store.list()
                }
            } catch (e: Exception) {
                say("Could not read saved projects: ${e.message}")
                ProjectListing(emptyList(), emptyList())
            }
        }
    }

    fun renameProject(id: String, name: String) = libraryAction("Renamed") { store.rename(id, name) }
    fun duplicateProject(id: String) = libraryAction("Duplicated") { store.duplicate(id) }
    fun deleteProject(id: String) = libraryAction("Deleted") {
        store.delete(id)
        if (lastOpenedId == id) {
            prefs.edit().remove(LAST_PROJECT).apply()
            lastOpenedId = null
        }
    }

    private fun libraryAction(done: String, action: () -> Unit) {
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
                say(done)
            } catch (e: IllegalArgumentException) {
                say(e.message ?: "Invalid input")
            } catch (e: Exception) {
                say("That did not work: ${e.message}")
            }
            refreshLibrary()
        }
    }

    // ---- Import and conversion settings ----
    var importing by mutableStateOf(false)
        private set
    var image by mutableStateOf<ImportedImage?>(null)
        private set
    var importError by mutableStateOf<String?>(null)
        private set
    var options by mutableStateOf(ConversionOptions())
    val progress = MutableStateFlow<ConversionProgress?>(null)
    var conversionError by mutableStateOf<String?>(null)
        private set
    private var convertJob: Job? = null
    private var regenerating: Project? = null
    val isRegenerating get() = regenerating != null

    fun onImagePicked(uri: Uri?) {
        if (uri == null) return
        if (importing || convertJob?.isActive == true) return
        regenerating = null
        image = null
        importError = null
        conversionError = null
        importing = true
        screen = Screen.SETUP
        viewModelScope.launch {
            try {
                val imported = withContext(Dispatchers.IO) { ImageImporter.read(getApplication<Application>().contentResolver, uri) }
                image = imported
                options = ConversionOptions(name = imported.source.suggestedName)
            } catch (e: ImportException) {
                importError = e.message
            } catch (e: Exception) {
                importError = "The image could not be opened."
            } finally {
                importing = false
            }
        }
    }

    fun pickBackground(x: Int, y: Int) {
        val img = image ?: return
        if (x !in 0 until img.width || y !in 0 until img.height) return
        options = options.copy(background = BackgroundChoice.MANUAL, manualRgb = img.source.pixel(x, y) and 0xffffff)
    }

    fun convert() {
        val img = image ?: return
        if (convertJob?.isActive == true) return
        val name = try { Project.cleanName(options.name.ifBlank { "Untitled" }) } catch (e: IllegalArgumentException) {
            conversionError = e.message
            return
        }
        val settings = options.toSettings()
        conversionError = null
        progress.value = ConversionProgress("Preparing", 0f)
        convertJob = viewModelScope.launch {
            val sampler = MemorySampler().also { it.start() }
            val started = SystemClock.elapsedRealtime()
            try {
                val created = withContext(Dispatchers.Default) {
                    val job = coroutineContext.job
                    val result = Converter().convert(img.source.raster, settings) { stage, fraction ->
                        job.ensureActive()
                        progress.value = ConversionProgress.of(stage, fraction)
                    }
                    ensureActive()
                    progress.value = ConversionProgress("Saving project", 0.95f)
                    val source = img.source.toSourceImage()
                    // Saving is atomic; once started it completes even if the screen goes away.
                    val project = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                        store.create(name, source, img.bytes, result.original,
                            regenerating?.export ?: ExportPrefs())
                    }
                    val elapsed = SystemClock.elapsedRealtime() - started
                    sampler.finish()
                    Log.i(TAG, String.format(Locale.ROOT,
                        "convert %s %dx%d %s/%s layers=%d segment=%.0fms trace=%.0fms total=%dms javaPeak=%.1fMB javaBase=%.1fMB nativePeak=%.1fMB",
                        img.formatLabel, img.width, img.height, settings.preset, settings.layerMode,
                        result.original.layers.size, result.segmentationNs / 1e6, result.tracingNs / 1e6, elapsed,
                        sampler.peakJava / 1e6, sampler.baseJava / 1e6, sampler.peakNative / 1e6))
                    project to elapsed
                }
                val (project, elapsed) = created
                writeThumbnail(project)
                progress.value = null
                val previous = regenerating
                regenerating = null
                show(project, img.preview.asImageBitmap(), recovered = false)
                image = null
                say(if (previous != null) "New version saved. “${previous.name}” is unchanged."
                    else "Converted in %.1f s and saved".format(Locale.ROOT, elapsed / 1000.0))
            } catch (e: CancellationException) {
                progress.value = null
                say("Conversion canceled")
            } catch (e: OutOfMemoryError) {
                progress.value = null
                conversionError = ConversionMessages.OUT_OF_MEMORY
            } catch (e: Exception) {
                progress.value = null
                conversionError = ConversionMessages.describe(e)
                Log.w(TAG, "conversion failed", e)
            } finally {
                sampler.finish()
            }
        }
    }

    fun cancelConversion() {
        val job = convertJob ?: return
        if (!job.isActive) return
        progress.value = progress.value?.copy(stage = "Canceling", cancelling = true)
        job.cancel()
    }

    /** Opens the conversion settings for an existing project's source. The project itself is left unchanged. */
    fun regenerate() {
        val current = project ?: return
        viewModelScope.launch {
            flushSave()
            try {
                val imported = withContext(Dispatchers.IO) {
                    ImageImporter.fromBytes(store.readSource(current.id), current.source.displayName)
                }
                regenerating = current
                image = imported
                importError = null
                conversionError = null
                options = ConversionOptions.from(current.original.settings, ConversionMessages.regeneratedName(current.name, Project.MAX_NAME))
                screen = Screen.SETUP
            } catch (e: Exception) {
                say("The stored image could not be read: ${e.message}")
            }
        }
    }

    // ---- Review ----
    var project by mutableStateOf<Project?>(null)
        private set
    /** The open project's editing session; [project] mirrors its state for Compose. */
    @Volatile private var session: ProjectSession? = null
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    var selectedLayerId by mutableStateOf<String?>(null)
    var viewMode by mutableStateOf(ViewMode.VECTOR)
    var compareFraction by mutableFloatStateOf(0.5f)
    // ---- Interactive Vector Editing (Phase III) ----
    var editTool by mutableStateOf(EditTool.INSPECT)
    var selectedShapes by mutableStateOf<Set<Int>>(emptySet())
    /** While on, tapping shapes adds or removes them instead of replacing the selection. */
    var selectSeveral by mutableStateOf(false)
    var selectedHole by mutableStateOf<Int?>(null)
    var selectedAnchors by mutableStateOf<Set<AnchorRef>>(emptySet())
    var selectedSegment by mutableStateOf<Pair<Int, Int>?>(null)
    var linkSharedBoundaries by mutableStateOf(false)
    var fragmentThresholdPx2 by mutableStateOf(25.0)
    var previewFragments by mutableStateOf(false)
    var backingWarnings by mutableStateOf<List<ValidationIssue>>(emptyList())
        private set
    var previewState by mutableStateOf<EditState?>(null)
        private set
    val currentDisplayState: EditState? get() = previewState ?: project?.state
    var sourceBitmap by mutableStateOf<ImageBitmap?>(null)
        private set
    var saveStatus by mutableStateOf(SaveStatus.SAVED)
        private set
    var opening by mutableStateOf(false)
        private set

    private val saveLock = Mutex()
    private var pendingSave: Job? = null

    init {
        // Restore an open project after the process was reclaimed.
        saved.get<String>(OPEN_PROJECT)?.let { openProject(it, saved.get<String>(OPEN_SCREEN) == Screen.EXPORT.name) }
    }

    fun openProject(id: String, toExport: Boolean = false) {
        if (opening) return
        opening = true
        viewModelScope.launch {
            try {
                val (loaded, bitmap) = withContext(Dispatchers.IO) {
                    val loaded = store.load(id)
                    val bytes = store.readSource(id)
                    val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                    loaded to bitmap
                }
                show(loaded.project, bitmap, loaded.recoveredFromBackup)
                if (toExport) screen = Screen.EXPORT
            } catch (e: OutOfMemoryError) {
                say("Not enough memory to open this project.")
            } catch (e: Exception) {
                say("This project could not be opened: ${e.message}")
                refreshLibrary()
            } finally {
                opening = false
            }
        }
    }

    private fun show(p: Project, bitmap: ImageBitmap?, recovered: Boolean) {
        paths.clear()
        project = p
        session = ProjectSession(p)
        syncHistory()
        sourceBitmap = bitmap
        selectedLayerId = p.state.layers.lastOrNull { it.visible }?.id ?: p.state.layers.lastOrNull()?.id
        viewMode = ViewMode.VECTOR
        editTool = EditTool.INSPECT
        clearSelection()
        refreshBackingWarnings(p)
        saveStatus = SaveStatus.SAVED
        screen = Screen.REVIEW
        lastOpenedId = p.id
        prefs.edit().putString(LAST_PROJECT, p.id).apply()
        saved[OPEN_PROJECT] = p.id
        saved[OPEN_SCREEN] = Screen.REVIEW.name
        if (recovered) say("The last save was incomplete. The previous saved state was restored.")
    }

    fun edit(edit: LayerEdit) {
        val s = session ?: return
        when (val result = s.apply(edit)) {
            EditResult.Applied -> commit()
            EditResult.Unchanged -> Unit
            is EditResult.Rejected -> say(result.reason)
        }
    }

    // Contour numbers may mean other shapes after a step in history, so the selection is dropped.
    fun undo() { if (session?.undo() == true) { clearSelection(); commit() } }
    fun redo() { if (session?.redo() == true) { clearSelection(); commit() } }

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

    private fun commit() {
        val s = session ?: return
        val state = s.project.state
        project = s.project
        syncHistory()
        if (selectedLayerId != null && state.layer(selectedLayerId!!) == null) {
            selectedLayerId = state.layers.lastOrNull()?.id
            clearSelection()
        }
        refreshBackingWarnings(s.project)
        if (s.isDirty) scheduleSave()
    }

    // ---- Phase III Editing Commands ----

    fun projectSize(): RasterSize? = project?.let { RasterSize(it.source.width, it.source.height) }
    fun projectLayerMode(): LayerMode = project?.original?.settings?.layerMode ?: LayerMode.STACKED

    fun selectLayer(id: String) {
        if (selectedLayerId != id) {
            selectedLayerId = id
            clearSelection()
        }
    }

    fun clearSelection() {
        selectedShapes = emptySet()
        selectedHole = null
        selectedAnchors = emptySet()
        selectedSegment = null
        previewState = null
    }

    fun setTool(tool: EditTool) {
        if (editTool != tool) {
            previewState = null
            editTool = tool
            if (tool == EditTool.INSPECT) {
                selectedAnchors = emptySet()
                selectedSegment = null
            } else if (tool == EditTool.NODE && selectedShapes.isEmpty()) {
                val layer = selectedLayerId?.let { project?.state?.layer(it) }
                if (layer != null && layer.rings.count { !it.hole } == 1) {
                    val root = layer.rings.indexOfFirst { !it.hole }
                    if (root >= 0) selectedShapes = setOf(root)
                }
            }
        }
    }

    fun selectShape(rootIndex: Int, additive: Boolean = false) {
        selectedHole = null
        selectedAnchors = emptySet()
        selectedSegment = null
        selectedShapes = if (additive) {
            if (rootIndex in selectedShapes) selectedShapes - rootIndex else selectedShapes + rootIndex
        } else {
            setOf(rootIndex)
        }
    }

    fun selectHole(holeIndex: Int?) {
        selectedHole = holeIndex
        if (holeIndex != null) {
            selectedShapes = emptySet()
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
        val layer = selectedLayerId?.let { project?.state?.layer(it) } ?: return emptySet()
        if (selectedShapes.isNotEmpty()) return selectedShapes.flatMap { shapeDescendants(layer.rings, it) }.toSet()
        val hole = selectedHole
        if (hole != null && hole in layer.rings.indices) return setOf(hole)
        return if (layer.rings.size <= 3) layer.rings.indices.toSet() else emptySet()
    }

    fun updateDragPreview(next: EditState?) { previewState = next }
    fun cancelDrag() { previewState = null }

    fun commitPreviewEdit(layerId: String, nextState: EditState) {
        val size = projectSize() ?: return
        val mode = projectLayerMode()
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
        val cmd = if (linkSharedBoundaries && mode == LayerMode.SEPARATED) {
            LayerEdit.Replace(nextState)
        } else {
            LayerEdit.ReplaceRings(layerId, updatedLayer.rings)
        }
        edit(cmd)
    }

    private fun applyCommand(result: GeometryCommandResult, onApplied: (() -> Unit)? = null): Boolean {
        previewState = null
        return when (result) {
            is GeometryCommandResult.Ready -> {
                val res = session?.apply(result.edit) ?: return false
                when (res) {
                    EditResult.Applied -> {
                        commit()
                        onApplied?.invoke()
                        if (result.warnings.isNotEmpty()) say(result.warnings.first().message)
                        true
                    }
                    EditResult.Unchanged -> false
                    is EditResult.Rejected -> { say(res.reason); false }
                }
            }
            is GeometryCommandResult.Rejected -> { say(result.reason); false }
        }
    }

    fun moveSelectedShapesBy(dx: Double, dy: Double) {
        val p = project ?: return
        val id = selectedLayerId ?: return
        val size = projectSize() ?: return
        applyCommand(GeometryCommands.translateShapes(p.state, id, selectedShapes, dx, dy, size, projectLayerMode()))
    }

    fun resizeSelectedShapes(sx: Double, sy: Double) {
        val p = project ?: return
        val id = selectedLayerId ?: return
        val size = projectSize() ?: return
        applyCommand(GeometryCommands.resizeShapes(p.state, id, selectedShapes, sx, sy, size, projectLayerMode()))
    }

    fun deleteSelectedShapes() {
        val p = project ?: return
        val id = selectedLayerId ?: return
        val size = projectSize() ?: return
        if (applyCommand(GeometryCommands.deleteShapes(p.state, id, selectedShapes, size, projectLayerMode()))) {
            clearSelection()
            say("Deleted selected shape(s). Undo restores them.")
        }
    }

    fun moveSelectedShapesToLayer(targetId: String) {
        val p = project ?: return
        val id = selectedLayerId ?: return
        val size = projectSize() ?: return
        if (applyCommand(GeometryCommands.moveShapesToLayer(p.state, id, targetId, selectedShapes, size, projectLayerMode()))) {
            clearSelection()
            selectedLayerId = targetId
            say("Moved shapes to layer")
        }
    }

    fun selectAllShapes() {
        val layer = selectedLayerId?.let { project?.state?.layer(it) } ?: return
        selectedHole = null
        selectedShapes = layer.rings.indices.filter { !layer.rings[it].hole }.toSet()
    }

    // ---- Layers and paths, through the same document commands as the desktop ----
    fun suggestedLayerName(): String = project?.state?.let { DocumentCommands.uniqueName(it, "New layer") } ?: "New layer"

    fun addLayer(name: String) {
        val p = project ?: return
        applyLayers(DocumentCommands.addLayer(p.state, name, 0x7b776e, selectedLayerId, p.original.layers.mapTo(HashSet()) { it.id }))
    }

    /** Merges a layer into the color layer below it, keeping every shape and the lower layer's name and color. */
    fun mergeDown(id: String) {
        val p = project ?: return
        val at = p.state.layers.indexOfFirst { it.id == id }
        val below = p.state.layers.getOrNull(at - 1)?.takeIf { !it.isBacking } ?: return say("There is no color layer below to merge with.")
        if (applyLayers(DocumentCommands.mergeLayers(p.state, setOf(id, below.id), below.name, below.rgb))) say("Merged into “${below.name}”. Undo separates them.")
    }

    private fun applyLayers(result: LayerResult): Boolean {
        when (result) {
            is LayerResult.Rejected -> { say(result.reason); return false }
            is LayerResult.Ready -> {
                if (session?.apply(result.edit) != EditResult.Applied) return false
                clearSelection()
                commit()
                result.layerId?.let { selectedLayerId = it }
                return true
            }
        }
    }

    /** Shapes a path tool works on: the selected ones, or the whole active layer. */
    private fun refineTargets(state: EditState): Set<ShapeRef> {
        val layer = selectedLayerId?.let { state.layer(it) } ?: return emptySet()
        return if (selectedShapes.isEmpty()) DocumentCommands.shapesIn(layer) else selectedShapes.mapTo(LinkedHashSet()) { ShapeRef(layer.id, it) }
    }

    /** Shows [tool]'s effect on the canvas without changing the project. Returns node counts, or null with a message in [refineProblem]. */
    suspend fun previewTool(tool: PathTool): PathToolResult? {
        val p = project ?: return null
        val size = projectSize() ?: return null
        val refs = refineTargets(p.state)
        val outcome = withContext(Dispatchers.Default) { runCatching { PathTools.run(p.state, refs, tool, size) } }
        refineProblem = outcome.exceptionOrNull()?.message
        previewState = outcome.getOrNull()?.state
        return outcome.getOrNull()
    }
    var refineProblem by mutableStateOf<String?>(null)
        private set

    fun applyTool(tool: PathTool) {
        val p = project ?: return
        val size = projectSize() ?: return
        val refs = refineTargets(p.state)
        val before = PathTools.nodeCount(p.state, refs)
        if (applyCommand(PathTools.apply(p.state, refs, tool, size, projectLayerMode()))) {
            selectedAnchors = emptySet()
            selectedSegment = null
            say("$before → ${PathTools.nodeCount(project!!.state, refs)} nodes. Undo restores the paths.")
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
            say("Select at least 2 shapes to subtract")
            return
        }
        val subject = selectedShapes.min()
        if (applyCommand(GeometryCommands.subtractSelectedShapes(p.state, id, subject, selectedShapes - subject, size, projectLayerMode()))) {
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
            say("Removed $count fragment${if (count == 1) "" else "s"}. Undo restores them.")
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
        val (ri, si) = selectedSegment ?: return
        val size = projectSize() ?: return
        if (applyCommand(GeometryCommands.insertAnchor(p.state, id, ri, si, t, size, projectLayerMode()))) {
            selectedAnchors = setOf(AnchorRef(ri, si + 1))
            selectedSegment = null
            say("Inserted anchor")
        }
    }

    fun deleteSelectedAnchors() {
        val p = project ?: return
        val id = selectedLayerId ?: return
        val size = projectSize() ?: return
        val anchor = selectedAnchors.firstOrNull() ?: return
        if (applyCommand(GeometryCommands.deleteAnchor(p.state, id, anchor, size, projectLayerMode()))) {
            selectedAnchors = emptySet()
            say("Deleted anchor")
        }
    }

    fun convertSelectedSegment(toCurve: Boolean) {
        val p = project ?: return
        val id = selectedLayerId ?: return
        val (ri, si) = selectedSegment ?: return
        val size = projectSize() ?: return
        applyCommand(GeometryCommands.convertSegment(p.state, id, ri, si, toCurve, size, projectLayerMode()))
    }

    fun convertSelectedAnchorMode(mode: AnchorMode) {
        val p = project ?: return
        val id = selectedLayerId ?: return
        val anchor = selectedAnchors.firstOrNull() ?: return
        val size = projectSize() ?: return
        applyCommand(GeometryCommands.convertAnchorMode(p.state, id, anchor, mode, size, projectLayerMode()))
    }

    private fun refreshBackingWarnings(p: Project) {
        backingWarnings = if (p.original.settings.layerMode == LayerMode.STACKED && p.state.backing != null) {
            GeometryValidator.checkOverlaysWithinBacking(p.state, RasterSize(p.source.width, p.source.height))
        } else emptyList()
    }

    // ---- Android .imgsvg Package Import & Export ----

    private var pendingPackageExportId: String? = null

    fun suggestedPackageFileName(id: String): String {
        val name = library?.projects?.firstOrNull { it.id == id }?.name ?: project?.name ?: "project"
        return "${ProjectExport.fileStem(name)}.${ProjectPackage.EXTENSION}"
    }

    fun requestPackageExport(id: String, onReady: (String) -> Unit) {
        pendingPackageExportId = id
        onReady(suggestedPackageFileName(id))
    }

    fun onPackageExportDestination(uri: Uri?) {
        val id = pendingPackageExportId
        pendingPackageExportId = null
        if (id == null || uri == null) {
            if (id != null) say("Package export canceled")
            return
        }
        viewModelScope.launch {
            if (project?.id == id) flushSave()
            try {
                withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    resolver.openOutputStream(uri)?.buffered()?.use { ProjectPackage.write(store, id, it) }
                        ?: throw IllegalStateException("Could not open destination for writing")
                }
                say("Saved .imgsvg package")
            } catch (e: Exception) {
                say("Package export failed: ${e.message ?: "unknown error"}")
            }
        }
    }

    fun onPackagePicked(uri: Uri?) {
        if (uri == null) return
        viewModelScope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    val resolver = getApplication<Application>().contentResolver
                    resolver.openInputStream(uri)?.buffered()?.use { ProjectPackage.read(store, it) }
                        ?: throw ProjectFormatException("Could not read selected package")
                }
                say(if (imported.newId) "Imported “${imported.project.name}” as a copy" else "Imported “${imported.project.name}”")
                refreshLibrary()
                openProject(imported.project.id)
            } catch (e: ProjectFormatException) {
                say("Invalid package: ${e.message}")
            } catch (e: Exception) {
                say("Could not import package: ${e.message ?: "unknown error"}")
            }
        }
    }

    private fun syncHistory() {
        canUndo = session?.canUndo == true
        canRedo = session?.canRedo == true
    }

    private fun scheduleSave() {
        saveStatus = SaveStatus.PENDING
        pendingSave?.cancel()
        pendingSave = application.ioScope.launch {
            delay(350)
            flushSave()
        }
    }

    /** Writes the latest state if it changed. Runs on the application scope so it survives screen changes. */
    suspend fun flushSave(): Unit = withContext(Dispatchers.IO) {
        saveLock.withLock {
            val s = session ?: return@withLock
            val ticket = s.saveTicket() ?: return@withLock
            try {
                val stored = store.save(ticket.project)
                s.saved(ticket, stored)
                withContext(Dispatchers.Main) {
                    if (session === s) {
                        project = s.project
                        saveStatus = if (s.isDirty) SaveStatus.PENDING else SaveStatus.SAVED
                    }
                }
                writeThumbnail(stored)
            } catch (e: Exception) {
                Log.w(TAG, "save failed", e)
                withContext(Dispatchers.Main) {
                    saveStatus = SaveStatus.FAILED
                    say("Changes could not be saved: ${e.message}")
                }
            }
        }
    }

    /** Called when the app goes to the background. */
    fun flushInBackground() {
        if (session?.isDirty == true) application.ioScope.launch { flushSave() }
    }

    private suspend fun writeThumbnail(p: Project) {
        withContext(Dispatchers.IO) {
            try { store.writeThumbnail(p.id, Thumbnails.render(p, paths)) } catch (e: Exception) { Log.w(TAG, "thumbnail", e) }
        }
    }

    fun closeProject() {
        viewModelScope.launch {
            flushSave()
            project = null
            session = null
            sourceBitmap = null
            paths.clear()
            saved.remove<String>(OPEN_PROJECT)
            saved.remove<String>(OPEN_SCREEN)
            screen = Screen.LIBRARY
            refreshLibrary()
        }
    }

    // ---- Export ----
    var exporting by mutableStateOf(false)
        private set
    private var pendingExport: ExportPlan? = null

    fun openExport() {
        if (project == null) return
        screen = Screen.EXPORT
        saved[OPEN_SCREEN] = Screen.EXPORT.name
    }

    fun updateExport(prefs: ExportPrefs) {
        val s = session ?: return
        if (s.updateExport(prefs)) commit()
    }

    /** Renders the files in memory, then hands them to [onReady] to choose a destination. */
    fun prepareExport(onReady: (ExportPlan) -> Unit) {
        val p = project ?: return
        if (exporting) return
        exporting = true
        viewModelScope.launch {
            try {
                val selected = selectedLayerId
                val plan = withContext(Dispatchers.Default) { ExportPlan.of(p, selected) }
                pendingExport = plan
                onReady(plan)
            } catch (e: IllegalArgumentException) {
                exporting = false
                say(e.message ?: "Export failed")
            } catch (e: Exception) {
                exporting = false
                say("Export failed: ${e.message}")
            }
        }
    }

    fun onExportDestination(uri: Uri?) {
        val plan = pendingExport
        pendingExport = null
        if (plan == null) { exporting = false; return }
        if (uri == null) {
            exporting = false
            say("Export canceled. Nothing was written.")
            return
        }
        viewModelScope.launch {
            try {
                val resolver = getApplication<Application>().contentResolver
                val written = withContext(Dispatchers.IO) {
                    if (plan.single) {
                        ExportWriter.writeSingle(resolver, uri, plan.files.single())
                        ExportWriter.queryName(resolver, uri) ?: plan.files.single().name
                    } else {
                        val folder = ExportWriter.writeAll(resolver, uri, plan.folderName ?: "export", plan.files)
                        "${plan.files.size} files in “$folder”"
                    }
                }
                Log.i(TAG, "export ${plan.files.joinToString { "${it.name}:${it.text.length}" }}")
                say("Exported $written")
            } catch (e: Exception) {
                say(e.message ?: "Export failed")
            } finally {
                exporting = false
            }
        }
    }

    // ---- Navigation ----
    fun goToLibrary() {
        when (screen) {
            Screen.REVIEW, Screen.EXPORT -> closeProject()
            else -> {
                if (convertJob?.isActive == true) cancelConversion()
                image = null
                importError = null
                regenerating?.let { r -> openProject(r.id); regenerating = null; return }
                screen = Screen.LIBRARY
                refreshLibrary()
            }
        }
    }

    fun back() {
        when (screen) {
            Screen.EXPORT -> {
                screen = Screen.REVIEW
                saved[OPEN_SCREEN] = Screen.REVIEW.name
            }
            Screen.REVIEW -> closeProject()
            Screen.SETUP -> goToLibrary()
            Screen.LIBRARY -> Unit
        }
    }

    override fun onCleared() {
        if (session?.isDirty == true) application.ioScope.launch { flushSave() }
        super.onCleared()
    }

    /** Samples heap use during a conversion for the on-device performance log. */
    private class MemorySampler : Thread("conversion-memory") {
        @Volatile private var running = true
        val baseJava = used()
        @Volatile var peakJava = baseJava
        @Volatile var peakNative = Debug.getNativeHeapAllocatedSize()

        private fun used() = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }

        override fun run() {
            while (running) {
                peakJava = maxOf(peakJava, used())
                peakNative = maxOf(peakNative, Debug.getNativeHeapAllocatedSize())
                try { sleep(10) } catch (e: InterruptedException) { return }
            }
        }

        fun finish() { running = false }
    }

    companion object {
        const val TAG = "ImgToSvg"
        private const val LAST_PROJECT = "last_project"
        private const val OPEN_PROJECT = "open_project"
        private const val OPEN_SCREEN = "open_screen"
    }
}

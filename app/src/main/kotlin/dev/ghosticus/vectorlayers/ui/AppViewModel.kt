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
import dev.ghosticus.vectorlayers.core.Background
import dev.ghosticus.vectorlayers.core.Converter
import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.Preset
import dev.ghosticus.vectorlayers.core.Settings
import dev.ghosticus.vectorlayers.core.Stage
import dev.ghosticus.vectorlayers.core.project.EditHistory
import dev.ghosticus.vectorlayers.core.project.EditResult
import dev.ghosticus.vectorlayers.core.project.ExportFile
import dev.ghosticus.vectorlayers.core.project.ExportPrefs
import dev.ghosticus.vectorlayers.core.project.ExportRequest
import dev.ghosticus.vectorlayers.core.project.ExportScope
import dev.ghosticus.vectorlayers.core.project.LayerEdit
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.core.project.ProjectExport
import dev.ghosticus.vectorlayers.core.project.ProjectListing
import dev.ghosticus.vectorlayers.core.project.ProjectStore
import dev.ghosticus.vectorlayers.core.project.SourceImage
import dev.ghosticus.vectorlayers.data.ExportWriter
import dev.ghosticus.vectorlayers.data.ImageImporter
import dev.ghosticus.vectorlayers.data.ImportException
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
import kotlin.math.abs

enum class Screen { LIBRARY, SETUP, REVIEW, EXPORT }

enum class ViewMode(val label: String) {
    VECTOR("Vector"), ORIGINAL("Original"), COMPARE("Compare"), LAYER("Layer"), OUTLINES("Outlines")
}

enum class SaveStatus { SAVED, PENDING, FAILED }

enum class BackgroundChoice(val label: String, val description: String, val engine: Background) {
    AUTO("Automatic", "Removes the color surrounding the artwork, plus any transparency.", Background.AUTO),
    TRANSPARENT("Transparent", "Removes only transparent pixels. Every opaque color is kept.", Background.PRESERVE),
    MANUAL("Pick color", "Removes the color you choose. Tap the image to sample it.", Background.MANUAL),
    PRESERVE("Keep all", "Keeps the whole canvas. Transparent areas are filled with the chosen color.", Background.CANVAS)
}

/** User-facing conversion choices. Defaults suit most flat illustrations. */
data class ConversionOptions(
    val name: String = "",
    val preset: Preset = Preset.BALANCED,
    val layerMode: LayerMode = LayerMode.STACKED,
    val background: BackgroundChoice = BackgroundChoice.AUTO,
    val manualRgb: Int = 0xffffff,
    val backgroundTolerance: Double = 10.0,
    val colorTolerance: Double = 5.6,
    val maxColors: Int = 24,
    val minPixels: Int = 2,
    val curveTolerance: Double = Preset.BALANCED.fitError,
    val diagonalShortcuts: Boolean = true,
    val alphaThreshold: Int = 128,
    val autoBacking: Boolean = true,
    val backingRgb: Int = 0x1c1b19
) {
    fun withPreset(preset: Preset): ConversionOptions {
        val defaults = preset.settings()
        return copy(preset = preset, colorTolerance = defaults.colorTolerance, maxColors = defaults.maxColors,
            minPixels = defaults.minPixels, curveTolerance = if (preset == Preset.REFERENCE) curveTolerance else preset.fitError)
    }

    fun restoreAdvanced() = ConversionOptions(name = name, preset = preset, layerMode = layerMode, background = background,
        manualRgb = manualRgb, autoBacking = autoBacking, backingRgb = backingRgb).withPreset(preset)

    fun toSettings(): Settings = preset.settings().copy(
        background = background.engine,
        manualRgb = manualRgb,
        backgroundTolerance = backgroundTolerance,
        alphaThreshold = alphaThreshold,
        maxColors = maxColors,
        colorTolerance = colorTolerance,
        minPixels = minPixels,
        simplify = if (preset == Preset.REFERENCE && !diagonalShortcuts) 0.0 else 0.45,
        layerMode = layerMode,
        backingRgb = if (autoBacking) null else backingRgb,
        fitError = if (preset == Preset.REFERENCE || abs(curveTolerance - preset.fitError) < 1e-9) null else curveTolerance
    )

    companion object {
        fun from(settings: Settings, name: String) = ConversionOptions(
            name = name,
            preset = settings.preset,
            layerMode = settings.layerMode,
            background = BackgroundChoice.entries.first { it.engine == settings.background },
            manualRgb = settings.manualRgb,
            backgroundTolerance = settings.backgroundTolerance,
            colorTolerance = settings.colorTolerance,
            maxColors = settings.maxColors,
            minPixels = settings.minPixels,
            curveTolerance = settings.fitError ?: settings.preset.fitError.takeIf { it > 0 } ?: Preset.BALANCED.fitError,
            diagonalShortcuts = settings.simplify > 0,
            alphaThreshold = settings.alphaThreshold,
            autoBacking = settings.backingRgb == null,
            backingRgb = settings.backingRgb ?: 0x1c1b19
        )
    }
}

data class ConversionProgress(val stage: String, val fraction: Float, val cancelling: Boolean = false)

/** Files rendered and validated in memory, waiting for a destination. */
data class ExportPlan(val files: List<ExportFile>, val folderName: String?) {
    val single get() = files.size == 1
}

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
                options = ConversionOptions(name = imported.displayName.substringBeforeLast('.').take(Project.MAX_NAME).ifBlank { "Untitled" })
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
        options = options.copy(background = BackgroundChoice.MANUAL, manualRgb = img.pixel(x, y) and 0xffffff)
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
                    val result = Converter().convert(img.raster, settings) { stage, fraction ->
                        job.ensureActive()
                        progress.value = ConversionProgress(stageLabel(stage), stageFraction(stage, fraction))
                    }
                    ensureActive()
                    progress.value = ConversionProgress("Saving project", 0.95f)
                    val source = SourceImage(ProjectStore.sourceFileName(img.mime), img.displayName, img.mime,
                        img.width, img.height, img.bytes.size.toLong(), img.sha256, img.hasTransparency)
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
                conversionError = "Not enough memory for this image with these settings. Try Clean, fewer colors or a smaller image."
            } catch (e: Exception) {
                progress.value = null
                conversionError = friendlyConversionError(e)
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
                    val bytes = store.readSource(current.id)
                    val raster = dev.ghosticus.vectorlayers.AndroidRasterDecoder.decode(bytes)
                    val size = raster.metadata.size
                    val pixels = IntArray(size.pixelCount.toInt()) { raster[it] }
                    ImportedImage(bytes, raster, current.source.displayName, raster.metadata.mime,
                        android.graphics.Bitmap.createBitmap(pixels, size.width, size.height, android.graphics.Bitmap.Config.ARGB_8888),
                        raster.hasTransparency)
                }
                regenerating = current
                image = imported
                importError = null
                conversionError = null
                options = ConversionOptions.from(current.original.settings, regeneratedName(current.name))
                screen = Screen.SETUP
            } catch (e: Exception) {
                say("The stored image could not be read: ${e.message}")
            }
        }
    }

    private fun regeneratedName(name: String): String {
        val suffix = " (new settings)"
        return name.take(Project.MAX_NAME - suffix.length).trimEnd() + suffix
    }

    // ---- Review ----
    var project by mutableStateOf<Project?>(null)
        private set
    private var history: EditHistory? = null
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    var selectedLayerId by mutableStateOf<String?>(null)
    var viewMode by mutableStateOf(ViewMode.VECTOR)
    var compareFraction by mutableFloatStateOf(0.5f)
    var sourceBitmap by mutableStateOf<ImageBitmap?>(null)
        private set
    var saveStatus by mutableStateOf(SaveStatus.SAVED)
        private set
    var opening by mutableStateOf(false)
        private set

    private val saveLock = Mutex()
    private var pendingSave: Job? = null
    @Volatile private var dirty = false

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
        history = EditHistory(p.state)
        syncHistory()
        sourceBitmap = bitmap
        selectedLayerId = p.state.layers.lastOrNull { it.visible }?.id ?: p.state.layers.lastOrNull()?.id
        viewMode = ViewMode.VECTOR
        saveStatus = SaveStatus.SAVED
        screen = Screen.REVIEW
        lastOpenedId = p.id
        prefs.edit().putString(LAST_PROJECT, p.id).apply()
        saved[OPEN_PROJECT] = p.id
        saved[OPEN_SCREEN] = Screen.REVIEW.name
        if (recovered) say("The last save was incomplete. The previous saved state was restored.")
    }

    fun edit(edit: LayerEdit) {
        val h = history ?: return
        when (val result = h.apply(edit)) {
            EditResult.Applied -> commit()
            EditResult.Unchanged -> Unit
            is EditResult.Rejected -> say(result.reason)
        }
    }

    fun undo() { if (history?.undo() == true) commit() }
    fun redo() { if (history?.redo() == true) commit() }

    fun resetToOriginal() {
        val p = project ?: return
        edit(LayerEdit.Replace(p.resetState()))
        say("Reset to the original conversion. Undo restores your edits.")
    }

    fun renameOpenProject(name: String) {
        val p = project ?: return
        val clean = try { Project.cleanName(name) } catch (e: IllegalArgumentException) {
            say(e.message ?: "Invalid name")
            return
        }
        project = p.copy(name = clean)
        scheduleSave()
    }

    private fun commit() {
        val h = history ?: return
        val p = project ?: return
        project = p.copy(state = h.current)
        syncHistory()
        if (selectedLayerId != null && h.current.layer(selectedLayerId!!) == null)
            selectedLayerId = h.current.layers.lastOrNull()?.id
        scheduleSave()
    }

    private fun syncHistory() {
        canUndo = history?.canUndo == true
        canRedo = history?.canRedo == true
    }

    private fun scheduleSave() {
        dirty = true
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
            if (!dirty) return@withLock
            val current = withContext(Dispatchers.Main) { project } ?: return@withLock
            dirty = false
            try {
                val stored = store.save(current)
                withContext(Dispatchers.Main) {
                    project?.let { now ->
                        if (now.id == stored.id) project = now.copy(modifiedAt = stored.modifiedAt, revision = stored.revision)
                    }
                    if (!dirty) saveStatus = SaveStatus.SAVED
                }
                writeThumbnail(stored)
            } catch (e: Exception) {
                dirty = true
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
        if (dirty) application.ioScope.launch { flushSave() }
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
            history = null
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
        val p = project ?: return
        if (p.export == prefs) return
        project = p.copy(export = prefs)
        scheduleSave()
    }

    /** Renders the files in memory, then hands them to [onReady] to choose a destination. */
    fun prepareExport(onReady: (ExportPlan) -> Unit) {
        val p = project ?: return
        if (exporting) return
        exporting = true
        viewModelScope.launch {
            try {
                val prefs = p.export
                val request = ExportRequest(prefs.format, prefs.scope, prefs.unit, prefs.width, prefs.flatnessPx,
                    prefs.singlePass, selectedLayerId)
                val files = withContext(Dispatchers.Default) { ProjectExport.render(p, request) }
                val folder = if (prefs.scope == ExportScope.EACH_VISIBLE_LAYER || files.size > 1)
                    "${ProjectExport.fileStem(p.name)}-${prefs.format.extension}-layers" else null
                val plan = ExportPlan(files, folder)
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
        if (dirty) application.ioScope.launch { flushSave() }
        super.onCleared()
    }

    private fun stageLabel(stage: Stage) = when (stage) {
        Stage.SEGMENTING -> "Separating colors"
        Stage.TRACING -> "Tracing outlines"
        Stage.SILHOUETTE -> "Building base silhouette"
        Stage.FITTING -> "Fitting curves"
    }

    private fun stageFraction(stage: Stage, fraction: Double) = when (stage) {
        Stage.SEGMENTING -> 0.05f
        Stage.TRACING -> 0.35f + 0.3f * fraction.toFloat()
        Stage.SILHOUETTE -> 0.68f
        Stage.FITTING -> 0.75f
    }

    private fun friendlyConversionError(e: Exception): String {
        val message = e.message ?: ""
        return when {
            "Too many" in message || "Unable to validate" in message ->
                "This image is too detailed for these settings. Try Clean, fewer colors or a larger minimum feature size."
            "Empty color mask" in message -> "No artwork was found. Try a different background option."
            message.isNotBlank() -> "Conversion failed: $message"
            else -> "Conversion failed."
        }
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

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
import dev.ghosticus.vectorlayers.core.project.EditResult
import dev.ghosticus.vectorlayers.core.project.ExportPlan
import dev.ghosticus.vectorlayers.core.project.ExportPrefs
import dev.ghosticus.vectorlayers.core.project.LayerEdit
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.core.project.ProjectListing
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

    private fun commit() {
        val s = session ?: return
        val state = s.project.state
        project = s.project
        syncHistory()
        if (selectedLayerId != null && state.layer(selectedLayerId!!) == null)
            selectedLayerId = state.layers.lastOrNull()?.id
        if (s.isDirty) scheduleSave()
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

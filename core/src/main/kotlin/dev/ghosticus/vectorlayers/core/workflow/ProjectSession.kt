package dev.ghosticus.vectorlayers.core.workflow

import dev.ghosticus.vectorlayers.core.project.EditHistory
import dev.ghosticus.vectorlayers.core.project.EditResult
import dev.ghosticus.vectorlayers.core.project.ExportPrefs
import dev.ghosticus.vectorlayers.core.project.LayerEdit
import dev.ghosticus.vectorlayers.core.project.Project
import dev.ghosticus.vectorlayers.core.project.ProjectStore

/**
 * One open project: its current state, undo and redo, and which changes still need saving.
 *
 * Platform-neutral and synchronous. A front end applies edits from its UI thread, takes a
 * [SaveTicket] when it decides to save (debounced, on pause, on close), writes it with
 * [ProjectStore.save] on a background thread and reports the result back with [saved].
 * Edits made while a save is running stay pending, so no change is ever reported as saved
 * before it is on disk. Methods are synchronized so the save callback can arrive from any thread.
 */
class ProjectSession(initial: Project, historyLimit: Int = 100) {
    /** A consistent project to write, and the change it covers. */
    class SaveTicket internal constructor(val project: Project, internal val change: Long)

    private val history = EditHistory(initial.state, historyLimit)
    private var changes = 0L
    private var savedChanges = 0L

    @get:Synchronized
    var project: Project = initial
        private set

    val id get() = project.id
    val canUndo @Synchronized get() = history.canUndo
    val canRedo @Synchronized get() = history.canRedo
    val isDirty @Synchronized get() = changes != savedChanges

    @Synchronized
    fun apply(edit: LayerEdit): EditResult {
        val result = history.apply(edit)
        if (result == EditResult.Applied) stateChanged()
        return result
    }

    @Synchronized
    fun undo(): Boolean = history.undo().also { if (it) stateChanged() }

    @Synchronized
    fun redo(): Boolean = history.redo().also { if (it) stateChanged() }

    /** Returns the layers to the first conversion. Undo restores the edits. */
    @Synchronized
    fun resetToOriginal(): EditResult = apply(LayerEdit.Replace(project.resetState()))

    /** Renames the project; throws IllegalArgumentException with a readable message for an invalid name. */
    @Synchronized
    fun rename(name: String) {
        val clean = Project.cleanName(name)
        if (clean == project.name) return
        project = project.copy(name = clean)
        changes++
    }

    @Synchronized
    fun updateExport(prefs: ExportPrefs): Boolean {
        if (project.export == prefs) return false
        project = project.copy(export = prefs)
        changes++
        return true
    }

    /** The state to save now, or null when everything is already saved. */
    @Synchronized
    fun saveTicket(): SaveTicket? = if (isDirty) SaveTicket(project, changes) else null

    /** Records a completed save of [ticket]; [stored] is what [ProjectStore.save] returned. */
    @Synchronized
    fun saved(ticket: SaveTicket, stored: Project) {
        if (stored.id == project.id) project = project.copy(modifiedAt = stored.modifiedAt, revision = stored.revision)
        savedChanges = maxOf(savedChanges, ticket.change)
    }

    private fun stateChanged() {
        project = project.copy(state = history.current)
        changes++
    }
}

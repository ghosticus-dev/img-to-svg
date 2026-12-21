package dev.ghosticus.vectorlayers.core.project

/** A reversible change to the editable layer state. */
sealed interface LayerEdit {
    data class Rename(val id: String, val name: String) : LayerEdit
    data class Recolor(val id: String, val rgb: Int) : LayerEdit
    data class SetVisible(val id: String, val visible: Boolean) : LayerEdit
    data class SetLocked(val id: String, val locked: Boolean) : LayerEdit
    /** Positive moves toward the top of the stack. */
    data class Move(val id: String, val offset: Int) : LayerEdit
    data class Delete(val id: String) : LayerEdit
    /** Replaces the rings of a single unlocked layer (shape, node, curve, or boolean edits). */
    data class ReplaceRings(val id: String, val rings: List<dev.ghosticus.vectorlayers.core.Ring>) : LayerEdit
    /** Replaces the whole state, for example to reset to the original conversion. */
    data class Replace(val state: EditState) : LayerEdit
}

class EditRejected(message: String) : IllegalArgumentException(message)

/** Applies an edit without mutating [this]. Throws [EditRejected] for invalid or locked targets. */
fun EditState.apply(edit: LayerEdit): EditState {
    fun target(id: String): Pair<Int, EditableLayer> {
        val index = layers.indexOfFirst { it.id == id }
        if (index < 0) throw EditRejected("Layer no longer exists")
        return index to layers[index]
    }
    fun unlocked(id: String): Pair<Int, EditableLayer> {
        val found = target(id)
        if (found.second.locked) throw EditRejected("“${found.second.name}” is locked")
        return found
    }
    fun replace(index: Int, layer: EditableLayer) = EditState(layers.toMutableList().also { it[index] = layer })
    return when (edit) {
        is LayerEdit.Rename -> {
            val (i, layer) = unlocked(edit.id)
            val name = try { Project.cleanName(edit.name) } catch (e: IllegalArgumentException) {
                throw EditRejected(e.message ?: "Invalid name")
            }
            replace(i, layer.copy(name = name))
        }
        is LayerEdit.Recolor -> {
            if (edit.rgb !in 0..0xffffff) throw EditRejected("Invalid color")
            val (i, layer) = unlocked(edit.id)
            replace(i, layer.copy(rgb = edit.rgb))
        }
        is LayerEdit.SetVisible -> {
            val (i, layer) = target(edit.id)
            replace(i, layer.copy(visible = edit.visible))
        }
        is LayerEdit.SetLocked -> {
            val (i, layer) = target(edit.id)
            replace(i, layer.copy(locked = edit.locked))
        }
        is LayerEdit.Move -> {
            val (i, layer) = unlocked(edit.id)
            if (layer.isBacking) throw EditRejected("The base silhouette stays beneath all layers")
            val floor = if (backing != null) 1 else 0
            val to = (i + edit.offset).coerceIn(floor, layers.lastIndex)
            if (layers[to].locked && to != i) throw EditRejected("“${layers[to].name}” is locked")
            EditState(layers.toMutableList().also { it.removeAt(i); it.add(to, layer) })
        }
        is LayerEdit.Delete -> {
            val (i, _) = unlocked(edit.id)
            EditState(layers.toMutableList().also { it.removeAt(i) })
        }
        is LayerEdit.ReplaceRings -> {
            val (i, layer) = unlocked(edit.id)
            replace(i, layer.copy(rings = edit.rings.toList()))
        }
        is LayerEdit.Replace -> edit.state
    }
}

sealed interface EditResult {
    data object Applied : EditResult
    data object Unchanged : EditResult
    data class Rejected(val reason: String) : EditResult
}

/** Linear undo and redo over immutable states. Kept in memory for the open session. */
class EditHistory(initial: EditState, private val limit: Int = 100) {
    private val past = ArrayDeque<EditState>()
    private val future = ArrayDeque<EditState>()
    var current: EditState = initial
        private set

    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    fun apply(edit: LayerEdit): EditResult {
        val next = try { current.apply(edit) } catch (e: EditRejected) {
            return EditResult.Rejected(e.message ?: "Edit rejected")
        }
        if (next == current) return EditResult.Unchanged
        past.addLast(current)
        if (past.size > limit) past.removeFirst()
        future.clear()
        current = next
        return EditResult.Applied
    }

    fun undo(): Boolean {
        val previous = past.removeLastOrNull() ?: return false
        future.addLast(current)
        current = previous
        return true
    }

    fun redo(): Boolean {
        val next = future.removeLastOrNull() ?: return false
        past.addLast(current)
        current = next
        return true
    }
}

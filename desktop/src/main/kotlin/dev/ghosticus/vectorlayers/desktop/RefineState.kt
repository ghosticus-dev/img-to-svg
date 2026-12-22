package dev.ghosticus.vectorlayers.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.ghosticus.vectorlayers.core.edit.DocumentCommands
import dev.ghosticus.vectorlayers.core.edit.NodeRef
import dev.ghosticus.vectorlayers.core.edit.PathTool
import dev.ghosticus.vectorlayers.core.edit.PathToolResult
import dev.ghosticus.vectorlayers.core.edit.PathTools
import dev.ghosticus.vectorlayers.core.edit.ShapeRef
import dev.ghosticus.vectorlayers.core.project.EditState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

enum class RefineTool(val label: String, val help: String) {
    SIMPLIFY("Simplify", "Fewer nodes. Corners and holes stay; curves may move by up to the distance below."),
    SMOOTH("Smooth", "Evens out bumps and kinks. The number of nodes stays the same."),
    ROUND("Round", "Replaces sharp corners with arcs. Short edges and narrow parts get a smaller radius.")
}

enum class RefineScope(val label: String) { SELECTION("Selected"), LAYERS("Layer"), DOCUMENT("All layers") }

/** The Refine panel: a path tool, its settings and a preview that touches nothing until it is applied. */
class RefineState(private val app: AppState) {
    var tool by mutableStateOf<RefineTool?>(null)
        private set
    /** Counts openings, so that each one computes a preview even with unchanged settings. */
    var request by mutableStateOf(0)
        private set
    var tolerance by mutableStateOf(1.0)
    var strength by mutableStateOf(0.5)
    var keepCorners by mutableStateOf(true)
    var radius by mutableStateOf(4.0)
    var scope by mutableStateOf(RefineScope.LAYERS)
    var joined by mutableStateOf(true)
    var showPreview by mutableStateOf(true)
    var showNodes by mutableStateOf(true)
    var result by mutableStateOf<PathToolResult?>(null)
        private set
    var problem by mutableStateOf<String?>(null)
        private set

    /** What the canvas shows instead of the document, while the panel is open. */
    val preview: EditState? get() = result?.state?.takeIf { showPreview && tool != null }

    fun open(which: RefineTool) {
        if (app.project == null) return
        if (tool == null) scope = if (app.selection.isNotEmpty() || app.selectedAnchors.isNotEmpty()) RefineScope.SELECTION else RefineScope.LAYERS
        if (tool != which) { result = null; problem = null }
        tool = which
        request++
    }

    fun close() { tool = null; result = null; problem = null }

    /** Corners picked with the Node tool, which Round can work on alone. */
    val pickedCorners get() = if (tool == RefineTool.ROUND && scope == RefineScope.SELECTION) app.selectedAnchors.size else 0

    private fun targets(state: EditState): Set<ShapeRef> = when (scope) {
        RefineScope.SELECTION -> {
            val layer = app.selectedLayerId?.let { state.layer(it) }
            if (app.selectedAnchors.isNotEmpty() && layer != null) app.selectedAnchors.mapTo(LinkedHashSet()) { a ->
                val ring = layer.rings[a.ringIndex]
                ShapeRef(layer.id, if (ring.hole) ring.parent ?: a.ringIndex else a.ringIndex)
            } else app.selection
        }
        RefineScope.LAYERS -> state.layers.filter { it.id in app.selectedLayers }.flatMapTo(LinkedHashSet()) { DocumentCommands.shapesIn(it) }
        RefineScope.DOCUMENT -> state.layers.filter { !it.locked }.flatMapTo(LinkedHashSet()) { DocumentCommands.shapesIn(it) }
    }

    private fun pathTool(): PathTool? = when (tool) {
        null -> null
        RefineTool.SIMPLIFY -> PathTool.Simplify(tolerance)
        RefineTool.SMOOTH -> PathTool.Smooth(strength, keepCorners)
        RefineTool.ROUND -> PathTool.Round(radius, if (pickedCorners == 0) null
            else app.selectedAnchors.mapTo(HashSet()) { NodeRef(app.selectedLayerId!!, it) })
    }

    /** Recomputes the preview for the current settings; the panel calls this whenever something changes. */
    suspend fun compute(wait: Long = 40) {
        val p = app.project ?: return close()
        val what = pathTool() ?: return
        val refs = targets(p.state)
        delay(wait)
        if (refs.isEmpty()) {
            result = null
            problem = if (scope == RefineScope.SELECTION) "Select shapes with the Shape or Area tool first." else "There is nothing unlocked to change here."
            return
        }
        val joined = joined
        val outcome = withContext(Dispatchers.Default) { runCatching { PathTools.run(p.state, refs, what, p.size, joined) } }
        result = outcome.getOrNull()
        problem = outcome.exceptionOrNull()?.let { it.message ?: "This selection cannot be changed." }
    }

    /** Commits the current settings as one undoable step and closes the panel. */
    fun apply(): Boolean {
        val p = app.project ?: return false
        val what = pathTool() ?: return false
        val refs = targets(p.state)
        val before = PathTools.nodeCount(p.state, refs)
        if (!app.applyCommand(PathTools.apply(p.state, refs, what, p.size, app.projectLayerMode(), joined))) return false
        val after = PathTools.nodeCount(app.project!!.state, refs)
        val name = tool!!.label
        close()
        app.say("$name applied: $before → $after nodes", "Undo") { app.undo() }
        return true
    }
}

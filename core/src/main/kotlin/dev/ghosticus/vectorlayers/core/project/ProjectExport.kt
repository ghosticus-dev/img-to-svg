package dev.ghosticus.vectorlayers.core.project

import dev.ghosticus.vectorlayers.core.Dxf
import dev.ghosticus.vectorlayers.core.ExportOptions
import dev.ghosticus.vectorlayers.core.Layer
import dev.ghosticus.vectorlayers.core.Mask
import dev.ghosticus.vectorlayers.core.Snapshot
import dev.ghosticus.vectorlayers.core.Svg
import dev.ghosticus.vectorlayers.core.edit.GeometryValidator
import dev.ghosticus.vectorlayers.core.model.RasterSize

data class ExportRequest(
    val format: VectorFormat,
    val scope: ExportScope,
    val unit: LengthUnit = LengthUnit.MILLIMETER,
    val width: Double? = null,
    val flatnessPx: Double = 0.1,
    val singlePass: Boolean = false,
    val selectedLayerId: String? = null
) {
    fun physicalHeight(source: SourceImage) = width?.let { it * source.height / source.width }
}

/** A rendered file, complete in memory before anything is written. */
data class ExportFile(val name: String, val mime: String, val text: String)

class ExportException(message: String) : IllegalArgumentException(message)

/**
 * Renders exports from the current editable state with the Phase I-A writers.
 * The original conversion is never modified.
 */
object ProjectExport {
    /** Stable, file-safe identifiers for SVG ids and DXF layer names. */
    fun exportIds(state: EditState): Map<String, String> {
        val used = HashSet<String>()
        return state.layers.associate { layer ->
            var base = layer.name.map { if (it.isLetterOrDigit() && it.code < 128) it else '_' }
                .joinToString("").replace(Regex("_+"), "_").trim('_').take(40)
            if (base.isEmpty() || !base.first().isLetter()) base = "L_$base".trimEnd('_')
            var id = base
            var n = 2
            while (!used.add(id.lowercase())) id = "${base}_${n++}"
            layer.id to id
        }
    }

    /** All current layers in paint order, named for export. Hidden layers are included for consistent validation. */
    fun snapshot(project: Project): Snapshot {
        val ids = exportIds(project.state)
        val masks = project.original.layers.associate { it.id to it.mask }
        val layers = project.state.layers.map { layer ->
            Layer(layer.rgb, layer.sourceId?.let { masks[it] } ?: Mask.EMPTY, layer.rings, layer.kind,
                ids.getValue(layer.id), layer.name,
                !layer.isBacking && GeometryValidator.hasOverlappingShapes(layer.rings, project.original.metadata.size))
        }
        return Snapshot.of(project.original.metadata, project.original.settings, project.original.backgroundRgb, layers)
    }

    fun fileStem(name: String): String {
        val stem = name.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '-' }
            .joinToString("").replace(Regex("-+"), "-").trim('-').take(48)
        return stem.ifEmpty { "img-to-svg" }
    }

    fun render(project: Project, request: ExportRequest): List<ExportFile> {
        val state = project.state
        val ids = exportIds(state)
        // An empty layer is a valid part of a project, but a file has nothing to write for it.
        val inScope: List<EditableLayer> = when (request.scope) {
            ExportScope.VISIBLE_COMBINED, ExportScope.EACH_VISIBLE_LAYER -> state.layers.filter { it.visible }
            ExportScope.SELECTED_LAYER -> listOfNotNull(request.selectedLayerId?.let { state.layer(it) })
            ExportScope.BACKING_ONLY -> listOfNotNull(state.backing)
        }
        val chosen = inScope.filter { it.rings.isNotEmpty() }
        if (inScope.isNotEmpty() && chosen.isEmpty()) throw ExportException(
            inScope.singleOrNull()?.let { "“${it.name}” has no geometry" } ?: "The visible layers are empty")
        if (chosen.isEmpty()) throw ExportException(when (request.scope) {
            ExportScope.SELECTED_LAYER -> "Select a layer to export"
            ExportScope.BACKING_ONLY -> "This project has no base silhouette"
            else -> "No visible layers to export"
        })
        val rasterSize = RasterSize(project.source.width, project.source.height)
        for (layer in chosen) {
            val report = GeometryValidator.validateLayer(layer, rasterSize)
            if (!report.isValid) {
                throw ExportException("Cannot export “${layer.name}”: ${report.errors.first().message}")
            }
        }
        if (request.singlePass && request.format == VectorFormat.DXF && chosen.size > 1 && chosen.any { it.isBacking })
            throw ExportException("Single-pass DXF merges shared cuts and cannot separate stacked materials. " +
                "Use layered DXF or export the base separately.")
        val width = request.width
        val base = ExportOptions(
            widthMm = width?.takeIf { request.unit == LengthUnit.MILLIMETER },
            widthIn = width?.takeIf { request.unit == LengthUnit.INCH },
            flatnessPx = request.flatnessPx,
            singlePass = request.singlePass && request.format == VectorFormat.DXF
        )
        val snapshot = snapshot(project)
        val writer = if (request.format == VectorFormat.SVG) Svg else Dxf
        val stem = fileStem(project.name)
        fun file(suffix: String, layers: List<EditableLayer>): ExportFile {
            val options = base.copy(ids = layers.map { ids.getValue(it.id) }.toSet())
            val text = try { writer.render(snapshot, options) } catch (e: IllegalArgumentException) {
                throw ExportException("Export failed: ${e.message ?: "invalid geometry"}")
            }
            val name = if (suffix.isEmpty()) "$stem.${request.format.extension}" else "$stem-$suffix.${request.format.extension}"
            return ExportFile(name, request.format.mime, text)
        }
        return when (request.scope) {
            ExportScope.VISIBLE_COMBINED -> listOf(file("", chosen))
            ExportScope.BACKING_ONLY -> listOf(file("base", chosen))
            ExportScope.SELECTED_LAYER, ExportScope.EACH_VISIBLE_LAYER -> chosen.mapIndexed { i, layer ->
                val order = (state.layers.indexOf(layer) + 1).toString().padStart(2, '0')
                file(if (layer.isBacking) "$order-base" else "$order-${fileStem(layer.name)}", listOf(layer))
            }
        }
    }
}

/**
 * Files rendered and validated in memory, waiting for the platform to pick a destination:
 * a save dialog for one file, a folder (named [folderName]) for several.
 */
data class ExportPlan(val files: List<ExportFile>, val folderName: String?) {
    val single get() = files.size == 1

    companion object {
        /** Renders [project]'s saved export preferences. Throws [ExportException] with a readable message. */
        fun of(project: Project, selectedLayerId: String?): ExportPlan {
            val prefs = project.export
            val request = ExportRequest(prefs.format, prefs.scope, prefs.unit, prefs.width, prefs.flatnessPx,
                prefs.singlePass, selectedLayerId)
            val files = ProjectExport.render(project, request)
            val folder = if (prefs.scope == ExportScope.EACH_VISIBLE_LAYER || files.size > 1)
                "${ProjectExport.fileStem(project.name)}-${prefs.format.extension}-layers" else null
            return ExportPlan(files, folder)
        }
    }
}

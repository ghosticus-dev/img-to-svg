package dev.ghosticus.vectorlayers.core.project

import dev.ghosticus.vectorlayers.core.LayerKind
import dev.ghosticus.vectorlayers.core.Ring
import dev.ghosticus.vectorlayers.core.Snapshot

/** The imported file, kept byte for byte inside the project. */
data class SourceImage(
    val fileName: String,
    val displayName: String,
    val mime: String,
    val width: Int,
    val height: Int,
    val byteSize: Long,
    val sha256: String,
    val hasTransparency: Boolean
) {
    companion object {
        /**
         * The original file's name for display only: any directory part is removed, so no
         * device-specific path is ever stored and projects move freely between platforms.
         */
        fun cleanDisplayName(name: String): String =
            name.substringAfterLast('/').substringAfterLast('\\').filterNot { it.isISOControl() }.trim().take(255).ifEmpty { "image" }
    }
}

/**
 * One layer of the current, editable state. Geometry is held per layer so
 * later node editing can replace [rings] without touching the original
 * conversion. [sourceId] names the original layer it came from.
 */
data class EditableLayer(
    val id: String,
    val sourceId: String?,
    val kind: LayerKind,
    val name: String,
    val rgb: Int,
    val visible: Boolean,
    val locked: Boolean,
    val rings: List<Ring>
) {
    val isBacking get() = kind == LayerKind.BACKING
    val hex get() = "#" + rgb.toString(16).padStart(6, '0')
}

/** Layers in paint order: index 0 is the bottom. A backing, when present, stays at index 0. */
data class EditState(val layers: List<EditableLayer>) {
    fun layer(id: String) = layers.firstOrNull { it.id == id }
    val backing get() = layers.firstOrNull { it.isBacking }

    companion object {
        /**
         * The editable state that a fresh conversion starts from. A stacked
         * color layer that matches the backing color is kept, but starts
         * hidden because the backing already shows that color.
         */
        fun initial(snapshot: Snapshot): EditState {
            val names = ColorNames.unique(snapshot.layers.map { if (it.isBacking) null else it.rgb })
            return EditState(snapshot.layers.mapIndexed { i, layer ->
                EditableLayer(
                    id = layer.id,
                    sourceId = layer.id,
                    kind = layer.kind,
                    name = if (layer.isBacking) "Base silhouette" else names[i]!!,
                    rgb = layer.rgb,
                    visible = !snapshot.matchesBacking(layer),
                    locked = layer.isBacking,
                    rings = layer.rings
                )
            })
        }
    }
}

enum class VectorFormat(val extension: String, val mime: String) {
    SVG("svg", "image/svg+xml"), DXF("dxf", "application/dxf")
}

enum class LengthUnit(val symbol: String, val millimeters: Double) {
    MILLIMETER("mm", 1.0), INCH("in", 25.4)
}

enum class ExportScope { VISIBLE_COMBINED, EACH_VISIBLE_LAYER, SELECTED_LAYER, BACKING_ONLY }

data class ExportPrefs(
    val format: VectorFormat = VectorFormat.SVG,
    val scope: ExportScope = ExportScope.VISIBLE_COMBINED,
    val unit: LengthUnit = LengthUnit.MILLIMETER,
    /** Physical width in [unit]; null exports in source pixel units. */
    val width: Double? = 150.0,
    val flatnessPx: Double = 0.1,
    val singlePass: Boolean = false
) {
    init {
        require(width == null || (width.isFinite() && width > 0 && width <= 100_000)) { "Width must be positive" }
        require(flatnessPx in 0.001..1.0) { "Flattening tolerance must be between 0.001 and 1 px" }
    }
}

/**
 * A saved project. [original] is the immutable first conversion, including
 * masks and geometry. [state] is the current editable result. Exports are
 * rendered from [state] on request and never stored here.
 */
data class Project(
    val id: String,
    val name: String,
    val createdAt: Long,
    val modifiedAt: Long,
    val revision: Long,
    val source: SourceImage,
    val original: Snapshot,
    val state: EditState,
    val export: ExportPrefs
) {
    fun resetState() = EditState.initial(original)

    companion object {
        const val FORMAT = "img-to-svg.project"
        const val ORIGINAL_FORMAT = "img-to-svg.original"
        const val SCHEMA_VERSION = 1
        const val MAX_NAME = 80

        fun cleanName(raw: String): String {
            val name = raw.filter { !it.isISOControl() }.trim().replace(Regex("\\s+"), " ")
            require(name.isNotEmpty()) { "Name cannot be empty" }
            require(name.length <= MAX_NAME) { "Name is longer than $MAX_NAME characters" }
            return name
        }
    }
}

/** Short, readable names for palette colors, made unique with a number. */
object ColorNames {
    fun describe(rgb: Int): String {
        val r = (rgb shr 16 and 255) / 255.0
        val g = (rgb shr 8 and 255) / 255.0
        val b = (rgb and 255) / 255.0
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val light = (max + min) / 2
        val chroma = max - min
        if (light < 0.09) return "Black"
        if (light > 0.94 && chroma < 0.12) return "White"
        if (chroma < 0.08 || (chroma < 0.14 && light < 0.25)) return when {
            light < 0.3 -> "Charcoal"
            light < 0.6 -> "Gray"
            else -> "Light gray"
        }
        val hue = when (max) {
            r -> 60 * (((g - b) / chroma).mod(6.0))
            g -> 60 * ((b - r) / chroma + 2)
            else -> 60 * ((r - g) / chroma + 4)
        }
        val saturation = chroma / (1 - kotlin.math.abs(2 * light - 1)).coerceAtLeast(1e-6)
        val family = when {
            hue < 15 || hue >= 340 -> if (light < 0.45 && saturation < 0.75) "Brown" else "Red"
            hue < 45 -> if (light < 0.5) "Brown" else if (saturation < 0.6) "Tan" else "Orange"
            hue < 70 -> if (light < 0.4) "Olive" else "Yellow"
            hue < 160 -> "Green"
            hue < 200 -> "Teal"
            hue < 255 -> "Blue"
            hue < 290 -> "Purple"
            else -> "Pink"
        }
        val shade = when {
            light < 0.28 -> "Dark "
            light > 0.78 -> "Pale "
            light > 0.62 -> "Light "
            else -> ""
        }
        return (shade + family.lowercase()).replaceFirstChar { it.uppercase() }
    }

    /** Null entries stay null. Repeated names gain " 2", " 3" and so on. */
    fun unique(colors: List<Int?>): List<String?> {
        val seen = HashMap<String, Int>()
        return colors.map { rgb ->
            rgb?.let {
                val base = describe(it)
                val n = seen.merge(base, 1, Int::plus)!!
                if (n == 1) base else "$base $n"
            }
        }
    }
}

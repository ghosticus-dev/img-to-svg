package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.edit.DocumentCommands
import dev.ghosticus.vectorlayers.core.edit.PathTool
import dev.ghosticus.vectorlayers.core.edit.PathTools
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.EditState
import dev.ghosticus.vectorlayers.core.project.EditableLayer
import java.io.Serializable
import java.util.Collections

data class Metadata(val size: RasterSize, val mime: String = "image/raw") : Serializable {
    init {
        require(size.pixelCount <= MAX_PIXELS && maxOf(size.width, size.height) <= MAX_SIDE) {
            "Image exceeds the 4 MiPixel or 16384 pixel side limit"
        }
    }

    companion object {
        const val MAX_PIXELS = 4_194_304L
        const val MAX_SIDE = 16384
    }
}

class Raster(val metadata: Metadata, pixels: IntArray) {
    init { require(metadata.size.pixelCount == pixels.size.toLong()) }
    private val data = pixels.copyOf()
    operator fun get(index: Int) = data[index]
    val hasTransparency: Boolean get() = data.any { it ushr 24 < 255 }
}

/**
 * Platform adapter that turns encoded PNG, JPEG or WebP bytes into sRGB ARGB pixels.
 * Android uses BitmapFactory; a desktop front end can use its own codec. Implementations
 * throw IllegalArgumentException for unsupported, damaged or oversized input.
 */
fun interface RasterDecoder {
    fun decode(bytes: ByteArray): Raster

    /** Encoded dimensions without decoding pixels, used to explain size errors; null if unknown. */
    fun bounds(bytes: ByteArray): RasterSize? = null
}

/**
 * How the background is separated from the artwork.
 *
 * AUTO removes a dominant border color. MANUAL removes [Settings.manualRgb].
 * PRESERVE keeps every opaque color, so only transparent pixels are excluded.
 * CANVAS keeps the whole canvas: transparent pixels are composited over
 * [Settings.manualRgb] on a working copy before segmentation.
 */
enum class Background { AUTO, MANUAL, PRESERVE, CANVAS }

enum class Preset(val fitError: Double) {
    CLEAN(1.12), BALANCED(0.92), DETAILED(0.73), REFERENCE(0.0);

    fun settings() = when (this) {
        CLEAN -> Settings(preset = this, colorTolerance = 5.6)
        DETAILED -> Settings(preset = this, colorTolerance = 5.3, maxColors = 40)
        else -> Settings(preset = this)
    }
}

/**
 * Layer generation, independent of the tracing preset.
 *
 * SEPARATED keeps the independent color layers of Phase I and I-A.
 * STACKED adds a filled exterior silhouette beneath the color layers.
 * OUTLINE produces only that silhouette.
 */
enum class LayerMode { STACKED, SEPARATED, OUTLINE }

enum class LayerKind { COLOR, BACKING }

/** A rectangle of source pixels, with the top-left corner included. */
data class PixelRect(val x: Int, val y: Int, val width: Int, val height: Int) : Serializable {
    init { require(x >= 0 && y >= 0 && width >= MIN_SIDE && height >= MIN_SIDE) { "A region needs at least $MIN_SIDE × $MIN_SIDE pixels" } }

    fun fits(size: RasterSize) = x.toLong() + width <= size.width && y.toLong() + height <= size.height

    companion object {
        const val MIN_SIDE = 4

        /** The region spanned by two corners in any order, clamped to the image; null when it is too small. */
        fun between(x0: Double, y0: Double, x1: Double, y1: Double, size: RasterSize): PixelRect? {
            val left = kotlin.math.floor(minOf(x0, x1)).toInt().coerceIn(0, size.width)
            val top = kotlin.math.floor(minOf(y0, y1)).toInt().coerceIn(0, size.height)
            val right = kotlin.math.ceil(maxOf(x0, x1)).toInt().coerceIn(0, size.width)
            val bottom = kotlin.math.ceil(maxOf(y0, y1)).toInt().coerceIn(0, size.height)
            return if (right - left < MIN_SIDE || bottom - top < MIN_SIDE) null else PixelRect(left, top, right - left, bottom - top)
        }
    }
}

data class Settings(
    val background: Background = Background.AUTO,
    val manualRgb: Int = 0xffffff,
    val backgroundTolerance: Double = 10.0,
    val alphaThreshold: Int = 128,
    val maxColors: Int = 24,
    val colorTolerance: Double = 5.6,
    val minPixels: Int = 2,
    val simplify: Double = 0.45,
    val preset: Preset = Preset.REFERENCE,
    val layerMode: LayerMode = LayerMode.SEPARATED,
    /** Backing color. Null selects the color that covers most of the exterior edge. */
    val backingRgb: Int? = null,
    /** Curve fitting tolerance in source pixels. Null uses the preset value. Ignored by REFERENCE. */
    val fitError: Double? = null,
    /**
     * Converts only this part of the image, exactly as if it had been cropped first. The canvas keeps
     * the size of the source and the result stays in place, so the origin does not move.
     */
    val region: PixelRect? = null,
    /** Rounds clear corners by up to this many source pixels. Null keeps them. Ignored by REFERENCE. */
    val cornerRadius: Double? = null
) : Serializable {
    init {
        require(manualRgb in 0..0xffffff && alphaThreshold in 1..255)
        require(backgroundTolerance in 0.0..100.0 && colorTolerance in 0.0..100.0)
        require(maxColors in 1..64 && minPixels in 1..1_000_000 && simplify in 0.0..0.5)
        require(backingRgb == null || backingRgb in 0..0xffffff)
        require(fitError == null || fitError in MIN_FIT..MAX_FIT)
        require(cornerRadius == null || cornerRadius in MIN_RADIUS..MAX_RADIUS)
    }

    val effectiveFitError get() = if (preset == Preset.REFERENCE) 0.0 else fitError ?: preset.fitError

    companion object {
        const val MIN_FIT = 0.3
        const val MAX_FIT = 2.0
        const val MIN_RADIUS = 0.5
        const val MAX_RADIUS = 40.0
    }
}

internal fun <T> frozen(values: Collection<T>): List<T> =
    Collections.unmodifiableList(ArrayList(values))

class Mask internal constructor(internal val bits: java.util.BitSet) : Serializable {
    operator fun get(index: Int) = bits[index]
    val pixels get() = bits.cardinality()
    fun editableCopy() = bits.clone() as java.util.BitSet

    companion object {
        fun of(bits: java.util.BitSet) = Mask(bits.clone() as java.util.BitSet)
        val EMPTY = Mask(java.util.BitSet())
    }
}

data class Point(val x: Int, val y: Int) : Serializable

// Last node connects to first. Parent is an index within the same layer.
class Ring internal constructor(
    val nodes: List<Point>, val parent: Int?, val hole: Boolean,
    val segments: List<Segment> = emptyList()
) : Serializable {
    val anchorCount get() = segments.size.takeIf { it > 0 } ?: nodes.size
}

const val BACKING_ID = "backing"

class Layer internal constructor(
    val rgb: Int, val mask: Mask, val rings: List<Ring>,
    val kind: LayerKind = LayerKind.COLOR, id: String? = null, name: String? = null,
    /** Independent shapes cover each other. Never true for a conversion, only after editing. */
    val overlapping: Boolean = false
) : Serializable {
    val hex = rgb.toString(16).padStart(6, '0')
    val id = id ?: if (kind == LayerKind.BACKING) BACKING_ID else "ink_$hex"
    val name = name ?: if (kind == LayerKind.BACKING) "Base silhouette" else "Color #$hex"
    val components get() = rings.count { !it.hole }
    val isBacking get() = kind == LayerKind.BACKING

    internal fun withRings(rings: List<Ring>) = Layer(rgb, mask, rings, kind, id, name, overlapping)
}

class Snapshot internal constructor(
    val metadata: Metadata, val settings: Settings, val backgroundRgb: Int?, val layers: List<Layer>
) : Serializable {
    val backing: Layer? get() = layers.firstOrNull { it.isBacking }

    /** A stacked color layer that matches the backing color adds no visible detail. */
    fun matchesBacking(layer: Layer): Boolean {
        val base = backing ?: return false
        return !layer.isBacking && layer.rgb == base.rgb
    }

    companion object {
        /** Rebuilds a snapshot from validated parts, for example a loaded project. */
        internal fun of(metadata: Metadata, settings: Settings, backgroundRgb: Int?, layers: List<Layer>) =
            Snapshot(metadata, settings, backgroundRgb, frozen(layers))
    }
}

data class Conversion(val original: Snapshot, val segmentationNs: Long, val tracingNs: Long)

data class Separation(val background: Int?, val masks: Map<Int, Mask>)
fun interface Segmenter { fun separate(image: Raster, settings: Settings): Separation }
fun interface Tracer { fun trace(size: RasterSize, mask: Mask, tolerance: Double, labels: ByteArray): List<Ring> }

enum class Stage { SEGMENTING, TRACING, SILHOUETTE, FITTING }

/**
 * Receives coarse progress. Throwing from [onStage], for example a
 * CancellationException, stops the conversion at the next checkpoint.
 */
fun interface ProgressListener {
    fun onStage(stage: Stage, fraction: Double)

    companion object { val NONE = ProgressListener { _, _ -> } }
}

class Converter(private val segmenter: Segmenter = Palette, private val tracer: Tracer = GridTracer) {
    fun convert(image: Raster, settings: Settings = Settings(), progress: ProgressListener = ProgressListener.NONE): Conversion {
        settings.region?.let { return convertRegion(image, it, settings, progress) }
        val start = System.nanoTime()
        progress.onStage(Stage.SEGMENTING, 0.0)
        val source = if (settings.background == Background.CANVAS) image.flattened(settings.manualRgb) else image
        val separation = segmenter.separate(source, settings)
        val split = System.nanoTime()
        val size = image.metadata.size
        var remaining = 500_000
        val labels = ByteArray(size.pixelCount.toInt())
        separation.masks.values.forEachIndexed { index, mask ->
            for (i in labels.indices) if (mask[i]) labels[i] = (index + 1).toByte()
        }
        val reference = settings.preset == Preset.REFERENCE
        val tolerance = if (reference) settings.simplify else 0.0
        val count = separation.masks.size
        val layers = separation.masks.entries.mapIndexed { index, (rgb, mask) ->
            progress.onStage(Stage.TRACING, index.toDouble() / count)
            val rings = tracer.trace(size, mask, tolerance, labels)
            remaining -= rings.sumOf { it.nodes.size }
            require(remaining >= 0) { "Too many vector nodes" }
            Layer(rgb, mask, frozen(rings))
        }
        // The silhouette is traced with the color labels, so its exterior is cut
        // at the same junctions and reuses the color layers' fitted boundaries.
        val backing = if (settings.layerMode == LayerMode.SEPARATED || layers.isEmpty()) null else {
            progress.onStage(Stage.SILHOUETTE, 0.0)
            val bits = silhouette(separation.masks.values, size)
            val mask = Mask(bits)
            val rgb = settings.backingRgb ?: exteriorColor(bits, separation.masks, size)
            val rings = tracer.trace(size, mask, tolerance, labels)
            remaining -= rings.sumOf { it.nodes.size }
            require(remaining >= 0) { "Too many vector nodes" }
            Layer(rgb, mask, frozen(rings), LayerKind.BACKING)
        }
        // Fit color layers first so their chain order matches Separated mode.
        val traced = layers + listOfNotNull(backing)
        progress.onStage(Stage.FITTING, 0.0)
        val geometry = if (reference) traced else fitLayers(traced, size, labels, settings.effectiveFitError,
            EdgeSamples(source, labels, layers.map { it.rgb }, separation.background))
        val rounded = if (reference || settings.cornerRadius == null) geometry else roundCorners(geometry, settings.cornerRadius, size)
        val ordered = when (settings.layerMode) {
            LayerMode.SEPARATED -> rounded
            LayerMode.STACKED -> rounded.filter { it.isBacking } + rounded.filter { !it.isBacking }
            LayerMode.OUTLINE -> rounded.filter { it.isBacking }
        }
        val snapshot = Snapshot(image.metadata, settings, separation.background, frozen(ordered))
        return Conversion(snapshot, split - start, System.nanoTime() - split)
    }

    private fun convertRegion(image: Raster, region: PixelRect, settings: Settings, progress: ProgressListener): Conversion {
        val part = convert(image.cropped(region), settings.copy(region = null), progress)
        val size = image.metadata.size
        val layers = part.original.layers.map { layer ->
            Layer(layer.rgb, Mask(layer.mask.bits.placed(region, size)), frozen(layer.rings.map { it.shifted(region.x, region.y) }),
                layer.kind, layer.id, layer.name)
        }
        return part.copy(original = Snapshot(image.metadata, settings, part.original.backgroundRgb, frozen(layers)))
    }

    private fun roundCorners(layers: List<Layer>, radius: Double, size: RasterSize): List<Layer> {
        val state = EditState(layers.map { EditableLayer(it.id, it.id, it.kind, it.name, it.rgb, visible = true, locked = false, rings = it.rings) })
        val shapes = state.layers.flatMapTo(LinkedHashSet()) { DocumentCommands.shapesIn(it) }
        val result = PathTools.run(state, shapes, PathTool.Round(radius), size).state
        return layers.mapIndexed { i, layer -> layer.withRings(frozen(result.layers[i].rings)) }
    }
}

internal fun Raster.cropped(region: PixelRect): Raster {
    val size = metadata.size
    require(region.fits(size)) { "The region lies outside the image" }
    return Raster(Metadata(RasterSize(region.width, region.height), metadata.mime), IntArray(region.width * region.height) { i ->
        this[(region.y + i / region.width) * size.width + region.x + i % region.width]
    })
}

/** Moves a mask of [region] to its position in an image of [size]. */
internal fun java.util.BitSet.placed(region: PixelRect, size: RasterSize): java.util.BitSet {
    val out = java.util.BitSet(size.pixelCount.toInt())
    var i = nextSetBit(0)
    while (i >= 0) {
        out.set((region.y + i / region.width) * size.width + region.x + i % region.width)
        i = nextSetBit(i + 1)
    }
    return out
}

private fun Ring.shifted(dx: Int, dy: Int): Ring {
    val by = Vec(dx.toDouble(), dy.toDouble())
    fun move(p: Vec) = (p + by).rounded()
    return Ring(nodes.map { Point(it.x + dx, it.y + dy) }, parent, hole,
        segments.map { Segment(move(it.a), move(it.b), it.c1?.let(::move), it.c2?.let(::move)) })
}

// Composite partial and full transparency over an opaque color on a copy.
private fun Raster.flattened(rgb: Int): Raster {
    val n = metadata.size.pixelCount.toInt()
    return Raster(metadata, IntArray(n) { i ->
        val p = this[i]
        val a = p ushr 24
        fun mix(shift: Int) = ((p shr shift and 255) * a + (rgb shr shift and 255) * (255 - a) + 127) / 255
        (0xff shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    })
}

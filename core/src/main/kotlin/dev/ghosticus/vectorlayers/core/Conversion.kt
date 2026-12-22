package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.model.RasterSize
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
    val fitError: Double? = null
) : Serializable {
    init {
        require(manualRgb in 0..0xffffff && alphaThreshold in 1..255)
        require(backgroundTolerance in 0.0..100.0 && colorTolerance in 0.0..100.0)
        require(maxColors in 1..64 && minPixels in 1..1_000_000 && simplify in 0.0..0.5)
        require(backingRgb == null || backingRgb in 0..0xffffff)
        require(fitError == null || fitError in MIN_FIT..MAX_FIT)
    }

    val effectiveFitError get() = if (preset == Preset.REFERENCE) 0.0 else fitError ?: preset.fitError

    companion object {
        const val MIN_FIT = 0.3
        const val MAX_FIT = 2.0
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
        val ordered = when (settings.layerMode) {
            LayerMode.SEPARATED -> geometry
            LayerMode.STACKED -> geometry.filter { it.isBacking } + geometry.filter { !it.isBacking }
            LayerMode.OUTLINE -> geometry.filter { it.isBacking }
        }
        val snapshot = Snapshot(image.metadata, settings, separation.background, frozen(ordered))
        return Conversion(snapshot, split - start, System.nanoTime() - split)
    }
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

package dev.ghosticus.vectorlayers.core

import dev.ghosticus.vectorlayers.core.model.RasterSize
import java.io.Serializable
import java.util.Collections

data class Metadata(val size: RasterSize, val mime: String = "image/raw") : Serializable {
    init {
        require(size.pixelCount <= 4_194_304 && maxOf(size.width, size.height) <= 16384) {
            "Image exceeds the 4 MiPixel or 16384 pixel side limit"
        }
    }
}

class Raster(val metadata: Metadata, pixels: IntArray) {
    init { require(metadata.size.pixelCount == pixels.size.toLong()) }
    private val data = pixels.copyOf()
    operator fun get(index: Int) = data[index]
}

fun interface RasterDecoder { fun decode(bytes: ByteArray): Raster }

enum class Background { AUTO, MANUAL, PRESERVE }

enum class Preset(val fitError: Double) {
    CLEAN(1.12), BALANCED(0.92), DETAILED(0.73), REFERENCE(0.0);

    fun settings() = when (this) {
        CLEAN -> Settings(preset = this, colorTolerance = 5.6)
        DETAILED -> Settings(preset = this, colorTolerance = 5.3, maxColors = 40)
        else -> Settings(preset = this)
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
    val preset: Preset = Preset.REFERENCE
) : Serializable {
    init {
        require(manualRgb in 0..0xffffff && alphaThreshold in 1..255)
        require(backgroundTolerance in 0.0..100.0 && colorTolerance in 0.0..100.0)
        require(maxColors in 1..64 && minPixels >= 1 && simplify in 0.0..0.5)
    }
}

internal fun <T> frozen(values: Collection<T>): List<T> =
    Collections.unmodifiableList(ArrayList(values))

class Mask internal constructor(private val bits: java.util.BitSet) : Serializable {
    operator fun get(index: Int) = bits[index]
    val pixels get() = bits.cardinality()
    fun editableCopy() = bits.clone() as java.util.BitSet
}

data class Point(val x: Int, val y: Int) : Serializable

// Last node connects to first. Parent is an index within the same layer.
class Ring internal constructor(
    val nodes: List<Point>, val parent: Int?, val hole: Boolean,
    val segments: List<Segment> = emptyList()
) : Serializable {
    val anchorCount get() = segments.size.takeIf { it > 0 } ?: nodes.size
}

class Layer internal constructor(val rgb: Int, val mask: Mask, val rings: List<Ring>) : Serializable {
    val hex = rgb.toString(16).padStart(6, '0')
    val id = "ink_$hex"
    val name = "Color #$hex"
    val components get() = rings.count { !it.hole }
}

class Snapshot internal constructor(
    val metadata: Metadata, val settings: Settings, val backgroundRgb: Int?, val layers: List<Layer>
) : Serializable

data class Conversion(val original: Snapshot, val segmentationNs: Long, val tracingNs: Long)

data class Separation(val background: Int?, val masks: Map<Int, Mask>)
fun interface Segmenter { fun separate(image: Raster, settings: Settings): Separation }
fun interface Tracer { fun trace(size: RasterSize, mask: Mask, tolerance: Double, labels: ByteArray): List<Ring> }

class Converter(private val segmenter: Segmenter = Palette, private val tracer: Tracer = GridTracer) {
    fun convert(image: Raster, settings: Settings = Settings()): Conversion {
        val start = System.nanoTime()
        val separation = segmenter.separate(image, settings)
        val split = System.nanoTime()
        var remaining = 500_000
        val labels = ByteArray(image.metadata.size.pixelCount.toInt())
        separation.masks.values.forEachIndexed { index, mask ->
            for (i in labels.indices) if (mask[i]) labels[i] = (index + 1).toByte()
        }
        val reference = settings.preset == Preset.REFERENCE
        val layers = separation.masks.map { (rgb, mask) ->
            val rings = tracer.trace(image.metadata.size, mask, if (reference) settings.simplify else 0.0, labels)
            remaining -= rings.sumOf { it.nodes.size }
            require(remaining >= 0) { "Too many vector nodes" }
            Layer(rgb, mask, frozen(rings))
        }
        val geometry = if (reference) layers else fitLayers(layers, image.metadata.size, labels, settings.preset.fitError)
        val snapshot = Snapshot(image.metadata, settings, separation.background, frozen(geometry))
        return Conversion(snapshot, split - start, System.nanoTime() - split)
    }
}


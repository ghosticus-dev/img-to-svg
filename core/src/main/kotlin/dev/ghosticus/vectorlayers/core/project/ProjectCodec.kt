package dev.ghosticus.vectorlayers.core.project

import dev.ghosticus.vectorlayers.core.Background
import dev.ghosticus.vectorlayers.core.Layer
import dev.ghosticus.vectorlayers.core.LayerKind
import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.Mask
import dev.ghosticus.vectorlayers.core.Metadata
import dev.ghosticus.vectorlayers.core.PixelRect
import dev.ghosticus.vectorlayers.core.Point
import dev.ghosticus.vectorlayers.core.Preset
import dev.ghosticus.vectorlayers.core.Ring
import dev.ghosticus.vectorlayers.core.Segment
import dev.ghosticus.vectorlayers.core.Settings
import dev.ghosticus.vectorlayers.core.Snapshot
import dev.ghosticus.vectorlayers.core.Vec
import dev.ghosticus.vectorlayers.core.model.RasterSize
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.BitSet
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Thrown when a project file is unreadable, invalid or from an unsupported version. */
class ProjectFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

// Versioned on-disk documents. They are plain data checked field by field on
// load; nothing here instantiates classes named by the file.
@Serializable
internal class ProjectDoc(
    val format: String,
    val schemaVersion: Int,
    val id: String,
    val name: String,
    val createdAt: Long,
    val modifiedAt: Long,
    val revision: Long,
    val source: SourceDoc,
    val layers: List<LayerDoc>,
    val export: ExportDoc
)

@Serializable
internal class OriginalDoc(
    val format: String,
    val schemaVersion: Int,
    val projectId: String,
    val createdAt: Long,
    val sourceSha256: String,
    val width: Int,
    val height: Int,
    val mime: String,
    val settings: SettingsDoc,
    val backgroundColor: String? = null,
    val layers: List<LayerDoc>
)

@Serializable
internal class SourceDoc(
    val fileName: String,
    val displayName: String,
    val mime: String,
    val width: Int,
    val height: Int,
    val byteSize: Long,
    val sha256: String,
    val hasTransparency: Boolean
)

@Serializable
internal class SettingsDoc(
    val preset: String,
    val layerMode: String,
    val background: String,
    val manualColor: String,
    val backgroundTolerance: Double,
    val alphaThreshold: Int,
    val maxColors: Int,
    val colorTolerance: Double,
    val minPixels: Int,
    val simplify: Double,
    val backingColor: String? = null,
    val fitError: Double? = null,
    /** x, y, width, height. Optional since Phase IV; earlier versions ignore it. */
    val region: List<Int>? = null,
    val cornerRadius: Double? = null
)

@Serializable
internal class ExportDoc(
    val format: String,
    val scope: String,
    val unit: String,
    val width: Double? = null,
    val flatnessPx: Double,
    val singlePass: Boolean
)

@Serializable
internal class LayerDoc(
    val id: String,
    val kind: String,
    val color: String,
    val name: String? = null,
    val sourceId: String? = null,
    val visible: Boolean = true,
    val locked: Boolean = false,
    val mask: MaskDoc? = null,
    val rings: List<RingDoc>
)

@Serializable
internal class MaskDoc(val encoding: String, val pixels: Int, val data: String)

/** Nodes are flattened x,y pairs. Path starts with [x,y]; then [x,y] for a line or [c1x,c1y,c2x,c2y,x,y] for a cubic. */
@Serializable
internal class RingDoc(
    val hole: Boolean,
    val parent: Int? = null,
    val nodes: List<Int>,
    val path: List<List<Double>> = emptyList()
)

internal object ProjectCodec {
    private const val MASK_ENCODING = "bitset-deflate-base64"
    private const val MAX_NODES = 600_000
    const val MAX_LAYERS = 80
    private const val MAX_RINGS = 6_000
    private val uuid = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private val sha = Regex("^[0-9a-f]{64}$")
    private val layerId = Regex("^[A-Za-z0-9_.-]{1,64}$")
    private val allowedMimes = setOf("image/png", "image/jpeg", "image/webp")

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun isProjectId(id: String) = uuid.matches(id)

    // ---- Encoding ----

    fun encodeProject(p: Project): ByteArray = json.encodeToString(ProjectDoc.serializer(), ProjectDoc(
        Project.FORMAT, Project.SCHEMA_VERSION, p.id, p.name, p.createdAt, p.modifiedAt, p.revision,
        p.source.toDoc(), p.state.layers.map { it.toDoc() }, p.export.toDoc()
    )).toByteArray(Charsets.UTF_8)

    fun encodeOriginal(projectId: String, createdAt: Long, source: SourceImage, s: Snapshot): ByteArray =
        json.encodeToString(OriginalDoc.serializer(), OriginalDoc(
            Project.ORIGINAL_FORMAT, Project.SCHEMA_VERSION, projectId, createdAt, source.sha256,
            s.metadata.size.width, s.metadata.size.height, s.metadata.mime, s.settings.toDoc(),
            s.backgroundRgb?.let(::color), s.layers.map { it.toDoc() }
        )).toByteArray(Charsets.UTF_8)

    private fun SourceImage.toDoc() = SourceDoc(fileName, displayName, mime, width, height, byteSize, sha256, hasTransparency)
    private fun ExportPrefs.toDoc() = ExportDoc(format.name, scope.name, unit.name, width, flatnessPx, singlePass)
    private fun Settings.toDoc() = SettingsDoc(preset.name, layerMode.name, background.name, color(manualRgb),
        backgroundTolerance, alphaThreshold, maxColors, colorTolerance, minPixels, simplify, backingRgb?.let(::color), fitError,
        region?.let { listOf(it.x, it.y, it.width, it.height) }, cornerRadius)

    private fun EditableLayer.toDoc() = LayerDoc(id, kind.name, color(rgb), name, sourceId, visible, locked, null, rings.map { it.toDoc() })
    private fun Layer.toDoc() = LayerDoc(id, kind.name, color(rgb), name, null, true, false, mask.toDoc(), rings.map { it.toDoc() })

    private fun Mask.toDoc(): MaskDoc {
        val raw = editableCopy().toByteArray()
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        try {
            deflater.setInput(raw)
            deflater.finish()
            val out = ByteArrayOutputStream(raw.size / 4 + 64)
            val buffer = ByteArray(16384)
            while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
            return MaskDoc(MASK_ENCODING, pixels, Base64.getEncoder().encodeToString(out.toByteArray()))
        } finally { deflater.end() }
    }

    private fun Ring.toDoc() = RingDoc(hole, parent, nodes.flatMap { listOf(it.x, it.y) },
        if (segments.isEmpty()) emptyList() else buildList {
            add(listOf(segments.first().a.x, segments.first().a.y))
            for (s in segments) add(if (s.c1 == null) listOf(s.b.x, s.b.y)
                else listOf(s.c1.x, s.c1.y, s.c2!!.x, s.c2.y, s.b.x, s.b.y))
        })

    fun color(rgb: Int) = "#" + rgb.toString(16).padStart(6, '0')

    // ---- Decoding with validation ----

    private fun fail(message: String): Nothing = throw ProjectFormatException(message)
    private fun ensure(condition: Boolean, message: () -> String) { if (!condition) fail(message()) }

    private inline fun <T> parse(bytes: ByteArray, what: String, block: (String) -> T): T = try {
        block(String(bytes, Charsets.UTF_8))
    } catch (e: SerializationException) {
        throw ProjectFormatException("$what is not a valid project document", e)
    } catch (e: IllegalArgumentException) {
        throw ProjectFormatException("$what is not a valid project document", e)
    }

    private fun checkVersion(format: String, expected: String, version: Int) {
        ensure(format == expected) { "Not an Img-to-SVG project file" }
        ensure(version >= 1) { "Invalid schema version $version" }
        ensure(version <= Project.SCHEMA_VERSION) {
            "Project uses schema version $version; this app reads up to ${Project.SCHEMA_VERSION}. Update the app to open it."
        }
    }

    fun decodeOriginal(bytes: ByteArray, projectId: String): Snapshot {
        val doc = parse(bytes, "Original conversion") { json.decodeFromString(OriginalDoc.serializer(), it) }
        checkVersion(doc.format, Project.ORIGINAL_FORMAT, doc.schemaVersion)
        ensure(doc.projectId == projectId) { "Original conversion belongs to a different project" }
        ensure(sha.matches(doc.sourceSha256)) { "Invalid source checksum" }
        ensure(doc.mime in allowedMimes || doc.mime == "image/raw") { "Unsupported source type" }
        val metadata = try { Metadata(RasterSize(doc.width, doc.height), doc.mime) } catch (e: IllegalArgumentException) {
            fail("Invalid image size ${doc.width}×${doc.height}")
        }
        val settings = doc.settings.toSettings()
        val background = doc.backgroundColor?.let(::parseColor)
        val layers = decodeLayers(doc.layers, metadata.size, withMasks = true).map { it.second!! }
        return Snapshot.of(metadata, settings, background, layers)
    }

    fun decodeProject(bytes: ByteArray, original: Snapshot?): Project {
        val doc = parse(bytes, "Project") { json.decodeFromString(ProjectDoc.serializer(), it) }
        checkVersion(doc.format, Project.FORMAT, doc.schemaVersion)
        ensure(isProjectId(doc.id)) { "Invalid project id" }
        val name = try { Project.cleanName(doc.name) } catch (e: IllegalArgumentException) { fail("Invalid project name") }
        ensure(doc.createdAt > 0 && doc.modifiedAt >= doc.createdAt && doc.revision >= 0) { "Invalid timestamps" }
        val source = doc.source.toSource()
        val size = RasterSize(source.width, source.height)
        val layers = decodeLayers(doc.layers, size, withMasks = false).map { it.first }
        ensure(layers.count { it.isBacking } <= 1) { "More than one base silhouette" }
        val backingIndex = layers.indexOfFirst { it.isBacking }
        ensure(backingIndex <= 0) { "The base silhouette must be the bottom layer" }
        val snapshot = original ?: placeholder(source)
        if (original != null) {
            ensure(original.metadata.size == size) { "Project and original conversion sizes differ" }
            val known = original.layers.map { it.id }.toSet()
            layers.forEach { l -> ensure(l.sourceId == null || l.sourceId in known) { "Layer ${l.id} refers to a missing original layer" } }
        }
        val export = try {
            ExportPrefs(enumValue(doc.export.format), enumValue(doc.export.scope), enumValue(doc.export.unit),
                doc.export.width, doc.export.flatnessPx, doc.export.singlePass)
        } catch (e: IllegalArgumentException) { fail("Invalid export settings: ${e.message}") }
        return Project(doc.id, name, doc.createdAt, doc.modifiedAt, doc.revision, source, snapshot, EditState(layers), export)
    }

    /** Lightweight read for library listings; the original conversion is not loaded. */
    fun decodeSummary(bytes: ByteArray) = decodeProject(bytes, null)

    private fun placeholder(source: SourceImage) = Snapshot.of(
        Metadata(RasterSize(source.width, source.height), source.mime), Settings(), null, emptyList())

    private fun SourceDoc.toSource(): SourceImage {
        ensure(fileName in setOf("source.png", "source.jpg", "source.webp")) { "Invalid source file name" }
        ensure(mime in allowedMimes) { "Unsupported source type $mime" }
        ensure(sha.matches(sha256)) { "Invalid source checksum" }
        ensure(byteSize in 1..MAX_SOURCE_BYTES) { "Invalid source size" }
        try { Metadata(RasterSize(width, height), mime) } catch (e: IllegalArgumentException) { fail("Invalid image size") }
        ensure(displayName.length <= 255 && displayName.none { it.isISOControl() }) { "Invalid source name" }
        return SourceImage(fileName, SourceImage.cleanDisplayName(displayName), mime, width, height, byteSize, sha256, hasTransparency)
    }

    private fun SettingsDoc.toSettings(): Settings = try {
        Settings(
            background = enumValue<Background>(background),
            manualRgb = parseColor(manualColor),
            backgroundTolerance = backgroundTolerance,
            alphaThreshold = alphaThreshold,
            maxColors = maxColors,
            colorTolerance = colorTolerance,
            minPixels = minPixels,
            simplify = simplify,
            preset = enumValue<Preset>(preset),
            layerMode = enumValue<LayerMode>(layerMode),
            backingRgb = backingColor?.let(::parseColor),
            fitError = fitError,
            region = region?.let { (x, y, w, h) -> PixelRect(x, y, w, h) },
            cornerRadius = cornerRadius
        )
    } catch (e: IllegalArgumentException) { fail("Invalid conversion settings") }
    catch (e: IndexOutOfBoundsException) { fail("Invalid conversion settings") }

    private inline fun <reified E : Enum<E>> enumValue(name: String): E =
        enumValues<E>().firstOrNull { it.name == name } ?: fail("Unknown ${E::class.simpleName} value “$name”")

    private fun parseColor(text: String): Int {
        ensure(text.length == 7 && text[0] == '#' && text.drop(1).all { it in "0123456789abcdefABCDEF" }) { "Invalid color $text" }
        return text.drop(1).toInt(16)
    }

    private fun decodeLayers(docs: List<LayerDoc>, size: RasterSize, withMasks: Boolean): List<Pair<EditableLayer, Layer?>> {
        ensure(docs.size <= MAX_LAYERS) { "Too many layers" }
        ensure(docs.map { it.id }.toSet().size == docs.size) { "Duplicate layer ids" }
        var nodes = 0
        return docs.map { doc ->
            ensure(layerId.matches(doc.id)) { "Invalid layer id" }
            val kind = enumValue<LayerKind>(doc.kind)
            val rgb = parseColor(doc.color)
            val name = try { Project.cleanName(doc.name ?: doc.id) } catch (e: IllegalArgumentException) { fail("Invalid layer name") }
            ensure(doc.sourceId == null || layerId.matches(doc.sourceId)) { "Invalid source layer id" }
            ensure(doc.rings.size <= MAX_RINGS) { "Too many contours in layer ${doc.id}" }
            val rings = doc.rings.mapIndexed { index, ring ->
                nodes += ring.nodes.size / 2
                ensure(nodes <= MAX_NODES) { "Too many vector nodes" }
                decodeRing(ring, index, doc.rings.size, size)
            }
            val editable = EditableLayer(doc.id, doc.sourceId, kind, name, rgb, doc.visible, doc.locked, rings)
            val layer = if (!withMasks) null else {
                val maskDoc = doc.mask ?: fail("Original layer ${doc.id} has no mask")
                Layer(rgb, decodeMask(maskDoc, size), rings, kind, doc.id, name)
            }
            editable to layer
        }
    }

    private fun decodeRing(doc: RingDoc, index: Int, count: Int, size: RasterSize): Ring {
        val w = size.width
        val h = size.height
        ensure(doc.nodes.size >= 6 && doc.nodes.size % 2 == 0) { "Contour has too few nodes" }
        val points = doc.nodes.chunked(2) { (x, y) ->
            ensure(x in 0..w && y in 0..h) { "Contour node outside the image" }
            Point(x, y)
        }
        doc.parent?.let { ensure(it in 0 until count && it != index) { "Invalid contour parent" } }
        ensure(!doc.hole || doc.parent != null) { "Hole without an enclosing contour" }
        val segments = if (doc.path.isEmpty()) emptyList() else {
            ensure(doc.path.size >= 4) { "Curve path is too short" }
            val margin = maxOf(w, h).toDouble()
            fun vec(x: Double, y: Double): Vec {
                ensure(x.isFinite() && y.isFinite() && x in -margin..w + margin && y in -margin..h + margin) { "Curve point out of range" }
                return Vec(x, y)
            }
            val start = doc.path.first().let { ensure(it.size == 2) { "Invalid path start" }; vec(it[0], it[1]) }
            var at = start
            doc.path.drop(1).map { op ->
                val segment = when (op.size) {
                    2 -> vec(op[0], op[1]).let { b -> ensure(b != at) { "Zero-length segment" }; Segment(at, b) }
                    6 -> { val b = vec(op[4], op[5]); ensure(b != at) { "Zero-length segment" }
                        Segment(at, b, vec(op[0], op[1]), vec(op[2], op[3])) }
                    else -> fail("Invalid path command")
                }
                at = segment.b
                segment
            }.also { ensure(at == start) { "Curve path is not closed" } }
        }
        return Ring(points, doc.parent, doc.hole, segments)
    }

    private fun decodeMask(doc: MaskDoc, size: RasterSize): Mask {
        ensure(doc.encoding == MASK_ENCODING) { "Unsupported mask encoding" }
        val n = size.pixelCount.toInt()
        val compressed = try { Base64.getDecoder().decode(doc.data) } catch (e: IllegalArgumentException) { fail("Invalid mask data") }
        val limit = (n + 7) / 8
        val inflater = Inflater()
        val raw = try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16384)
            while (!inflater.finished()) {
                val read = inflater.inflate(buffer)
                if (read == 0 && (inflater.needsInput() || inflater.needsDictionary())) fail("Truncated mask data")
                out.write(buffer, 0, read)
                ensure(out.size() <= limit) { "Mask larger than the image" }
            }
            out.toByteArray()
        } catch (e: java.util.zip.DataFormatException) { fail("Corrupt mask data") } finally { inflater.end() }
        val bits = BitSet.valueOf(raw)
        ensure(bits.length() <= n) { "Mask larger than the image" }
        ensure(bits.cardinality() == doc.pixels) { "Mask pixel count mismatch" }
        return Mask.of(bits)
    }

    const val MAX_SOURCE_BYTES = 32L * 1024 * 1024
}

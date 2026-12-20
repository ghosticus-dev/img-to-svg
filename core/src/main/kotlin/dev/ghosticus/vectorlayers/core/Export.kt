package dev.ghosticus.vectorlayers.core

import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW

data class ExportOptions(
    val ids: Set<String>? = null,
    val widthMm: Double? = null,
    val flatnessPx: Double = 0.1,
    val singlePass: Boolean = false
) {
    init { require(flatnessPx in 0.001..1.0) }
    init { require(widthMm == null || (widthMm.isFinite() && widthMm > 0)) }
}

interface VectorWriter {
    val extension: String
    fun render(snapshot: Snapshot, options: ExportOptions = ExportOptions()): String

    fun writeNew(path: Path, snapshot: Snapshot, options: ExportOptions = ExportOptions()) {
        require(path.fileName.toString().endsWith(".$extension", ignoreCase = true))
        val output = render(snapshot, options)
        Files.newBufferedWriter(path, Charsets.UTF_8, CREATE_NEW).use { it.write(output) }
    }
}

private fun Snapshot.selected(options: ExportOptions): List<Layer> {
    val ids = options.ids
    val result = layers.filter { ids == null || it.id in ids }
    require(result.isNotEmpty() && (ids == null || result.size == ids.size)) { "Empty or unknown selection" }
    for (layer in result) {
        require(layer.rings.isNotEmpty())
        layer.rings.forEach { ring ->
            require(ring.nodes.size >= 3 && ring.nodes.all {
                it.x in 0..metadata.size.width && it.y in 0..metadata.size.height
            }) { "Invalid contour" }
        }
    }
    return result
}

private fun number(value: Double) = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
private fun xml(s: String) = s.replace("&","&amp;").replace("<","&lt;")
    .replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;")

object Svg : VectorWriter {
    override val extension = "svg"
    override fun render(snapshot: Snapshot, options: ExportOptions) = buildString {
        val (w,h) = snapshot.metadata.size
        append("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $w $h"""")
        options.widthMm?.let {
            val height = it / w * h
            require(height.isFinite() && height > 0)
            append(""" width="${number(it)}mm" height="${number(height)}mm"""")
        }
        appendLine(">")
        for (layer in snapshot.selected(options)) {
            appendLine("""  <g id="${xml(layer.id)}" fill="#${layer.hex}"><title>${xml(layer.name)}</title>""")
            append("""    <path fill-rule="evenodd" d="""")
            for (ring in layer.rings) {
                if (ring.segments.isEmpty()) ring.nodes.forEachIndexed { i, p ->
                    append(if (i == 0) 'M' else 'L').append(p.x).append(' ').append(p.y)
                }
                else {
                    fun point(p: Vec) = "${number(p.x)} ${number(p.y)}"
                    append('M').append(point(ring.segments.first().a))
                    for (s in ring.segments) {
                        if (s.c1 != null) append("C${point(s.c1)} ${point(s.c2!!)} ${point(s.b)}")
                        else if (s !== ring.segments.last()) append("L${point(s.b)}")
                    }
                }
                append('Z')
            }
            appendLine("\"/></g>")
        }
        appendLine("</svg>")
    }
}

object Dxf : VectorWriter {
    override val extension = "dxf"
    override fun render(snapshot: Snapshot, options: ExportOptions) = buildString {
        val layers = snapshot.selected(options)
        val (w,h) = snapshot.metadata.size
        val scale = options.widthMm?.div(w) ?: 1.0
        require(scale > 0 && (scale*h).isFinite())
        fun pair(code: Int, value: Any) {
            append(code).append("\r\n").append(value).append("\r\n")
        }
        var counter = 16
        fun handle() = pair(5, (counter++).toString(16).uppercase())
        fun section(name: String) {
            pair(0,"SECTION")
            pair(2,name)
        }
        section("HEADER")
        pair(9,"\$ACADVER")
        pair(1,"AC1018")
        pair(9,"\$INSUNITS")
        pair(70,if (options.widthMm == null) 0 else 4)
        pair(0,"ENDSEC")
        section("TABLES")
        pair(0,"TABLE")
        pair(2,"LAYER")
        handle()
        pair(100,"AcDbSymbolTable")
        pair(70,layers.size+1)
        fun layerRecord(name: String, rgb: Int) {
            pair(0,"LAYER")
            handle()
            pair(330,"10")
            pair(100,"AcDbSymbolTableRecord")
            pair(100,"AcDbLayerTableRecord")
            pair(2,name)
            pair(70,0)
            pair(62,7)
            pair(420,rgb)
            pair(6,"CONTINUOUS")
        }
        layerRecord("0",0xffffff)
        for (layer in layers) layerRecord(layer.id,layer.rgb)
        pair(0,"ENDTAB")
        pair(0,"ENDSEC")
        section("ENTITIES")
        fun emit(layer: Layer, vertices: List<Vec>, closed: Boolean) {
            require(vertices.size >= if (closed) 3 else 2)
            pair(0,"LWPOLYLINE")
            handle()
            pair(100,"AcDbEntity")
            pair(8,layer.id)
            pair(100,"AcDbPolyline")
            pair(90,vertices.size)
            pair(70,if (closed) 1 else 0)
            for (p in vertices) {
                pair(10,number(p.x*scale))
                pair(20,number((kotlin.math.round((h-p.y)*1e5)/1e5)*scale))
            }
        }
        val deduplicate = options.singlePass && layers.size > 1
        require(!deduplicate || snapshot.settings.preset != Preset.REFERENCE) {
            "Single-pass toolpaths require fitted shared boundaries"
        }
        val paths = snapshot.cadPaths(options.flatnessPx)
        val seen = hashSetOf<Pair<Vec,Vec>>()
        for (layer in layers) for (ring in layer.rings) {
            val points = paths.getValue(ring)
            if (!deduplicate) {
                emit(layer,points,true)
                continue
            }
            val fresh = points.indices.map { i ->
                val a = points[i]
                val b = points[(i+1)%points.size]
                seen.add(if (a.y < b.y || (a.y == b.y && a.x < b.x)) a to b else b to a)
            }
            val gap = fresh.indexOf(false)
            if (gap == -1) emit(layer,points,true)
            else {
                val run = mutableListOf<Vec>()
                for (step in 1..points.size) {
                    val i = (gap+step)%points.size
                    if (fresh[i]) {
                        if (run.isEmpty()) run.add(points[i])
                        run.add(points[(i+1)%points.size])
                    } else if (run.isNotEmpty()) {
                        emit(layer,run,false)
                        run.clear()
                    }
                }
            }
        }
        pair(0,"ENDSEC")
        pair(0,"EOF")
    }
}

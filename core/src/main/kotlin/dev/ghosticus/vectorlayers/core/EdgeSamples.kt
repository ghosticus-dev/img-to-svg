package dev.ghosticus.vectorlayers.core

import kotlin.math.*

// Each crack separates two pixel centers. Estimate their joint coverage
// surplus on the positive axis. Pure colors give exactly zero displacement.
internal class EdgeSamples(
    private val source: Raster, private val labels: ByteArray,
    private val colors: List<Int>, private val background: Int?
) {
    private val size = source.metadata.size

    fun shift(a: Vec, b: Vec): Vec {
        val vertical = a.x == b.x
        val x = min(a.x,b.x).toInt()
        val y = min(a.y,b.y).toInt()
        if (x >= size.width || y >= size.height || (if (vertical) x else y) == 0) return Vec(0.0,0.0)
        val j = y*size.width+x
        val i = j - if (vertical) 1 else size.width
        val left = labels[i].toInt()
        val right = labels[j].toInt()
        val p = source[i]
        val q = source[j]
        val offset = if ((left == 0 && p ushr 24 < 255) || (right == 0 && q ushr 24 < 255)) {
            val surplus = ((p ushr 24)+(q ushr 24)-255)/255.0
            if (left == 0) -surplus else surplus
        } else {
            val u = colors.getOrNull(left-1) ?: background ?: return Vec(0.0,0.0)
            val v = colors.getOrNull(right-1) ?: background ?: return Vec(0.0,0.0)
            val length = rgbDistance(u,v)
            if (length < 3600) return Vec(0.0,0.0)
            fun fraction(pixel: Int): Double {
                val rgb = pixel and 0xffffff
                val d = rgbDistance(rgb,u)
                val t = ((d+length-rgbDistance(rgb,v))/(2.0*length)).coerceIn(0.0,1.0)
                return if (d-t*t*length <= 1200) t else Double.NaN
            }
            1-fraction(p)-fraction(q)
        }
        if (!offset.isFinite() || abs(offset) > .58) return Vec(0.0,0.0)
        return if (vertical) Vec(offset,0.0) else Vec(0.0,offset)
    }
}

// Centered algebraic circle fit (Kåsa). Reject backtracking, shallow bends,
// nonuniform radii and incomplete loops. Emit ordinary editable cubics.
internal fun circularFit(points: List<Vec>, closed: Boolean, error: Double): List<Segment>? {
    if (points.size < 17) return null
    val mean = points.reduce(Vec::plus)*(1.0/points.size)
    var xx = 0.0
    var xy = 0.0
    var yy = 0.0
    var xr = 0.0
    var yr = 0.0
    for (point in points) {
        val p = point-mean
        xx += p.x*p.x
        xy += p.x*p.y
        yy += p.y*p.y
        xr += p.x*p.dot(p)
        yr += p.y*p.dot(p)
    }
    val det = 2*(xx*yy-xy*xy)
    if (det < 1e-6) return null
    val center = mean+Vec((xr*yy-yr*xy)/det,(yr*xx-xr*xy)/det)
    val radius = points.sumOf { (it-center).length() }/points.size
    if (radius < 3.5) return null
    var sweep = 0.0
    var previous = points.first()-center
    var squared = 0.0
    for (point in points) {
        val v = point-center
        val delta = v.length()-radius
        if (abs(delta) > min(error,.72)) return null
        squared += delta*delta
        val turn = atan2(previous.cross(v),previous.dot(v))
        if (turn*sweep < -1e-6) return null
        sweep += turn
        previous = v
    }
    if (squared > points.size*.085 || abs(sweep) < .55) return null
    if (closed && abs(abs(sweep)-2*PI) > .001) return null
    // A quarter-circle cubic deviates by about 0.000273 radii.
    val maxAngle = if (radius*.00028 > error*.25) PI/4 else PI/2
    val count = ceil(abs(sweep)/maxAngle-1e-8).toInt().coerceAtLeast(1)
    val step = sweep/count
    val start = points.first()-center
    val angle = atan2(start.y,start.x)
    val handle = 4.0/3*tan(step/4)*radius
    fun tangent(p: Vec): Vec {
        val v = (p-center).unit()
        return Vec(-v.y,v.x)*handle
    }
    fun anchor(i: Int): Vec {
        if (!closed && i == 0) return points.first()
        if (!closed && i == count) return points.last()
        val t = angle+step*(i%count)
        return (center+Vec(cos(t),sin(t))*radius).rounded()
    }
    return List(count) {
        val a = anchor(it)
        val b = anchor(it+1)
        Segment(a,b,(a+tangent(a)).rounded(),(b-tangent(b)).rounded())
    }
}

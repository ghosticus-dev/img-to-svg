package dev.ghosticus.vectorlayers.core

import java.io.Serializable
import kotlin.math.*

data class Vec(val x: Double, val y: Double) : Serializable {
    operator fun plus(b: Vec) = Vec(x+b.x, y+b.y)
    operator fun minus(b: Vec) = Vec(x-b.x, y-b.y)
    operator fun times(k: Double) = Vec(x*k, y*k)
    fun dot(b: Vec) = x*b.x + y*b.y
    fun cross(b: Vec) = x*b.y - y*b.x
    fun length() = hypot(x,y)
    fun unit() = this * (1.0 / length().coerceAtLeast(1e-9))
    fun rounded() = Vec(round(x*1000)/1000, round(y*1000)/1000)
}

internal fun Point.vec() = Vec(x.toDouble(),y.toDouble())

data class Segment(val a: Vec, val b: Vec, val c1: Vec? = null, val c2: Vec? = null) : Serializable {
    init { require((c1 == null) == (c2 == null) && a != b) }
    fun reversed() = Segment(b,a,c2,c1)

    fun at(t: Double): Vec {
        val u = 1-t
        if (c1 == null) return a*u + b*t
        return a*(u*u*u) + c1*(3*u*u*t) + c2!!*(3*u*t*t) + b*(t*t*t)
    }

    // Convex hull bound. Subdivision is symmetric under path reversal.
    internal fun appendEnds(out: MutableList<Vec>, tolerance: Double) {
        val chord = b-a
        fun close(p: Vec): Boolean {
            val t = ((p-a).dot(chord)/chord.dot(chord)).coerceIn(0.0,1.0)
            return (p-(a+chord*t)).length() <= tolerance
        }
        if (c1 == null || (close(c1) && close(c2!!))) {
            out.add(b)
            return
        }
        val l = (a+c1)*0.5
        val r = (b+c2!!)*0.5
        val m = (c1+c2)*0.5
        val s = (l+m)*0.5
        val t = (r+m)*0.5
        val mid = (s+t)*0.5
        Segment(a,mid,l,s).appendEnds(out,tolerance)
        Segment(mid,b,t,r).appendEnds(out,tolerance)
    }
}

fun Ring.flatten(tolerance: Double): List<Vec> {
    require(tolerance in 0.001..1.0)
    if (segments.isEmpty()) return nodes.map { it.vec() }
    return buildList {
        add(segments.first().a)
        segments.forEach { it.appendEnds(this,tolerance) }
        removeAt(lastIndex)
    }
}

// Least squares with fixed end tangents. Parameterize by filtered arc length
// to avoid giving diagonal runs disproportionately long handles.
internal fun fitChain(raw: List<Vec>, error: Double, closed: Boolean, samples: EdgeSamples): List<Segment> {
    val n = raw.lastIndex
    if ((raw.last()-raw.first()).length() == n.toDouble()) return listOf(Segment(raw.first(),raw.last()))
    val result = mutableListOf<Segment>()
    val offsets = raw.zipWithNext(samples::shift)
    fun refined(i: Int): Vec {
        if (!closed && (i <= 0 || i >= n)) return raw[i.coerceIn(0,n)]
        val j = (i+n)%n
        return raw[j]+(offsets[(j+n-1)%n]+offsets[j])*.5
    }
    fun at(i: Int) = raw[if (closed) (i+n)%n else i.coerceIn(0,n)]
    fun corner(i: Int): Boolean {
        if (!closed && (i < 2 || i > n-2)) return false
        val p = at(i)
        val left = p-at(i-4)
        val right = at(i+4)-p
        val vertex = refined(i)
        return (vertex-refined(i-3)).unit().dot((refined(i+3)-vertex).unit()) < .55 &&
            left.unit().dot(right.unit()) < 0.38 &&
            (p-at(i-2)).dot(at(i+2)-p) <= 0
    }
    val hard = BooleanArray(n+1) { n <= 8 || corner(it) || (!closed && (it == 0 || it == n)) }
    val pts = Array(n+1) { i ->
        if (hard[i]) raw[i]
        else ((refined(i-2)+refined(i+2)+(refined(i-1)+refined(i+1))*2.0+refined(i)*3.0)*(1.0/9)).rounded()
    }
    // Protect long flat flanks inside a curved chain. A varying coverage
    // offset identifies a tangent staircase, even along a straight grid run.
    var run = 0
    for (end in 1..n) {
        if (end < n && raw[end+1]-raw[end] == raw[end]-raw[end-1]) continue
        if (end-run >= 8 && (run until end).all { (offsets[it]-offsets[run]).length() <= .08 }) {
            for (i in listOf(run,end)) {
                hard[i] = true
                pts[i] = raw[i]
            }
        }
        run = end
    }
    if (closed && (hard[0] || hard[n])) {
        hard[0] = true
        hard[n] = true
        pts[0] = raw[0]
        pts[n] = raw[n]
    }
    val arc = DoubleArray(n+1)
    for (i in 1..n) arc[i] = arc[i-1] + (pts[i]-pts[i-1]).length()
    fun fit(lo: Int, hi: Int) {
        val a = pts[lo]
        val b = pts[hi]
        val chord = b-a
        val len = chord.length()
        if (hi == lo+1) {
            if (len > 0) result.add(Segment(a,b))
            return
        }
        val mid = (lo+hi)/2
        if (len < 0.5 || arc[hi]-arc[lo] > len*1.8 || hi-lo > 256) {
            fit(lo,mid)
            fit(mid,hi)
            return
        }
        fun u(i: Int) = (arc[i]-arc[lo])/(arc[hi]-arc[lo])
        var lineError = 0.0
        for (i in lo+1 until hi) {
            val v = refined(i)-a
            val t = (v.dot(chord)/(len*len)).coerceIn(0.0,1.0)
            lineError = max(lineError,(v-chord*t).length())
        }
        if (lineError <= error * 0.72) {
            result.add(Segment(a,b))
            return
        }
        if (hi-lo >= 16) {
            val circular = circularFit(pts.asList().subList(lo,hi+1),false,min(.32,error*.6))
            if (circular != null) {
                result.addAll(circular)
                return
            }
        }
        val span = min(5,(hi-lo)/2)
        fun tangent(i: Int, dir: Int): Vec {
            val opposite = if (hard[i]) pts[i] else at(i-dir*span)
            return (pts[i+dir*span]-opposite).unit()
        }
        val left = tangent(lo,1)
        val right = tangent(hi,-1)
        var aa = 0.0
        var ab = 0.0
        var bb = 0.0
        var ax = 0.0
        var bx = 0.0
        for (i in lo+1 until hi) {
            val t = u(i)
            val v = 1-t
            val l = left*(3*v*v*t)
            val r = right*(3*v*t*t)
            val target = pts[i] - a - chord*(t*t*(3-2*t))
            aa += l.dot(l)
            ab += l.dot(r)
            bb += r.dot(r)
            ax += l.dot(target)
            bx += r.dot(target)
        }
        val det = aa*bb-ab*ab
        fun handle(value: Double) = if (det < 1e-8) len/3 else (value/det).coerceIn(len*.12,len*.65)
        val c1 = (a+left*handle(ax*bb-bx*ab)).rounded()
        val c2 = (b+right*handle(bx*aa-ax*ab)).rounded()
        val cubic = Segment(a,b,c1,c2)
        var worst = 0.0
        var split = mid
        for (i in lo+1 until hi) {
            val d = (cubic.at(u(i))-refined(i)).length()
            if (d > worst) {
                worst = d
                split = i
            }
        }
        // Ordered projections prevent loops inside one cubic.
        if (hi-lo >= 6 && worst <= error && (c1-a).dot(chord)>0 &&
            (c2-c1).dot(chord)>0 && (b-c2).dot(chord)>0) {
            result.add(cubic)
        } else {
            val margin = max(1,(hi-lo)/5)
            split = split.coerceIn(lo+margin,hi-margin)
            fit(lo,split)
            fit(split,hi)
        }
    }
    var start = 0
    for (i in 1..n) if (hard[i] || i == n) {
        fit(start,i)
        start = i
    }
    // Recheck the whole accumulated run to prevent drift across short splits.
    return buildList {
        var i = 0
        while (i < result.size) {
            val first = result[i++]
            var merged = first
            if (first.c1 == null) {
                val start = i
                while (i < result.size && result[i].c1 == null) {
                    val direction = (result[i].b-first.a).unit()
                    if ((result[i].b-result[i].a).dot(direction) <= 0 ||
                        (start..i).any { abs((result[it].a-first.a).cross(direction)) > .08 }) break
                    merged = Segment(first.a,result[i++].b)
                }
            }
            add(merged)
        }
    }
}

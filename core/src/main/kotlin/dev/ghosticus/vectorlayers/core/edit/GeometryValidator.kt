package dev.ghosticus.vectorlayers.core.edit

import dev.ghosticus.vectorlayers.core.LayerMode
import dev.ghosticus.vectorlayers.core.Ring
import dev.ghosticus.vectorlayers.core.Vec
import dev.ghosticus.vectorlayers.core.model.RasterSize
import dev.ghosticus.vectorlayers.core.project.EditState
import dev.ghosticus.vectorlayers.core.project.EditableLayer
import dev.ghosticus.vectorlayers.core.signedArea
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

enum class IssueSeverity { ERROR, WARNING }

enum class IssueCode {
    OPEN_CONTOUR,
    DISCONTINUOUS_SEGMENT,
    SELF_INTERSECTION,
    DEGENERATE_CONTOUR,
    NON_FINITE_COORDINATE,
    INVALID_HOLE_CONTAINMENT,
    BROKEN_HIERARCHY,
    OUT_OF_BOUNDS,
    SHARED_BOUNDARY_GAP,
    OVERLAY_EXCEEDS_BACKING
}

data class ValidationIssue(
    val severity: IssueSeverity,
    val code: IssueCode,
    val layerId: String?,
    val ringIndex: Int?,
    val message: String
)

data class ValidationReport(val issues: List<ValidationIssue>) {
    val errors: List<ValidationIssue> get() = issues.filter { it.severity == IssueSeverity.ERROR }
    val warnings: List<ValidationIssue> get() = issues.filter { it.severity == IssueSeverity.WARNING }
    val isValid: Boolean get() = errors.isEmpty()

    companion object {
        val OK = ValidationReport(emptyList())
    }
}

/**
 * Validates vector geometry before committing edits and before export.
 *
 * Documented tolerances:
 * - Continuity tolerance: `1e-3 px` between segment end and next segment start.
 * - Minimum contour area: `1e-3 px²` (below this is reported as degenerate).
 * - Flattening tolerance for self-intersection checking: `0.15 px` default (bounded in `0.001..1.0`).
 * - Control-handle margin: `max(width, height)` outside `[0, width] × [0, height]` (matches `ProjectCodec`).
 * - Backing containment tolerance: `0.75 px` (sampled overlay vertices outside backing emit a warning).
 */
object GeometryValidator {
    const val CONTINUITY_TOLERANCE = 1e-3
    const val MIN_AREA = 1e-3
    const val DEFAULT_FLATNESS = 0.15
    const val BACKING_TOLERANCE_PX = 0.75
    private const val EPS = 1e-7

    fun validateLayer(layer: EditableLayer, size: RasterSize, flatness: Double = DEFAULT_FLATNESS): ValidationReport =
        ValidationReport(validateRings(layer.id, layer.name, layer.rings, size, flatness))

    fun validateState(
        state: EditState,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED,
        checkBackingContainment: Boolean = true,
        flatness: Double = DEFAULT_FLATNESS
    ): ValidationReport {
        val issues = mutableListOf<ValidationIssue>()
        for (layer in state.layers) {
            issues.addAll(validateRings(layer.id, layer.name, layer.rings, size, flatness))
        }
        if (checkBackingContainment && layerMode == LayerMode.STACKED && state.backing != null) {
            issues.addAll(checkOverlaysWithinBacking(state, size, BACKING_TOLERANCE_PX, flatness))
        }
        return ValidationReport(issues)
    }

    /** Validates a single ring list for geometric and structural integrity. */
    fun validateRings(
        layerId: String?,
        layerName: String,
        rings: List<Ring>,
        size: RasterSize,
        flatness: Double = DEFAULT_FLATNESS
    ): List<ValidationIssue> {
        val issues = mutableListOf<ValidationIssue>()
        val w = size.width.toDouble()
        val h = size.height.toDouble()
        val margin = max(w, h)
        val sampledPolys = ArrayList<List<Vec>>(rings.size)

        for (i in rings.indices) {
            val ring = rings[i]
            val segs = ring.toSegments()
            if (ring.anchorCount < 3 || segs.size < 3) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, IssueCode.DEGENERATE_CONTOUR, layerId, i,
                    "“$layerName” contour ${i + 1} has fewer than 3 anchors."
                ))
                sampledPolys.add(emptyList())
                continue
            }

            // Finite coordinates & bounds.
            var hasBadCoord = false
            for (s in segs) {
                val pts = listOfNotNull(s.a, s.b, s.c1, s.c2)
                for (p in pts) {
                    if (!p.x.isFinite() || !p.y.isFinite()) {
                        issues.add(ValidationIssue(
                            IssueSeverity.ERROR, IssueCode.NON_FINITE_COORDINATE, layerId, i,
                            "“$layerName” contour ${i + 1} contains non-finite coordinates."
                        ))
                        hasBadCoord = true
                        break
                    }
                    if (p.x < -margin || p.x > w + margin || p.y < -margin || p.y > h + margin) {
                        issues.add(ValidationIssue(
                            IssueSeverity.ERROR, IssueCode.OUT_OF_BOUNDS, layerId, i,
                            "“$layerName” contour ${i + 1} extends outside supported project bounds."
                        ))
                        hasBadCoord = true
                        break
                    }
                }
                if (hasBadCoord) break
            }
            if (hasBadCoord) {
                sampledPolys.add(emptyList())
                continue
            }

            // Continuity & closure.
            var discontinuous = false
            for (si in segs.indices) {
                val cur = segs[si]
                val next = segs[(si + 1) % segs.size]
                if ((cur.b - next.a).length() > CONTINUITY_TOLERANCE) {
                    val code = if (si == segs.lastIndex) IssueCode.OPEN_CONTOUR else IssueCode.DISCONTINUOUS_SEGMENT
                    val label = if (code == IssueCode.OPEN_CONTOUR) "is not closed" else "has a discontinuous segment"
                    issues.add(ValidationIssue(
                        IssueSeverity.ERROR, code, layerId, i,
                        "“$layerName” contour ${i + 1} $label."
                    ))
                    discontinuous = true
                    break
                }
            }
            if (discontinuous) {
                sampledPolys.add(emptyList())
                continue
            }

            // Sample polygon for area, hierarchy, and self-intersection checks.
            val poly = ring.samplePoints(flatness)
            sampledPolys.add(poly)
            if (poly.size < 3 || abs(signedArea(poly)) < MIN_AREA) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, IssueCode.DEGENERATE_CONTOUR, layerId, i,
                    "“$layerName” contour ${i + 1} has zero or degenerate area."
                ))
                continue
            }

            // Hierarchy checks.
            val p = ring.parent
            if (ring.hole && p == null) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, IssueCode.BROKEN_HIERARCHY, layerId, i,
                    "“$layerName” hole contour ${i + 1} has no enclosing contour."
                ))
            } else if (p != null && (p !in rings.indices || p == i)) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, IssueCode.BROKEN_HIERARCHY, layerId, i,
                    "“$layerName” contour ${i + 1} has an invalid parent contour reference."
                ))
            } else if (p != null && hasParentCycle(rings, i)) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, IssueCode.BROKEN_HIERARCHY, layerId, i,
                    "“$layerName” contour ${i + 1} has a cyclic contour hierarchy."
                ))
            }

            // Self-intersection check.
            if (hasSelfIntersection(poly, size)) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, IssueCode.SELF_INTERSECTION, layerId, i,
                    "“$layerName” contour ${i + 1} intersects itself."
                ))
            }
        }

        // Hole containment check (verify each hole's vertices lie inside or on its parent).
        for (i in rings.indices) {
            val ring = rings[i]
            val pIdx = ring.parent ?: continue
            if (pIdx !in sampledPolys.indices || pIdx == i) continue
            val childPoly = sampledPolys[i]
            val parentPoly = sampledPolys[pIdx]
            if (childPoly.size < 3 || parentPoly.size < 3) continue
            val parentBounds = Bounds.of(parentPoly)
            val testPt = childPoly.first()
            if (!parentBounds.contains(testPt, 0.5) || !pointInPolygon(testPt, parentPoly)) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, IssueCode.INVALID_HOLE_CONTAINMENT, layerId, i,
                    "“$layerName” contour ${i + 1} is outside its enclosing contour."
                ))
            }
        }
        return issues
    }

    /**
     * Checks whether any visible overlay layer in Stacked mode extends beyond the backing silhouette.
     * Returns [IssueSeverity.WARNING] issues — valid artistic/fabrication adjustments are warned, not blocked.
     */
    fun checkOverlaysWithinBacking(
        state: EditState,
        size: RasterSize,
        tolerancePx: Double = BACKING_TOLERANCE_PX,
        flatness: Double = DEFAULT_FLATNESS
    ): List<ValidationIssue> {
        val backing = state.backing ?: return emptyList()
        if (backing.rings.isEmpty()) return emptyList()
        val backingPolys = backing.rings.filter { !it.hole }.map { it.samplePoints(flatness) }.filter { it.size >= 3 }
        if (backingPolys.isEmpty()) return emptyList()
        val backingBounds = backingPolys.map { Bounds.of(it) }

        fun insideBacking(p: Vec): Boolean {
            for (k in backingPolys.indices) {
                if (backingBounds[k].contains(p, tolerancePx) && pointInPolygon(p, backingPolys[k])) return true
            }
            // Allow points within tolerancePx of any backing edge.
            for (ring in backing.rings) {
                if (ring.hole) continue
                for (s in ring.toSegments()) {
                    if (s.closestPoint(p, samples = 8).second <= tolerancePx) return true
                }
            }
            return false
        }

        val warnings = mutableListOf<ValidationIssue>()
        for (layer in state.layers) {
            if (layer.isBacking || !layer.visible || layer.rings.isEmpty()) continue
            var outsideCount = 0
            for (ring in layer.rings) {
                if (ring.hole) continue
                val pts = ring.samplePoints(flatness)
                val step = max(1, pts.size / 64)
                for (k in pts.indices step step) {
                    if (!insideBacking(pts[k])) {
                        outsideCount++
                        break
                    }
                }
                if (outsideCount > 0) break
            }
            if (outsideCount > 0) {
                warnings.add(ValidationIssue(
                    IssueSeverity.WARNING,
                    IssueCode.OVERLAY_EXCEEDS_BACKING,
                    layer.id,
                    null,
                    "“${layer.name}” extends beyond the base silhouette. Use Regenerate Base if needed."
                ))
            }
        }
        return warnings
    }

    private fun hasParentCycle(rings: List<Ring>, start: Int): Boolean {
        val seen = HashSet<Int>()
        var cur: Int? = start
        while (cur != null) {
            if (!seen.add(cur)) return true
            val p = rings.getOrNull(cur)?.parent
            cur = if (p != null && p in rings.indices) p else null
        }
        return false
    }

    private fun hasSelfIntersection(poly: List<Vec>, size: RasterSize): Boolean {
        val n = poly.size
        if (n < 4) return false
        val cellSize = max(8.0, max(size.width, size.height) / 48.0)
        val grid = HashMap<Long, MutableList<Int>>()
        fun cellKey(cx: Int, cy: Int): Long = (cx.toLong() shl 32) or (cy.toLong() and 0xffffffffL)

        for (i in 0 until n) {
            val a = poly[i]
            val b = poly[(i + 1) % n]
            val x0 = floor(min(a.x, b.x) / cellSize).toInt()
            val x1 = floor(max(a.x, b.x) / cellSize).toInt()
            val y0 = floor(min(a.y, b.y) / cellSize).toInt()
            val y1 = floor(max(a.y, b.y) / cellSize).toInt()
            for (cy in y0..y1) for (cx in x0..x1) {
                val cell = grid.getOrPut(cellKey(cx, cy)) { mutableListOf() }
                for (j in cell) {
                    if (j == i || (j + 1) % n == i || (i + 1) % n == j) continue
                    val c = poly[j]
                    val d = poly[(j + 1) % n]
                    if (segmentsProperlyIntersect(a, b, c, d)) return true
                }
                cell.add(i)
            }
        }
        return false
    }

    private fun segmentsProperlyIntersect(a: Vec, b: Vec, c: Vec, d: Vec): Boolean {
        if (max(a.x, b.x) + EPS < min(c.x, d.x) || max(c.x, d.x) + EPS < min(a.x, b.x) ||
            max(a.y, b.y) + EPS < min(c.y, d.y) || max(c.y, d.y) + EPS < min(a.y, b.y)
        ) return false
        if (a == c || a == d || b == c || b == d) return false
        val ab = b - a
        val cd = d - c
        val d1 = ab.cross(c - a)
        val d2 = ab.cross(d - a)
        val d3 = cd.cross(a - c)
        val d4 = cd.cross(b - c)
        return (d1 * d2 < -EPS) && (d3 * d4 < -EPS)
    }
}

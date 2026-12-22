package dev.ghosticus.vectorlayers.core.edit

import dev.ghosticus.vectorlayers.core.LayerKind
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
    SELF_TOUCHING,
    CONTOUR_INTERSECTION,
    DEGENERATE_CONTOUR,
    NON_FINITE_COORDINATE,
    INVALID_HOLE_CONTAINMENT,
    BROKEN_HIERARCHY,
    INVALID_BACKING,
    OUT_OF_BOUNDS,
    SHARED_BOUNDARY_GAP,
    OVERLAY_EXCEEDS_BACKING
}

data class ValidationIssue(
    val severity: IssueSeverity,
    val code: IssueCode,
    val layerId: String?,
    val ringIndex: Int?,
    val message: String,
    /** Where the problem is, when it has one place. */
    val location: Vec? = null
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
 * Documented numerical tolerances:
 * - Segment continuity / closure: `1e-3 px`
 * - Zero-length segment threshold: `1e-6 px`
 * - Minimum contour area: `1e-3 px²`
 * - Self-intersection / contour-intersection flattening: `0.15 px` default (bounded in `0.001..1.0`)
 * - Self-touching / collinear overlap epsilon: `1e-4 px`
 * - Hole containment boundary tolerance: `0.05 px` (checked on every sampled vertex and edge midpoint)
 * - Control-handle bounds margin: `max(width, height)` outside `[0, width] × [0, height]`
 * - Shared-boundary correspondence tolerance: `0.05 px`
 * - Backing containment warning tolerance: `0.75 px`
 */
object GeometryValidator {
    const val CONTINUITY_TOLERANCE = 1e-3
    const val MIN_SEGMENT_LENGTH = 1e-6
    const val MIN_AREA = 1e-3
    const val DEFAULT_FLATNESS = 0.15
    const val TOUCH_TOLERANCE = 1e-4
    const val CONTAINMENT_TOLERANCE = 0.05
    const val SHARED_BOUNDARY_TOLERANCE = 0.05
    const val BACKING_TOLERANCE_PX = 0.75
    private const val EPS = 1e-7

    fun validateLayer(layer: EditableLayer, size: RasterSize, flatness: Double = DEFAULT_FLATNESS): ValidationReport =
        ValidationReport(validateRings(layer.id, layer.name, layer.rings, size, flatness, isBacking = layer.kind == LayerKind.BACKING))

    fun validateState(
        state: EditState,
        size: RasterSize,
        layerMode: LayerMode = LayerMode.STACKED,
        checkBackingContainment: Boolean = true,
        flatness: Double = DEFAULT_FLATNESS
    ): ValidationReport {
        val issues = mutableListOf<ValidationIssue>()
        for (layer in state.layers) {
            issues.addAll(validateRings(layer.id, layer.name, layer.rings, size, flatness, isBacking = layer.isBacking))
        }
        if (checkBackingContainment && layerMode == LayerMode.STACKED && state.backing != null) {
            issues.addAll(checkOverlaysWithinBacking(state, size, BACKING_TOLERANCE_PX, flatness))
        }
        return ValidationReport(issues)
    }

    /**
     * Validates a single ring list for geometric, topological, and (when [isBacking] is true)
     * exterior-only backing integrity.
     */
    fun validateRings(
        layerId: String?,
        layerName: String,
        rings: List<Ring>,
        size: RasterSize,
        flatness: Double = DEFAULT_FLATNESS,
        isBacking: Boolean = false
    ): List<ValidationIssue> {
        val issues = mutableListOf<ValidationIssue>()
        val w = size.width.toDouble()
        val h = size.height.toDouble()
        val margin = max(w, h)
        val sampledPolys = ArrayList<List<Vec>>(rings.size)
        val polyBounds = ArrayList<Bounds>(rings.size)
        val polyAreas = DoubleArray(rings.size)
        val ringValid = BooleanArray(rings.size)

        for (i in rings.indices) {
            val ring = rings[i]
            val segs = ring.toSegments()
            if (ring.anchorCount < 3 || segs.size < 3) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, IssueCode.DEGENERATE_CONTOUR, layerId, i,
                    "“$layerName” contour ${i + 1} has fewer than 3 anchors."
                ))
                sampledPolys.add(emptyList())
                polyBounds.add(Bounds(0.0, 0.0, 0.0, 0.0))
                continue
            }

            // Backing layers must remain strictly exterior-only (no holes, no nested contours).
            if (isBacking && (ring.hole || ring.parent != null)) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, IssueCode.INVALID_BACKING, layerId, i,
                    "Base silhouette “$layerName” must stay exterior-only without holes or nested contours."
                ))
            }

            // Finite coordinates, non-zero segment lengths, and project bounds.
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
                if ((s.b - s.a).length() < MIN_SEGMENT_LENGTH) {
                    issues.add(ValidationIssue(
                        IssueSeverity.ERROR, IssueCode.DEGENERATE_CONTOUR, layerId, i,
                        "“$layerName” contour ${i + 1} contains a zero-length segment."
                    ))
                    hasBadCoord = true
                    break
                }
            }
            if (hasBadCoord) {
                sampledPolys.add(emptyList())
                polyBounds.add(Bounds(0.0, 0.0, 0.0, 0.0))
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
                polyBounds.add(Bounds(0.0, 0.0, 0.0, 0.0))
                continue
            }

            // Sample polygon for area, hierarchy, and intersection checks.
            val poly = deduplicateConsecutive(ring.samplePoints(flatness))
            sampledPolys.add(poly)
            polyBounds.add(Bounds.of(poly))
            val area = if (poly.size < 3) 0.0 else abs(signedArea(poly))
            polyAreas[i] = area
            if (poly.size < 3 || area < MIN_AREA) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, IssueCode.DEGENERATE_CONTOUR, layerId, i,
                    "“$layerName” contour ${i + 1} has zero or degenerate area."
                ))
                continue
            }

            // Hierarchy structural checks.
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
            } else if (p != null && rings[p].hole == ring.hole) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, IssueCode.BROKEN_HIERARCHY, layerId, i,
                    "“$layerName” contour ${i + 1} has an invalid nested parent role."
                ))
            }

            // Single-ring self-intersection and self-touching / overlapping segment check.
            val selfDefect = checkRingSelfIntersections(poly, size)
            if (selfDefect != null) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR,
                    selfDefect.first,
                    layerId,
                    i,
                    if (selfDefect.first == IssueCode.SELF_TOUCHING)
                        "“$layerName” contour ${i + 1} touches or overlaps itself."
                    else
                        "“$layerName” contour ${i + 1} intersects itself.",
                    selfDefect.second
                ))
            } else {
                ringValid[i] = true
            }
        }

        // Cross-contour intersection and overlap checks within the same layer.
        issues.addAll(checkIntraLayerIntersections(layerId, layerName, rings, sampledPolys, polyBounds, ringValid, size, isBacking))

        // Full hole & nested contour containment checks (every sampled vertex and edge midpoint).
        for (i in rings.indices) {
            val ring = rings[i]
            val pIdx = ring.parent ?: continue
            if (pIdx !in sampledPolys.indices || pIdx == i) continue
            val childPoly = sampledPolys[i]
            val parentPoly = sampledPolys[pIdx]
            if (childPoly.size < 3 || parentPoly.size < 3) continue
            if (polyAreas[pIdx] <= polyAreas[i] + MIN_AREA) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, IssueCode.INVALID_HOLE_CONTAINMENT, layerId, i,
                    "“$layerName” contour ${i + 1} is not smaller than its enclosing contour."
                ))
                continue
            }
            val outside = pointOutside(childPoly, parentPoly, polyBounds[pIdx], CONTAINMENT_TOLERANCE)
            if (outside != null) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, IssueCode.INVALID_HOLE_CONTAINMENT, layerId, i,
                    "“$layerName” contour ${i + 1} extends outside its enclosing contour.", outside
                ))
            }
        }

        // Independent shapes may cover each other: they fill as one, and DXF keeps every outline. The base may not.
        if (!isBacking) for (pair in containedShapes(rings, sampledPolys, polyBounds, polyAreas, ringValid)) {
            if (issues.any { it.code == IssueCode.CONTOUR_INTERSECTION && it.ringIndex == pair.second }) continue
            issues.add(ValidationIssue(IssueSeverity.WARNING, IssueCode.CONTOUR_INTERSECTION, layerId, pair.second,
                "“$layerName” contours ${pair.first + 1} and ${pair.second + 1} overlap."))
        }

        // Sibling overlap check: holes of one shape, and base components, must not contain each other.
        for (i in rings.indices) {
            if (!ringValid[i] || !rings[i].hole && !isBacking) continue
            val ri = rings[i]
            val pi = sampledPolys[i]
            for (j in i + 1 until rings.size) {
                if (!ringValid[j]) continue
                val rj = rings[j]
                if (ri.parent != rj.parent) continue
                if (!polyBounds[i].intersects(polyBounds[j])) continue
                val pj = sampledPolys[j]
                val overlap = pointStrictlyInside(pi.first(), pj, TOUCH_TOLERANCE) ||
                    pointStrictlyInside(pj.first(), pi, TOUCH_TOLERANCE)
                if (overlap) {
                    val code = if (isBacking) IssueCode.INVALID_BACKING else IssueCode.CONTOUR_INTERSECTION
                    val msg = if (isBacking)
                        "Base silhouette “$layerName” contains overlapping exterior components."
                    else
                        "“$layerName” contours ${i + 1} and ${j + 1} overlap."
                    issues.add(ValidationIssue(IssueSeverity.ERROR, code, layerId, j, msg))
                }
            }
        }

        return issues
    }

    /** Whether two independent shapes of one layer cover a common area. Shared edges do not count. */
    fun hasOverlappingShapes(rings: List<Ring>, size: RasterSize, flatness: Double = DEFAULT_FLATNESS): Boolean {
        if (rings.count { !it.hole } < 2) return false
        val polys = rings.map { deduplicateConsecutive(it.samplePoints(flatness)) }
        val bounds = polys.map { Bounds.of(it) }
        val valid = BooleanArray(rings.size) { polys[it].size >= 3 }
        if (checkIntraLayerIntersections(null, "", rings, polys, bounds, valid, size, false)
                .any { it.severity == IssueSeverity.WARNING }) return true
        val areas = DoubleArray(rings.size) { if (valid[it]) abs(signedArea(polys[it])) else 0.0 }
        return containedShapes(rings, polys, bounds, areas, valid).any()
    }

    /** Pairs of exteriors where one lies on the filled area of the other, or both are the same shape. */
    private fun containedShapes(
        rings: List<Ring>, polys: List<List<Vec>>, bounds: List<Bounds>, areas: DoubleArray, valid: BooleanArray
    ): Sequence<Pair<Int, Int>> = sequence {
        val exteriors = rings.indices.filter { valid[it] && !rings[it].hole }.sortedBy { bounds[it].minX }
        val holes = rings.indices.filter { valid[it] && rings[it].hole }.groupBy { rings[it].parent }
        fun covers(outer: Int, inner: Int): Boolean {
            if (areas[outer] < areas[inner]) return false
            val poly = polys[inner]
            return (0 until minOf(8, poly.size)).any { k ->
                val p = poly[k * poly.size / minOf(8, poly.size)]
                pointStrictlyInside(p, polys[outer], TOUCH_TOLERANCE) &&
                    holes[outer].orEmpty().none { pointInsideOrOnBoundary(p, polys[it], bounds[it], TOUCH_TOLERANCE) }
            }
        }
        for (a in exteriors.indices) for (b in a + 1 until exteriors.size) {
            val i = minOf(exteriors[a], exteriors[b])
            val j = maxOf(exteriors[a], exteriors[b])
            if (bounds[exteriors[b]].minX > bounds[exteriors[a]].maxX) break
            if (!bounds[i].intersects(bounds[j])) continue
            val same = abs(areas[i] - areas[j]) < MIN_AREA && polys[i].toSet() == polys[j].toSet()
            if (same || covers(i, j) || covers(j, i)) yield(i to j)
        }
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

    /**
     * Detects newly introduced gaps or unintended drift along previously shared boundaries
     * between different color layers in [LayerMode.SEPARATED].
     */
    fun checkSharedBoundaryDrift(
        before: EditState,
        after: EditState,
        editedLayerId: String,
        tolerancePx: Double = SHARED_BOUNDARY_TOLERANCE
    ): List<ValidationIssue> {
        val beforeEdited = before.layer(editedLayerId) ?: return emptyList()
        val afterEdited = after.layer(editedLayerId) ?: return emptyList()
        val beforeAnchors = beforeEdited.rings.flatMap { it.toSegments().map { s -> s.a } }
        val afterAnchors = afterEdited.rings.flatMap { it.toSegments().map { s -> s.a } }
        if (beforeAnchors.isEmpty()) return emptyList()

        val warnings = mutableListOf<ValidationIssue>()
        for (otherBefore in before.layers) {
            if (otherBefore.id == editedLayerId || otherBefore.isBacking) continue
            val otherAfter = after.layer(otherBefore.id) ?: continue
            val otherBeforeAnchors = otherBefore.rings.flatMap { it.toSegments().map { s -> s.a } }
            val otherAfterAnchors = otherAfter.rings.flatMap { it.toSegments().map { s -> s.a } }
            // Find coordinates that were shared before the edit.
            val sharedBefore = otherBeforeAnchors.filter { ob -> beforeAnchors.any { (it - ob).length() <= tolerancePx } }
            if (sharedBefore.isEmpty()) continue
            val brokenCount = sharedBefore.count { sb ->
                val stillInOther = otherAfterAnchors.any { (it - sb).length() <= tolerancePx }
                val stillInEdited = afterAnchors.any { (it - sb).length() <= tolerancePx }
                stillInOther != stillInEdited
            }
            if (brokenCount > 0) {
                warnings.add(ValidationIssue(
                    IssueSeverity.WARNING,
                    IssueCode.SHARED_BOUNDARY_GAP,
                    otherBefore.id,
                    null,
                    "Shared boundary between “${beforeEdited.name}” and “${otherBefore.name}” shifted ($brokenCount anchor${if (brokenCount == 1) "" else "s"})."
                ))
            }
        }
        return warnings
    }

    // ---- Internal geometric predicates ----

    private fun deduplicateConsecutive(pts: List<Vec>): List<Vec> {
        if (pts.size < 2) return pts
        val out = ArrayList<Vec>(pts.size)
        for (p in pts) {
            if (out.isEmpty() || (out.last() - p).length() > MIN_SEGMENT_LENGTH) out.add(p)
        }
        while (out.size > 1 && (out.last() - out.first()).length() <= MIN_SEGMENT_LENGTH) {
            out.removeAt(out.lastIndex)
        }
        return out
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

    /** The first vertex or edge midpoint of [child] outside [parent], or null when it is contained. */
    private fun pointOutside(
        child: List<Vec>,
        parent: List<Vec>,
        parentBounds: Bounds,
        tolerance: Double
    ): Vec? {
        val n = child.size
        for (k in 0 until n) {
            val v = child[k]
            if (!pointInsideOrOnBoundary(v, parent, parentBounds, tolerance)) return v
            val mid = (v + child[(k + 1) % n]) * 0.5
            if (!pointInsideOrOnBoundary(mid, parent, parentBounds, tolerance)) return mid
        }
        return null
    }

    private fun pointInsideOrOnBoundary(p: Vec, poly: List<Vec>, bounds: Bounds, tolerance: Double): Boolean {
        if (!bounds.contains(p, tolerance)) return false
        if (pointInPolygon(p, poly)) return true
        return distanceToPolygonBoundary(p, poly) <= tolerance
    }

    private fun pointStrictlyInside(p: Vec, poly: List<Vec>, tolerance: Double): Boolean {
        if (!pointInPolygon(p, poly)) return false
        return distanceToPolygonBoundary(p, poly) > tolerance
    }

    private fun distanceToPolygonBoundary(p: Vec, poly: List<Vec>): Double {
        var best = Double.POSITIVE_INFINITY
        val n = poly.size
        for (i in 0 until n) {
            val d = pointToSegmentDistance(p, poly[i], poly[(i + 1) % n])
            if (d < best) best = d
        }
        return best
    }

    private fun pointToSegmentDistance(p: Vec, a: Vec, b: Vec): Double {
        val ab = b - a
        val lenSq = ab.dot(ab)
        if (lenSq <= 1e-12) return (p - a).length()
        val t = ((p - a).dot(ab) / lenSq).coerceIn(0.0, 1.0)
        return (p - (a + ab * t)).length()
    }

    /**
     * Checks a single contour for:
     * - Proper self-intersections (`SELF_INTERSECTION`)
     * - Collinear overlapping segments (`SELF_TOUCHING`)
     * - Non-adjacent vertices coinciding or touching a non-adjacent edge (`SELF_TOUCHING`)
     */
    private fun checkRingSelfIntersections(poly: List<Vec>, size: RasterSize): Pair<IssueCode, Vec>? {
        val n = poly.size
        if (n < 4) return null
        val cellSize = max(8.0, max(size.width, size.height) / 48.0)
        val grid = HashMap<Long, MutableList<Int>>()
        fun cellKey(cx: Int, cy: Int): Long = (cx.toLong() shl 32) or (cy.toLong() and 0xffffffffL)

        // Check duplicate / near-coincident non-adjacent vertices.
        val vertexGrid = HashMap<Long, MutableList<Int>>()
        for (i in 0 until n) {
            val p = poly[i]
            val vx = floor(p.x / 2.0).toInt()
            val vy = floor(p.y / 2.0).toInt()
            for (dy in -1..1) for (dx in -1..1) {
                val bucket = vertexGrid[cellKey(vx + dx, vy + dy)] ?: continue
                for (j in bucket) {
                    if (j == i || (j + 1) % n == i || (i + 1) % n == j) continue
                    if ((p - poly[j]).length() <= TOUCH_TOLERANCE) return IssueCode.SELF_TOUCHING to p
                }
            }
            vertexGrid.getOrPut(cellKey(vx, vy)) { mutableListOf() }.add(i)
        }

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
                    if (j == i) continue
                    val c = poly[j]
                    val d = poly[(j + 1) % n]
                    val adjacent = (j + 1) % n == i || (i + 1) % n == j
                    if (adjacent) {
                        if (adjacentSegmentsOverlap(a, b, c, d)) return IssueCode.SELF_TOUCHING to a
                        continue
                    }
                    if (segmentsProperlyIntersect(a, b, c, d)) return IssueCode.SELF_INTERSECTION to a
                    if (segmentsCollinearOverlap(a, b, c, d)) return IssueCode.SELF_TOUCHING to a
                    if (pointToSegmentDistance(a, c, d) <= TOUCH_TOLERANCE ||
                        pointToSegmentDistance(b, c, d) <= TOUCH_TOLERANCE ||
                        pointToSegmentDistance(c, a, b) <= TOUCH_TOLERANCE ||
                        pointToSegmentDistance(d, a, b) <= TOUCH_TOLERANCE
                    ) return IssueCode.SELF_TOUCHING to a
                }
                cell.add(i)
            }
        }
        return null
    }

    private fun checkIntraLayerIntersections(
        layerId: String?,
        layerName: String,
        rings: List<Ring>,
        polys: List<List<Vec>>,
        bounds: List<Bounds>,
        valid: BooleanArray,
        size: RasterSize,
        isBacking: Boolean
    ): List<ValidationIssue> {
        if (rings.size < 2) return emptyList()
        val issues = mutableListOf<ValidationIssue>()
        val cellSize = max(8.0, max(size.width, size.height) / 48.0)
        fun cellKey(cx: Int, cy: Int): Long = (cx.toLong() shl 32) or (cy.toLong() and 0xffffffffL)

        data class EdgeRef(val ringIndex: Int, val a: Vec, val b: Vec)
        val grid = HashMap<Long, MutableList<EdgeRef>>()
        val reportedPairs = HashSet<Long>()

        for (ri in rings.indices) {
            if (!valid[ri]) continue
            val poly = polys[ri]
            val n = poly.size
            for (ei in 0 until n) {
                val a = poly[ei]
                val b = poly[(ei + 1) % n]
                val ref = EdgeRef(ri, a, b)
                val x0 = floor(min(a.x, b.x) / cellSize).toInt()
                val x1 = floor(max(a.x, b.x) / cellSize).toInt()
                val y0 = floor(min(a.y, b.y) / cellSize).toInt()
                val y1 = floor(max(a.y, b.y) / cellSize).toInt()
                for (cy in y0..y1) for (cx in x0..x1) {
                    val cell = grid.getOrPut(cellKey(cx, cy)) { mutableListOf() }
                    for (other in cell) {
                        if (other.ringIndex == ri) continue
                        val lo = min(ri, other.ringIndex)
                        val hi = max(ri, other.ringIndex)
                        val pairKey = (lo.toLong() shl 32) or hi.toLong()
                        if (pairKey in reportedPairs) continue
                        if (!bounds[lo].intersects(bounds[hi], TOUCH_TOLERANCE)) continue
                        val crosses = segmentsProperlyIntersect(a, b, other.a, other.b)
                        // Neighboring regions share edges, so contact between independent shapes is normal.
                        val independent = !isBacking && root(rings, lo) != root(rings, hi)
                        if (crosses || !independent && segmentsCollinearOverlap(a, b, other.a, other.b)) {
                            reportedPairs.add(pairKey)
                            val isHoleCrossingParent = rings[lo].parent == hi || rings[hi].parent == lo
                            val code = when {
                                isBacking -> IssueCode.INVALID_BACKING
                                isHoleCrossingParent && !independent -> IssueCode.INVALID_HOLE_CONTAINMENT
                                else -> IssueCode.CONTOUR_INTERSECTION
                            }
                            val msg = when (code) {
                                IssueCode.INVALID_BACKING -> "Base silhouette “$layerName” has intersecting exterior contours."
                                IssueCode.INVALID_HOLE_CONTAINMENT -> "“$layerName” hole contour crosses its enclosing boundary."
                                else -> "“$layerName” contours ${lo + 1} and ${hi + 1} intersect or overlap."
                            }
                            val severity = if (independent) IssueSeverity.WARNING else IssueSeverity.ERROR
                            issues.add(ValidationIssue(severity, code, layerId, hi, msg, a))
                        }
                    }
                    cell.add(ref)
                }
            }
        }
        return issues
    }

    /** The exterior that ring [i] belongs to: itself, or the parent of a hole. */
    private fun root(rings: List<Ring>, i: Int) = if (rings[i].hole) rings[i].parent ?: i else i

    private fun adjacentSegmentsOverlap(a: Vec, b: Vec, c: Vec, d: Vec): Boolean {
        // Adjacent segments share one endpoint; they overlap if they fold back 180 degrees onto each other.
        val (shared, u, v) = when {
            (b - c).length() <= TOUCH_TOLERANCE -> Triple(b, a - b, d - c)
            (d - a).length() <= TOUCH_TOLERANCE -> Triple(a, b - a, c - d)
            else -> return false
        }
        val lu = u.length()
        val lv = v.length()
        if (lu < MIN_SEGMENT_LENGTH || lv < MIN_SEGMENT_LENGTH) return true
        val cosAngle = u.dot(v) / (lu * lv)
        return cosAngle > 1.0 - 1e-6 && (shared - shared).length() == 0.0
    }

    private fun segmentsCollinearOverlap(a: Vec, b: Vec, c: Vec, d: Vec): Boolean {
        if (max(a.x, b.x) + TOUCH_TOLERANCE < min(c.x, d.x) || max(c.x, d.x) + TOUCH_TOLERANCE < min(a.x, b.x) ||
            max(a.y, b.y) + TOUCH_TOLERANCE < min(c.y, d.y) || max(c.y, d.y) + TOUCH_TOLERANCE < min(a.y, b.y)
        ) return false
        val ab = b - a
        val lenSq = ab.dot(ab)
        if (lenSq <= 1e-12) return false
        val len = kotlin.math.sqrt(lenSq)
        if (abs(ab.cross(c - a)) / len > TOUCH_TOLERANCE || abs(ab.cross(d - a)) / len > TOUCH_TOLERANCE) return false
        val tc = (c - a).dot(ab) / lenSq
        val td = (d - a).dot(ab) / lenSq
        val lo = max(0.0, min(tc, td))
        val hi = min(1.0, max(tc, td))
        return (hi - lo) * len > TOUCH_TOLERANCE
    }

    private fun segmentsProperlyIntersect(a: Vec, b: Vec, c: Vec, d: Vec): Boolean {
        if (max(a.x, b.x) + EPS < min(c.x, d.x) || max(c.x, d.x) + EPS < min(a.x, b.x) ||
            max(a.y, b.y) + EPS < min(c.y, d.y) || max(c.y, d.y) + EPS < min(a.y, b.y)
        ) return false
        if ((a - c).length() <= TOUCH_TOLERANCE || (a - d).length() <= TOUCH_TOLERANCE ||
            (b - c).length() <= TOUCH_TOLERANCE || (b - d).length() <= TOUCH_TOLERANCE
        ) return false
        val ab = b - a
        val cd = d - c
        val d1 = ab.cross(c - a)
        val d2 = ab.cross(d - a)
        val d3 = cd.cross(a - c)
        val d4 = cd.cross(b - c)
        return (d1 * d2 < -EPS) && (d3 * d4 < -EPS)
    }
}

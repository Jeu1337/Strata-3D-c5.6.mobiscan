package app.strata3d.parts

import app.strata3d.model.Mesh
import app.strata3d.render.MeasurePicker
import app.strata3d.render.PickFrame
import app.strata3d.render.Ray
import app.strata3d.render.SectionPlane
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Where [p] is on the screen (x, y in pixels), or null behind the camera. */
internal fun PickFrame.project(p: Vec3): FloatArray? {
    val m = viewProjection
    val w = m[3] * p.x + m[7] * p.y + m[11] * p.z + m[15]
    if (w <= 1e-12) return null
    val x = (m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12]) / w
    val y = (m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13]) / w
    return floatArrayOf(((x + 1) * 0.5 * width).toFloat(), ((1 - y) * 0.5 * height).toFloat())
}

/** Model units covered by one pixel at [p]. */
internal fun PickFrame.unitsPerPixel(p: Vec3): Double {
    val m = viewProjection
    val w = m[3] * p.x + m[7] * p.y + m[11] * p.z + m[15]
    // The vertical row: a lens shift (see OrbitCamera) only adds the view direction to it, across which it has no effect.
    val f = Vec3.of(forward)
    val row = Vec3(m[1].toDouble(), m[5].toDouble(), m[9].toDouble()).let { it - f * (it dot f) }
    return max(w, 1e-12) / max(row.length * height * 0.5, 1e-300)
}

/** Unit vector from [p] towards the camera. */
private fun PickFrame.towardsEye(p: Vec3): Vec3 =
    (if (orthographic) Vec3.of(forward) * -1.0 else Vec3.of(eye) - p).normalizedOrNull() ?: (Vec3.of(forward) * -1.0)

/** Finds the dimension under a tap (pure; unit-tested). */
object FeaturePicker {

    class Hit(val number: Int, /** Centre of the tapped end of a round feature. */ val centre: Vec3?, /** The tap is well inside the circle. */ val inside: Boolean)

    /**
     * [surface] is the distance along [ray] to the model, or null when the ray misses it: a hole is tapped where there
     * is no surface, so each open end is a disc of its own. Of several, the smallest circle around the tap wins (the
     * bore, not the counterbore around it), then the nearest.
     */
    fun pick(
        dimensions: List<PartDimension>, frame: PickFrame, ray: Ray, tapX: Float, tapY: Float, tolerancePx: Float, surface: Double?,
    ): Hit? {
        val origin = Vec3(ray.ox.toDouble(), ray.oy.toDouble(), ray.oz.toDouble())
        val direction = Vec3(ray.dx.toDouble(), ray.dy.toDouble(), ray.dz.toDouble())
        var best: Hit? = null
        var bestRank = doubleArrayOf(Double.POSITIVE_INFINITY, 0.0, 0.0)
        fun offer(hit: Hit, outside: Double, size: Double, distance: Double) {
            val rank = doubleArrayOf(outside, size, distance)
            val order = (0 until 3).firstOrNull { rank[it] != bestRank[it] } ?: return
            if (rank[order] < bestRank[order]) { best = hit; bestRank = rank }
        }
        for (d in dimensions) {
            if (!d.isRound) continue
            for (centre in d.ends) {
                val slope = direction dot d.axis
                // Seen from the side the disc is a line: measure across the line of sight instead.
                val t = if (abs(slope) > 0.15) ((centre - origin) dot d.axis) / slope else (centre - origin) dot direction
                val tolerance = tolerancePx * frame.unitsPerPixel(centre)
                if (t <= 0 || (surface != null && t > surface + 0.3 * d.radius + 0.25 * tolerance)) continue // Behind the model.
                val off = (origin + direction * t - centre).length
                if (off > 1.1 * d.radius + tolerance) continue
                offer(Hit(d.number, centre, off < 0.8 * d.radius), max(0.0, off - d.radius), d.radius, t)
            }
            if (surface != null && d.kind != DimensionKind.CIRCLE) {
                // The wall itself: the side of a shaft, or the inside of a wide hole.
                val q = origin + direction * surface - d.a
                val along = q dot d.axis
                val off = (q - d.axis * along).length
                if (abs(off - d.radius) < 0.15 * d.radius && along > 0 && along < (d.b - d.a).length) {
                    val end = if (along < (d.b - d.a).length / 2) d.a else d.b
                    offer(Hit(d.number, end, false), 0.0, d.radius, surface)
                }
            }
        }
        if (best != null) return best
        var nearest = 1.5f * tolerancePx
        for (d in dimensions) {
            if (d.isRound) continue
            val p = frame.project(d.a) ?: continue
            val q = frame.project(d.b) ?: continue
            val distance = toSegment(tapX, tapY, p, q)
            if (distance < nearest) { nearest = distance; best = Hit(d.number, null, false) }
        }
        return best
    }

    private fun toSegment(x: Float, y: Float, p: FloatArray, q: FloatArray): Float {
        val dx = q[0] - p[0]; val dy = q[1] - p[1]
        val length2 = dx * dx + dy * dy
        val t = if (length2 > 0) (((x - p[0]) * dx + (y - p[1]) * dy) / length2).coerceIn(0f, 1f) else 0f
        val ex = p[0] + t * dx - x; val ey = p[1] + t * dy - y
        return sqrt(ex * ex + ey * ey)
    }
}

/** What to draw on the screen for one dimension: a line (closed for a circle) and where its label goes. */
class PartMarker(val dimension: PartDimension, /** x, y pairs in pixels. */ val line: FloatArray, val closed: Boolean, val labelX: Float, val labelY: Float)

/** Projects the dimensions for drawing on top of the 3D view or a picture of it (pure; unit-tested). */
object PartMarkers {

    private const val RING_POINTS = 48

    fun layout(dimensions: List<PartDimension>, frame: PickFrame): List<PartMarker> = dimensions.mapNotNull { marker(it, frame) }

    private fun marker(d: PartDimension, frame: PickFrame): PartMarker? {
        if (!d.isRound) {
            val p = frame.project(d.a) ?: return null
            val q = frame.project(d.b) ?: return null
            return PartMarker(d, floatArrayOf(p[0], p[1], q[0], q[1]), false, (p[0] + q[0]) / 2, (p[1] + q[1]) / 2)
        }
        val centre = facingEnd(d, frame)
        val (u, v) = d.axis.perpendiculars()
        val line = FloatArray(RING_POINTS * 2)
        var right = Float.NEGATIVE_INFINITY; var top = Float.POSITIVE_INFINITY
        for (i in 0 until RING_POINTS) {
            val angle = 2 * PI * i / RING_POINTS
            val p = frame.project(centre + u * (d.radius * cos(angle)) + v * (d.radius * sin(angle))) ?: return null
            line[i * 2] = p[0]; line[i * 2 + 1] = p[1]
            right = max(right, p[0]); top = min(top, p[1])
        }
        return PartMarker(d, line, true, right, top)
    }

    /** The end of a round feature that is nearer to the camera. */
    private fun facingEnd(d: PartDimension, frame: PickFrame): Vec3 =
        if (d.ends.size == 1 || (d.axis dot frame.towardsEye(d.a)) <= 0) d.a else d.b

    /**
     * Numbers of the dimensions that are behind the model as seen in [frame]. Each needs a ray cast, so this runs off
     * the main thread once the view has come to rest.
     */
    fun hidden(
        mesh: Mesh, dimensions: List<PartDimension>, frame: PickFrame, section: SectionPlane? = null, isCancelled: () -> Boolean = { false },
    ): Set<Int> {
        val lift = 0.01 * mesh.bounds.radius
        val out = HashSet<Int>()
        for (d in dimensions) {
            if (isCancelled()) break
            // Points on the surface are lifted off it a little. The middle of a hole's opening is in the open anyway.
            val probes = if (d.isRound) listOf(facingEnd(d, frame)) else listOf(d.a, d.b)
            val visible = probes.any { p ->
                MeasurePicker.isVisible(mesh, frame, (p + frame.towardsEye(p) * lift).toFloatArray(), section)
            }
            if (!visible) out += d.number
        }
        return out
    }
}

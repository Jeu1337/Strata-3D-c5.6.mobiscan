package app.strata3d.measure

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** A round edge in the card's plane or parallel to it, in mm. [support] is the share of the circle with an edge. */
class RoundEdge(val centre: PlanePoint, val radius: Double, val support: Double)

/** Moves tapped places onto what the photo shows there. */
object PlaceFinder {

    /**
     * The edge near [place] when measuring towards [other], within [reach] pixels. An edge that is much stronger than a
     * closer one wins. Null when there is none.
     */
    fun edge(image: GrayImage, place: Pixel, other: Pixel, reach: Double): Pixel? {
        val d = place - other
        if (d.length < 3) return null
        val out = d * (1 / d.length)
        val best = EdgeScan.along(image, place, out, min(reach, d.length * 0.4), halfWidth = 3)
            .maxByOrNull { abs(it.step) * (1 - 0.6 * abs(it.offset) / reach) } ?: return null
        return place + out * best.offset
    }

    /**
     * The round edge around the tapped [place], [height] mm above the card. With [near] (mm) only circles of about that
     * radius count, otherwise the one with the clearest edge. The search is done in the plane, so a hole that looks
     * oval from the side is found as the circle it is.
     */
    fun round(image: GrayImage, card: FoundCard, place: Pixel, height: Double = 0.0, near: Double? = null, cancelled: () -> Boolean = { false }): RoundEdge? {
        val pose = card.pose
        val middle = pose.toPlane(place, height) ?: return null
        val pixelsPerMm = pixelsPerMm(pose, middle, height) ?: return null
        val largest = near?.let { it * 1.6 + 1 } ?: LARGEST_RADIUS
        val edges = rays(image, pose, middle, height, largest, pixelsPerMm)
        if (edges.size < RAYS / 3) return null
        val tolerance = max(1.5 / pixelsPerMm, 0.1)
        val random = Random(1)
        var best: RoundEdge? = null
        var bestScore = 0.0
        for (attempt in 0 until TRIES) {
            if (attempt % 50 == 0 && cancelled()) return null
            val a = edges[random.nextInt(edges.size)]; val b = edges[random.nextInt(edges.size)]; val c = edges[random.nextInt(edges.size)]
            if (a.ray == b.ray || b.ray == c.ray || a.ray == c.ray) continue
            val (centre, radius) = circle(a.at, b.at, c.at) ?: continue
            if (radius > largest || radius * pixelsPerMm < SMALLEST_PIXELS || centre.distanceTo(middle) > radius * 0.75) continue
            if (near != null && abs(radius - near) > max(near * 0.25, 4 / pixelsPerMm)) continue
            val hit = HashMap<Int, Double>()
            for (e in edges) if (abs(e.at.distanceTo(centre) - radius) <= tolerance) hit.merge(e.ray, e.weight, ::max)
            val score = hit.values.sum()
            if (score > bestScore) { bestScore = score; best = RoundEdge(centre, radius, hit.size.toDouble() / RAYS) }
        }
        return refine(image, pose, best ?: return null, height, pixelsPerMm)?.takeIf { it.support >= SUPPORT }
    }

    private class RayEdge(val ray: Int, val at: PlanePoint, val weight: Double)

    /** Every clear edge on the way out from [middle] in all directions. */
    private fun rays(image: GrayImage, pose: CardPose, middle: PlanePoint, height: Double, largest: Double, pixelsPerMm: Double): List<RayEdge> {
        val out = ArrayList<RayEdge>()
        val from = pose.toPhoto(middle, height) ?: return out
        for (i in 0 until RAYS) {
            val a = 2 * PI * i / RAYS
            var end = pose.toPhoto(PlanePoint(middle.x + largest * cos(a), middle.y + largest * sin(a)), height) ?: continue
            if (!image.contains(end)) end = clipped(image, from, end)
            val d = end - from
            if (d.length < 8) continue
            val mid = from + d * 0.5
            val edges = EdgeScan.along(image, mid, d * (1 / d.length), d.length / 2, halfWidth = 1, weakest = 8.0)
            for (e in edges.sortedByDescending { abs(it.step) }.take(PER_RAY)) {
                val p = pose.toPlane(mid + d * (e.offset / d.length), height) ?: continue
                if (p.distanceTo(middle) * pixelsPerMm < 2) continue
                out += RayEdge(i, p, 0.4 + 0.6 * min(abs(e.step), 60.0) / 60)
            }
        }
        return out
    }

    private fun clipped(image: GrayImage, from: Pixel, to: Pixel): Pixel {
        val d = to - from
        var t = 1.0
        if (d.x > 0) t = min(t, (image.width - 1 - from.x) / d.x) else if (d.x < 0) t = min(t, -from.x / d.x)
        if (d.y > 0) t = min(t, (image.height - 1 - from.y) / d.y) else if (d.y < 0) t = min(t, -from.y / d.y)
        return from + d * max(t, 0.0)
    }

    /** Measures the edge again, now exactly across it all around, and fits the circle to it. */
    private fun refine(image: GrayImage, pose: CardPose, start: RoundEdge, height: Double, pixelsPerMm: Double): RoundEdge? {
        var circle = start
        var reach = 4.0
        repeat(4) {
            val points = ArrayList<PlanePoint>()
            for (i in 0 until FINE_RAYS) {
                val a = 2 * PI * i / FINE_RAYS
                val p = PlanePoint(circle.centre.x + circle.radius * cos(a), circle.centre.y + circle.radius * sin(a))
                val at = pose.toPhoto(p, height) ?: continue
                val out = pose.toPhoto(PlanePoint(p.x + cos(a) / pixelsPerMm, p.y + sin(a) / pixelsPerMm), height) ?: continue
                // A pixel outwards isn't exactly at a right angle to an oval edge, which would shift curved edges inwards.
                val side = pose.toPhoto(PlanePoint(p.x - sin(a) / pixelsPerMm, p.y + cos(a) / pixelsPerMm), height) ?: continue
                val t = side - at
                var n = Pixel(-t.y, t.x) * (1 / t.length)
                if (n.x * (out - at).x + n.y * (out - at).y < 0) n *= -1.0
                if (!image.contains(at)) continue
                val e = EdgeScan.along(image, at, n, reach, halfWidth = 1).maxByOrNull { abs(it.step) * (1 - 0.5 * abs(it.offset) / reach) } ?: continue
                points += pose.toPlane(at + n * e.offset, height) ?: continue
            }
            circle = fit(points) ?: return null
            reach = 3.0
        }
        return circle
    }

    /** A circle through [points] that single wrong places don't pull away. */
    private fun fit(points: List<PlanePoint>): RoundEdge? {
        var used = points
        var centre = PlanePoint(0.0, 0.0); var radius = 0.0
        repeat(4) {
            if (used.size < 12) return null
            val mx = used.sumOf { it.x } / used.size; val my = used.sumOf { it.y } / used.size
            val rows = Array(3) { DoubleArray(4) }
            for (p in used) {
                val x = p.x - mx; val y = p.y - my
                val f = doubleArrayOf(x, y, 1.0)
                for (i in 0..2) { for (k in 0..2) rows[i][k] += f[i] * f[k]; rows[i][3] += f[i] * (x * x + y * y) }
            }
            val s = LinearSolver.solve(rows) ?: return null
            centre = PlanePoint(mx + s[0] / 2, my + s[1] / 2)
            radius = sqrt(max(s[2] + (s[0] * s[0] + s[1] * s[1]) / 4, 0.0))
            val off = points.map { abs(it.distanceTo(centre) - radius) }
            val limit = max(3 * off.sorted()[off.size / 2], 1e-3)
            used = points.filterIndexed { i, _ -> off[i] <= limit }
        }
        return RoundEdge(centre, radius, used.size.toDouble() / FINE_RAYS)
    }

    private fun circle(a: PlanePoint, b: PlanePoint, c: PlanePoint): Pair<PlanePoint, Double>? {
        val bx = b.x - a.x; val by = b.y - a.y; val cx = c.x - a.x; val cy = c.y - a.y
        val d = 2 * (bx * cy - by * cx)
        if (abs(d) < 1e-6) return null
        val b2 = bx * bx + by * by; val c2 = cx * cx + cy * cy
        val x = (cy * b2 - by * c2) / d; val y = (bx * c2 - cx * b2) / d
        return PlanePoint(a.x + x, a.y + y) to hypot(x, y)
    }

    private fun pixelsPerMm(pose: CardPose, p: PlanePoint, height: Double): Double? {
        val a = pose.toPhoto(p, height) ?: return null
        val b = pose.toPhoto(PlanePoint(p.x + 1, p.y), height) ?: return null
        val c = pose.toPhoto(PlanePoint(p.x, p.y + 1), height) ?: return null
        return min((b - a).length, (c - a).length)
    }

    private const val RAYS = 72
    private const val FINE_RAYS = 180
    private const val PER_RAY = 6
    private const val TRIES = 3000
    private const val LARGEST_RADIUS = 60.0
    private const val SMALLEST_PIXELS = 4.0
    private const val SUPPORT = 0.5
}

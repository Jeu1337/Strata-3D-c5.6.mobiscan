package app.strata3d.measure

import app.strata3d.parts.Vec3
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** The lens of the photo: focal length and the middle of the picture, in pixels. */
data class PhotoLens(val focal: Double, val cx: Double, val cy: Double)

/** A place on the card's plane or parallel to it, in mm from the middle of the card. x runs along its long side. */
data class PlanePoint(val x: Double, val y: Double) {
    fun distanceTo(o: PlanePoint) = hypot(x - o.x, y - o.y)
}

/** A 3 × 3 rotation, row by row. */
class Rotation(private val m: DoubleArray) {
    fun column(i: Int) = Vec3(m[i], m[3 + i], m[6 + i])
    operator fun times(v: Vec3) = Vec3(
        m[0] * v.x + m[1] * v.y + m[2] * v.z, m[3] * v.x + m[4] * v.y + m[5] * v.z, m[6] * v.x + m[7] * v.y + m[8] * v.z,
    )
    operator fun times(o: Rotation) = ofColumns(this * o.column(0), this * o.column(1), this * o.column(2))

    companion object {
        fun ofColumns(a: Vec3, b: Vec3, c: Vec3) = Rotation(doubleArrayOf(a.x, b.x, c.x, a.y, b.y, c.y, a.z, b.z, c.z))

        /** Turns by [v]'s length (radians) around [v]. */
        fun around(v: Vec3): Rotation {
            val a = v.length
            val k = v.normalizedOrNull() ?: return ofColumns(Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0))
            val s = sin(a); val c = cos(a)
            fun turn(p: Vec3) = p * c + (k cross p) * s + k * ((k dot p) * (1 - c))
            return ofColumns(turn(Vec3(1.0, 0.0, 0.0)), turn(Vec3(0.0, 1.0, 0.0)), turn(Vec3(0.0, 0.0, 1.0)))
        }
    }
}

/**
 * Where the card was when the photo was taken: seen from the camera (x right, y down, z forward, in mm). The card's own
 * x and y lie in its surface, its z points away from the camera, into the table.
 */
class CardPose(val lens: PhotoLens, val rotation: Rotation, val centre: Vec3) {

    /** The pixel that shows a point [height] mm above the card's surface; null behind the camera. */
    fun toPhoto(p: PlanePoint, height: Double = 0.0): Pixel? {
        val c = rotation * Vec3(p.x, p.y, -height) + centre
        if (c.z < 1.0) return null
        return Pixel(lens.focal * c.x / c.z + lens.cx, lens.focal * c.y / c.z + lens.cy)
    }

    /** The point the pixel shows if it lies [height] mm above the card's surface; null when the camera looks past it. */
    fun toPlane(p: Pixel, height: Double = 0.0): PlanePoint? {
        val ray = Vec3((p.x - lens.cx) / lens.focal, (p.y - lens.cy) / lens.focal, 1.0)
        val normal = rotation.column(2)
        val origin = centre - normal * height
        val slope = ray dot normal
        if (slope < 0.05) return null
        val t = (origin dot normal) / slope
        if (t <= 0) return null
        val d = ray * t - origin
        return PlanePoint(d dot rotation.column(0), d dot rotation.column(1))
    }

    /** How steeply the camera looked down: 0° is straight from above. */
    val tiltDegrees: Double get() = Math.toDegrees(kotlin.math.acos(rotation.column(2).z.coerceIn(-1.0, 1.0)))

    companion object {
        /**
         * The pose for the four [corners] of a card of [width] × [height] mm, in order around it and starting with a long
         * side. A first estimate: it takes the corners as exact. Null when they aren't the corners of a flat rectangle.
         */
        fun ofCorners(corners: List<Pixel>, lens: PhotoLens, width: Double, height: Double): CardPose? {
            val h = homography(corners, lens, width, height) ?: return null
            var a = Vec3(h[0], h[3], h[6]); var b = Vec3(h[1], h[4], h[7]); var t = Vec3(h[2], h[5], 1.0)
            val scale = 2 / (a.length + b.length)
            a *= scale; b *= scale; t *= scale
            // The nearest two directions at a right angle.
            val sum = (a.normalizedOrNull()!! + b.normalizedOrNull()!!).normalizedOrNull() ?: return null
            val diff = (a.normalizedOrNull()!! - b.normalizedOrNull()!!).normalizedOrNull() ?: return null
            val r = kotlin.math.sqrt(0.5)
            val x = (sum + diff) * r; val y = (sum - diff) * r
            return CardPose(lens, Rotation.ofColumns(x, y, x cross y), t)
        }

        /** How far the corners are from those of a card this size, as a share: 0 for a perfect one. */
        fun misfit(corners: List<Pixel>, lens: PhotoLens, width: Double, height: Double): Double {
            val h = homography(corners, lens, width, height) ?: return Double.MAX_VALUE
            val a = Vec3(h[0], h[3], h[6]); val b = Vec3(h[1], h[4], h[7])
            return hypot(kotlin.math.ln(a.length / b.length), (a dot b) / (a.length * b.length))
        }

        /** The plane-to-photo mapping (3 × 3, last entry 1) for pixels in units of the focal length. */
        private fun homography(corners: List<Pixel>, lens: PhotoLens, width: Double, height: Double): DoubleArray? {
            require(corners.size == 4)
            val plane = listOf(PlanePoint(-width / 2, -height / 2), PlanePoint(width / 2, -height / 2), PlanePoint(width / 2, height / 2), PlanePoint(-width / 2, height / 2))
            val rows = Array(8) { DoubleArray(9) }
            for (i in 0..3) {
                val (x, y) = plane[i]
                val u = (corners[i].x - lens.cx) / lens.focal; val v = (corners[i].y - lens.cy) / lens.focal
                rows[2 * i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
                rows[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
            }
            return LinearSolver.solve(rows)?.takeIf { h -> h.all { it.isFinite() } && hypot(h[0], h[3]) > 1e-9 && hypot(h[1], h[4]) > 1e-9 }
        }
    }
}

/** Small dense equation systems. */
internal object LinearSolver {
    /** Solves n equations given as rows of n factors and the right side; the rows are overwritten. */
    fun solve(rows: Array<DoubleArray>): DoubleArray? {
        val n = rows.size
        for (c in 0 until n) {
            val p = (c until n).maxByOrNull { kotlin.math.abs(rows[it][c]) }!!
            if (kotlin.math.abs(rows[p][c]) < 1e-14) return null
            val row = rows[p]; rows[p] = rows[c]; rows[c] = row
            for (r in 0 until n) {
                if (r == c) continue
                val f = rows[r][c] / row[c]
                if (f != 0.0) for (k in c until row.size) rows[r][k] -= f * row[k]
            }
        }
        return DoubleArray(n) { rows[it][n] / rows[it][it] }
    }

    fun inverse(a: Array<DoubleArray>): Array<DoubleArray>? {
        val n = a.size
        val out = Array(n) { DoubleArray(n) }
        for (c in 0 until n) {
            val x = solve(Array(n) { r -> DoubleArray(n + 1) { k -> if (k < n) a[r][k] else if (r == c) 1.0 else 0.0 } }) ?: return null
            for (r in 0 until n) out[r][c] = x[r]
        }
        return out
    }
}

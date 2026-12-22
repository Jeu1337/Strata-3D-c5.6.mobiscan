package app.strata3d.parts

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/** An endless cylinder. [side] is +1 for a shaft (its surface faces outwards) and -1 for a hole. */
internal class Cylinder(val axis: Vec3, val point: Vec3, val radius: Double, val side: Int) {

    /** Whether a surface at p with unit normal n belongs here: [tolerance] is relative to the radius. */
    fun fits(px: Double, py: Double, pz: Double, nx: Double, ny: Double, nz: Double, tolerance: Double, minCos: Double): Boolean {
        val qx = px - point.x; val qy = py - point.y; val qz = pz - point.z
        val h = qx * axis.x + qy * axis.y + qz * axis.z
        val rx = qx - axis.x * h; val ry = qy - axis.y * h; val rz = qz - axis.z * h
        val d = sqrt(rx * rx + ry * ry + rz * rz)
        if (abs(d - radius) > tolerance * radius || d <= 0) return false
        return (nx * rx + ny * ry + nz * rz) / d * side >= minCos
    }

    companion object {
        /** The cylinder whose surface has these two points with these normals, if there is one. */
        fun through(p1: Vec3, n1: Vec3, p2: Vec3, n2: Vec3, minRadius: Double, maxRadius: Double): Cylinder? {
            val cross = n1 cross n2
            if (cross.length < 0.3) return null
            val axis = cross.normalizedOrNull() ?: return null
            val d = (p2 - p1).let { it - axis * (it dot axis) }
            // Solve p1 + s·n1 = p2 + t·n2 in the plane across the axis.
            val det = cross dot axis
            val s = ((d cross n2) dot axis) / det
            val t = ((d cross n1) dot axis) / det
            if (s * t <= 0) return null
            val r = (abs(s) + abs(t)) / 2
            if (abs(abs(s) - abs(t)) > 0.25 * r || r < minRadius || r > maxRadius) return null
            return Cylinder(axis, p1 + n1 * s, r, if (s < 0) 1 else -1)
        }
    }
}

/**
 * Surface samples for [fit]: the three corners of each face, its normal and its area. Corners are fitted rather than
 * face centres, because the corners of an exported CAD hole lie exactly on its circle.
 */
internal class SurfaceSamples(capacity: Int) {
    var faces = 0
        private set
    private var corners = DoubleArray(capacity * 9)
    private var normals = DoubleArray(capacity * 3)
    private var areas = DoubleArray(capacity)

    /** Adds a face and returns its index; [set] then places its corners. */
    fun add(nx: Double, ny: Double, nz: Double, area: Double): Int {
        if (faces == areas.size) {
            val size = max(16, faces * 2)
            corners = corners.copyOf(size * 9); normals = normals.copyOf(size * 3); areas = areas.copyOf(size)
        }
        normals[faces * 3] = nx; normals[faces * 3 + 1] = ny; normals[faces * 3 + 2] = nz
        areas[faces] = area
        return faces++
    }

    fun set(face: Int, k: Int, x: Double, y: Double, z: Double) {
        val i = (face * 3 + k) * 3
        corners[i] = x; corners[i + 1] = y; corners[i + 2] = z
    }

    fun area(face: Int) = areas[face]

    fun normal(face: Int) = Vec3(normals[face * 3], normals[face * 3 + 1], normals[face * 3 + 2])

    fun corner(face: Int, k: Int): Vec3 = ((face * 3 + k) * 3).let { Vec3(corners[it], corners[it + 1], corners[it + 2]) }

    /**
     * Robust least-squares fit (Gauss-Newton on axis tilt, position and radius) from [start]; null when it runs away.
     * Samples far off the surface (rounded rims, scan noise) lose their weight. The normals hold the axis steady on
     * shallow holes, whose wall alone says little about the direction.
     */
    fun fit(start: Cylinder, rounds: Int, minRadius: Double, maxRadius: Double): Cylinder? {
        if (faces == 0) return null
        var axis = start.axis
        var point = start.point
        var r = start.radius
        val stride = max(1, faces * 3 / MEDIAN_SAMPLES)
        val sample = DoubleArray((faces * 3 + stride - 1) / stride)
        repeat(rounds) {
            val (u, v) = axis.perpendiculars()
            // Centre the height on the surface, so tilt and position don't influence each other.
            var zSum = 0.0; var wSum = 0.0
            for (f in 0 until faces) {
                val i = f * 9
                for (k in 0 until 9 step 3) {
                    zSum += areas[f] / 3 * ((corners[i + k] - point.x) * axis.x + (corners[i + k + 1] - point.y) * axis.y + (corners[i + k + 2] - point.z) * axis.z)
                }
                wSum += areas[f]
            }
            if (!(wSum > 0)) return null
            point += axis * (zSum / wSum)

            for (i in sample.indices) sample[i] = abs(radialError(i * stride * 3, point, u, v, r))
            sample.sort()
            val cut = 4.0 * max(1.4826 * sample[sample.size / 2], r * 1e-4)

            val a = Array(5) { DoubleArray(6) }
            for (f in 0 until faces) {
                for (k in 0 until 3) {
                    val i = (f * 3 + k) * 3
                    val qx = corners[i] - point.x; val qy = corners[i + 1] - point.y; val qz = corners[i + 2] - point.z
                    val x = qx * u.x + qy * u.y + qz * u.z
                    val y = qx * v.x + qy * v.y + qz * v.z
                    val d = sqrt(x * x + y * y)
                    val t = (d - r) / cut
                    if (d <= 0 || abs(t) >= 1) continue
                    val z = qx * axis.x + qy * axis.y + qz * axis.z
                    val w = (1 - t * t) * (1 - t * t) * areas[f] / 3
                    accumulate(a, -x / d, -y / d, -1.0, -x * z / d, -y * z / d, d - r, w)
                }
                val nx = normals[f * 3]; val ny = normals[f * 3 + 1]; val nz = normals[f * 3 + 2]
                val scale = r * NORMAL_WEIGHT
                accumulate(
                    a, 0.0, 0.0, 0.0,
                    scale * (nx * u.x + ny * u.y + nz * u.z), scale * (nx * v.x + ny * v.y + nz * v.z),
                    scale * (nx * axis.x + ny * axis.y + nz * axis.z), areas[f],
                )
            }
            val s = solve(a) ?: return null
            point += u * s[0] + v * s[1]
            r += s[2]
            axis = (axis + u * s[3] + v * s[4]).normalizedOrNull() ?: return null
            if (!(r > minRadius && r < maxRadius) || !point.isFinite) return null
        }
        return Cylinder(axis, point, r, start.side)
    }

    private fun radialError(i: Int, point: Vec3, u: Vec3, v: Vec3, r: Double): Double {
        val qx = corners[i] - point.x; val qy = corners[i + 1] - point.y; val qz = corners[i + 2] - point.z
        val x = qx * u.x + qy * u.y + qz * u.z
        val y = qx * v.x + qy * v.y + qz * v.z
        return sqrt(x * x + y * y) - r
    }

    private fun accumulate(
        a: Array<DoubleArray>, r0: Double, r1: Double, r2: Double, r3: Double, r4: Double, residual: Double, weight: Double,
    ) {
        fun line(row: DoubleArray, f: Double) {
            row[0] += f * r0; row[1] += f * r1; row[2] += f * r2; row[3] += f * r3; row[4] += f * r4; row[5] -= f * residual
        }
        line(a[0], weight * r0); line(a[1], weight * r1); line(a[2], weight * r2); line(a[3], weight * r3); line(a[4], weight * r4)
    }

    /** Solves the 5×5 system in [a] (last column = right-hand side); null when it is singular. */
    private fun solve(a: Array<DoubleArray>): DoubleArray? {
        val n = a.size
        for (i in 0 until n) a[i][i] *= 1 + 1e-9
        for (col in 0 until n) {
            var pivot = col
            for (i in col + 1 until n) if (abs(a[i][col]) > abs(a[pivot][col])) pivot = i
            if (!(abs(a[pivot][col]) > 1e-300)) return null
            val t = a[col]; a[col] = a[pivot]; a[pivot] = t
            for (i in 0 until n) if (i != col) {
                val f = a[i][col] / a[col][col]
                if (f != 0.0) for (j in col..n) a[i][j] -= f * a[col][j]
            }
        }
        return DoubleArray(n) { a[it][n] / a[it][it] }.takeIf { s -> s.all { it.isFinite() } }
    }

    private companion object {
        const val NORMAL_WEIGHT = 0.3
        const val MEDIAN_SAMPLES = 1000
    }
}

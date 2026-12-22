package app.strata3d.parts

import app.strata3d.model.Mesh
import app.strata3d.model.MeshBuilder
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Models with known holes: exact ones like a CAD export, and uneven ones like a photo scan. */
internal object TestParts {

    /** A ring along z with [segments] sides: a hole of [inner] radius in a shaft of [outer] radius. */
    fun ring(inner: Double, outer: Double, height: Double, segments: Int): Mesh {
        val b = MeshBuilder(segments * 8)
        fun p(r: Double, i: Int, z: Double) = (2 * PI * i / segments).let { Vec3(r * cos(it), r * sin(it), z) }
        for (i in 0 until segments) {
            val j = i + 1
            quad(b, p(outer, i, 0.0), p(outer, j, 0.0), p(outer, j, height), p(outer, i, height))
            quad(b, p(inner, j, 0.0), p(inner, i, 0.0), p(inner, i, height), p(inner, j, height))
            quad(b, p(inner, i, height), p(outer, i, height), p(outer, j, height), p(inner, j, height))
            quad(b, p(inner, j, 0.0), p(outer, j, 0.0), p(outer, i, 0.0), p(inner, i, 0.0))
        }
        return b.build()
    }

    private fun quad(b: MeshBuilder, p: Vec3, q: Vec3, r: Vec3, s: Vec3) {
        b.addTriangle(p.toFloatArray() + q.toFloatArray() + r.toFloatArray())
        b.addTriangle(p.toFloatArray() + r.toFloatArray() + s.toFloatArray())
    }

    class Hole(val x: Double, val y: Double, val radius: Double, /** Depth from the top; null goes through. */ val depth: Double? = null)

    /**
     * A plate (centred on x and y, from z = 0 to [sz]) with vertical holes, as a scan would show it: edges rounded by
     * [rounding], corners at irregular places and the surface uneven by [noise] (standard deviation).
     */
    fun scannedPlate(
        sx: Double, sy: Double, sz: Double, holes: List<Hole>, step: Double, rounding: Double, noise: Double, seed: Long = 1,
    ): Mesh {
        fun plate(p: Vec3): Double {
            val dx = kotlin.math.abs(p.x) - sx / 2; val dy = kotlin.math.abs(p.y) - sy / 2; val dz = kotlin.math.abs(p.z - sz / 2) - sz / 2
            return min(max(dx, max(dy, dz)), 0.0) + sqrt(sq(max(dx, 0.0)) + sq(max(dy, 0.0)) + sq(max(dz, 0.0)))
        }
        fun sdf(p: Vec3): Double {
            var d = plate(p)
            for (h in holes) {
                var hole = sqrt(sq(p.x - h.x) + sq(p.y - h.y)) - h.radius
                if (h.depth != null) hole = max(hole, (sz - h.depth) - p.z)
                d = smoothMax(d, -hole, rounding)
            }
            return d
        }
        return scanned(Vec3(-sx / 2, -sy / 2, 0.0), Vec3(sx / 2, sy / 2, sz), step, noise, seed, ::sdf)
    }

    /** Any shape between [lo] and [hi] as a scan would show it: [sdf] is the distance to its surface, negative inside. */
    fun scanned(lo: Vec3, hi: Vec3, step: Double, noise: Double, seed: Long, sdf: (Vec3) -> Double): Mesh {
        val margin = Vec3(2 * step, 2 * step, 2 * step)
        return tetrahedra(lo - margin, hi + margin, step, noise, seed, sdf)
    }

    private fun sq(v: Double) = v * v

    private fun smoothMax(a: Double, b: Double, k: Double): Double {
        if (k <= 0) return max(a, b)
        val h = max(k - kotlin.math.abs(a - b), 0.0) / k
        return max(a, b) + h * h * k / 4
    }

    /** The surface sdf = 0 by marching tetrahedra; each surface corner moves by the same random amount in all its faces. */
    private fun tetrahedra(lo: Vec3, hi: Vec3, step: Double, noise: Double, seed: Long, sdf: (Vec3) -> Double): Mesh {
        val nx = ((hi.x - lo.x) / step).toInt() + 1
        val ny = ((hi.y - lo.y) / step).toInt() + 1
        val nz = ((hi.z - lo.z) / step).toInt() + 1
        fun id(i: Int, j: Int, k: Int) = (k * (ny + 1) + j) * (nx + 1) + i
        val points = Array((nx + 1) * (ny + 1) * (nz + 1)) { n ->
            val i = n % (nx + 1); val j = n / (nx + 1) % (ny + 1); val k = n / (nx + 1) / (ny + 1)
            // Off the round numbers, so no grid point lies exactly on the surface.
            Vec3(lo.x + (i + 0.137) * step, lo.y + (j + 0.219) * step, lo.z + (k + 0.311) * step)
        }
        val values = DoubleArray(points.size) { sdf(points[it]) }
        val random = Random(seed)
        val cuts = HashMap<Long, FloatArray>()
        fun cut(a: Int, b: Int): FloatArray = cuts.getOrPut((min(a, b).toLong() shl 32) or max(a, b).toLong()) {
            val t = values[a] / (values[a] - values[b])
            val p = points[a] + (points[b] - points[a]) * t
            val e = step * 0.01
            val gradient = Vec3(
                sdf(p + Vec3(e, 0.0, 0.0)) - sdf(p - Vec3(e, 0.0, 0.0)),
                sdf(p + Vec3(0.0, e, 0.0)) - sdf(p - Vec3(0.0, e, 0.0)),
                sdf(p + Vec3(0.0, 0.0, e)) - sdf(p - Vec3(0.0, 0.0, e)),
            ).normalizedOrNull() ?: Vec3(0.0, 0.0, 1.0)
            (p + gradient * (random.nextGaussian() * noise)).toFloatArray()
        }
        val b = MeshBuilder(100_000)
        fun face(p: FloatArray, q: FloatArray, r: FloatArray, inside: Vec3) {
            val n = (Vec3.of(q) - Vec3.of(p)) cross (Vec3.of(r) - Vec3.of(p))
            if ((n dot (Vec3.of(p) - inside)) >= 0) b.addTriangle(p + q + r) else b.addTriangle(p + r + q)
        }
        val tets = arrayOf(
            intArrayOf(0, 1, 3, 7), intArrayOf(0, 3, 2, 7), intArrayOf(0, 2, 6, 7),
            intArrayOf(0, 6, 4, 7), intArrayOf(0, 4, 5, 7), intArrayOf(0, 5, 1, 7),
        )
        for (k in 0 until nz) for (j in 0 until ny) for (i in 0 until nx) {
            val c = IntArray(8) { id(i + (it and 1), j + (it shr 1 and 1), k + (it shr 2 and 1)) }
            for (t in tets) {
                val inside = t.map { c[it] }.filter { values[it] < 0 }
                val outside = t.map { c[it] }.filter { values[it] >= 0 }
                if (inside.isEmpty() || outside.isEmpty()) continue
                val inner = points[inside[0]]
                when (inside.size) {
                    1 -> face(cut(inside[0], outside[0]), cut(inside[0], outside[1]), cut(inside[0], outside[2]), inner)
                    3 -> face(
                        cut(inside[0], outside[0]), cut(inside[1], outside[0]), cut(inside[2], outside[0]),
                        (points[inside[0]] + points[inside[1]] + points[inside[2]]) * (1.0 / 3),
                    )
                    else -> {
                        val mid = (points[inside[0]] + points[inside[1]]) * 0.5
                        val p = cut(inside[0], outside[0]); val q = cut(inside[0], outside[1])
                        val r = cut(inside[1], outside[1]); val s = cut(inside[1], outside[0])
                        face(p, q, r, mid); face(p, r, s, mid)
                    }
                }
            }
        }
        return b.build()
    }
}

package app.strata3d.parts.cad

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** How far a reduced mesh is from the original one, in millimetres. */
class Deviation(
    /** 95 % of the original's corners are closer than this. */
    val typical: Double,
    val largest: Double,
) {
    companion object {
        private const val SAMPLES = 6000
        private const val MAX_CELLS = 48

        /** Measures from evenly picked corners of [original] to the surface of [reduced]. */
        fun between(original: SolidMesh, reduced: SolidMesh, checkpoint: () -> Unit = {}): Deviation {
            if (original.pointCount == 0 || reduced.faceCount == 0) return Deviation(0.0, 0.0)
            val grid = Grid(reduced)
            val n = min(SAMPLES, original.pointCount)
            val distances = DoubleArray(n) { s ->
                if (s and 0xFF == 0) checkpoint()
                val i = (s.toLong() * original.pointCount / n).toInt() * 3
                grid.distance(original.points[i], original.points[i + 1], original.points[i + 2])
            }
            distances.sort()
            return Deviation(distances[(n - 1) * 95 / 100], distances[n - 1])
        }
    }

    private class Grid(private val mesh: SolidMesh) {
        private val low = DoubleArray(3) { Double.POSITIVE_INFINITY }
        private val cells = IntArray(3)
        private val cell: Double
        private val start: IntArray
        private val items: IntArray
        private val seen = IntArray(mesh.faceCount)
        private var search = 0

        init {
            val high = DoubleArray(3) { Double.NEGATIVE_INFINITY }
            for (i in mesh.points.indices) { val q = i % 3; low[q] = min(low[q], mesh.points[i]); high[q] = max(high[q], mesh.points[i]) }
            cell = max(1e-9, (0 until 3).maxOf { high[it] - low[it] } / MAX_CELLS)
            for (q in 0 until 3) cells[q] = 1 + floor((high[q] - low[q]) / cell).toInt()
            val count = IntArray(cells[0] * cells[1] * cells[2] + 1)
            forEachCell { _, c -> count[c + 1]++ }
            for (c in 1 until count.size) count[c] += count[c - 1]
            start = count
            items = IntArray(start.last())
            val at = start.copyOf()
            forEachCell { f, c -> items[at[c]++] = f }
        }

        private fun index(q: Int, v: Double) = floor((v - low[q]) / cell).toInt().coerceIn(0, cells[q] - 1)

        private inline fun forEachCell(use: (Int, Int) -> Unit) {
            for (f in 0 until mesh.faceCount) {
                val a = mesh.faces[f * 3] * 3; val b = mesh.faces[f * 3 + 1] * 3; val c = mesh.faces[f * 3 + 2] * 3
                val p = mesh.points
                val x0 = index(0, min(p[a], min(p[b], p[c]))); val x1 = index(0, max(p[a], max(p[b], p[c])))
                val y0 = index(1, min(p[a + 1], min(p[b + 1], p[c + 1]))); val y1 = index(1, max(p[a + 1], max(p[b + 1], p[c + 1])))
                val z0 = index(2, min(p[a + 2], min(p[b + 2], p[c + 2]))); val z1 = index(2, max(p[a + 2], max(p[b + 2], p[c + 2])))
                for (z in z0..z1) for (y in y0..y1) for (x in x0..x1) use(f, (z * cells[1] + y) * cells[0] + x)
            }
        }

        /** Looks in growing cubes around the point until nothing nearer can follow. */
        fun distance(x: Double, y: Double, z: Double): Double {
            search++
            val ix = index(0, x); val iy = index(1, y); val iz = index(2, z)
            var best = Double.POSITIVE_INFINITY
            for (ring in 0..cells.max()) {
                for (cz in max(0, iz - ring)..min(cells[2] - 1, iz + ring)) for (cy in max(0, iy - ring)..min(cells[1] - 1, iy + ring)) {
                    val shell = cz == iz - ring || cz == iz + ring || cy == iy - ring || cy == iy + ring
                    var cx = ix - ring
                    while (cx <= ix + ring) {
                        if (cx in 0 until cells[0]) best = min(best, nearest((cz * cells[1] + cy) * cells[0] + cx, x, y, z))
                        cx += if (shell || ring == 0) 1 else 2 * ring
                    }
                }
                // The next cube begins at least this far away.
                if (best <= (ring * cell) * (ring * cell)) break
            }
            return sqrt(best)
        }

        private fun nearest(c: Int, x: Double, y: Double, z: Double): Double {
            var best = Double.POSITIVE_INFINITY
            for (i in start[c] until start[c + 1]) {
                val f = items[i]
                if (seen[f] == search) continue
                seen[f] = search
                best = min(best, squareDistance(f, x, y, z))
            }
            return best
        }

        /** Closest point on a triangle (Ericson, Real-Time Collision Detection, 5.1.5). */
        private fun squareDistance(f: Int, x: Double, y: Double, z: Double): Double {
            val p = mesh.points
            val a = mesh.faces[f * 3] * 3; val b = mesh.faces[f * 3 + 1] * 3; val c = mesh.faces[f * 3 + 2] * 3
            val abx = p[b] - p[a]; val aby = p[b + 1] - p[a + 1]; val abz = p[b + 2] - p[a + 2]
            val acx = p[c] - p[a]; val acy = p[c + 1] - p[a + 1]; val acz = p[c + 2] - p[a + 2]
            val apx = x - p[a]; val apy = y - p[a + 1]; val apz = z - p[a + 2]
            val d1 = abx * apx + aby * apy + abz * apz; val d2 = acx * apx + acy * apy + acz * apz
            fun from(s: Double, t: Double): Double {
                val dx = apx - s * abx - t * acx; val dy = apy - s * aby - t * acy; val dz = apz - s * abz - t * acz
                return dx * dx + dy * dy + dz * dz
            }
            if (d1 <= 0 && d2 <= 0) return from(0.0, 0.0)
            val bpx = x - p[b]; val bpy = y - p[b + 1]; val bpz = z - p[b + 2]
            val d3 = abx * bpx + aby * bpy + abz * bpz; val d4 = acx * bpx + acy * bpy + acz * bpz
            if (d3 >= 0 && d4 <= d3) return from(1.0, 0.0)
            val vc = d1 * d4 - d3 * d2
            if (vc <= 0 && d1 >= 0 && d3 <= 0) return from(d1 / (d1 - d3), 0.0)
            val cpx = x - p[c]; val cpy = y - p[c + 1]; val cpz = z - p[c + 2]
            val d5 = abx * cpx + aby * cpy + abz * cpz; val d6 = acx * cpx + acy * cpy + acz * cpz
            if (d6 >= 0 && d5 <= d6) return from(0.0, 1.0)
            val vb = d5 * d2 - d1 * d6
            if (vb <= 0 && d2 >= 0 && d6 <= 0) return from(0.0, d2 / (d2 - d6))
            val va = d3 * d6 - d5 * d4
            if (va <= 0 && d4 - d3 >= 0 && d5 - d6 >= 0) { val t = (d4 - d3) / (d4 - d3 + d5 - d6); return from(1 - t, t) }
            val sum = va + vb + vc
            return if (sum == 0.0) from(0.0, 0.0) else from(vb / sum, vc / sum)
        }
    }
}

package app.strata3d.parts.cad

import app.strata3d.diagnostics.LongIntMap
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Reduces a mesh to fewer triangles by joining the ends of its least important edges (quadric error metrics, Garland and
 * Heckbert 1997). Flat areas lose most of their triangles, while edges, curves and open borders keep theirs. Joins that
 * would fold the surface or pinch it are left out, so a closed mesh stays closed.
 */
internal class MeshReducer(mesh: SolidMesh, private val checkpoint: () -> Unit = {}) {
    private val centre = DoubleArray(3)
    private val points = mesh.points.copyOf()
    private val faces = mesh.faces.copyOf()
    private val pointCount = mesh.pointCount
    private var faceCount = mesh.faceCount

    /** The quadric of each corner: a symmetric 4 × 4 matrix, upper triangle row by row. */
    private val quadrics = DoubleArray(pointCount * 10)
    private val facesAt: Array<IntArray>
    private val dead = BooleanArray(mesh.faceCount)
    private val onBorder = BooleanArray(pointCount)
    /** Changes with every join at the corner, which makes its older heap entries invalid. */
    private val version = IntArray(pointCount)
    private val mark = IntArray(pointCount)
    private var markId = 0
    private val heap = Heap(mesh.faceCount * 2)
    /** The quadric and the place of the join being looked at. */
    private val sum = DoubleArray(10)
    private var x = 0.0
    private var y = 0.0
    private var z = 0.0

    init {
        // Around the middle, so that the quadrics of a part far from the origin keep their precision.
        for (q in 0 until 3) {
            var sum = 0.0
            for (i in 0 until pointCount) sum += points[i * 3 + q]
            centre[q] = if (pointCount > 0) sum / pointCount else 0.0
            for (i in 0 until pointCount) points[i * 3 + q] -= centre[q]
        }
        val count = IntArray(pointCount)
        for (c in faces) count[c]++
        facesAt = Array(pointCount) { IntArray(count[it]) }
        count.fill(0)
        for (f in 0 until faceCount) for (k in 0 until 3) { val c = faces[f * 3 + k]; facesAt[c][count[c]++] = f }
        surfaceQuadrics()
        checkpoint()
        borderQuadricsAndEdges()
    }

    /** The mesh with at most [target] triangles, or more when nothing else can be joined without damage. */
    fun reduce(target: Int): SolidMesh {
        var joins = 0
        while (faceCount > target && heap.next()) {
            val a = heap.a; val b = heap.b
            if (heap.stamp != version[a] + version[b] || facesAt[a].isEmpty() || facesAt[b].isEmpty()) continue
            place(a, b)
            if (!allowed(a, b)) continue
            join(a, b)
            if (++joins and 0xFFF == 0) checkpoint()
        }
        return result()
    }

    private fun surfaceQuadrics() {
        for (f in 0 until faceCount) {
            val a = faces[f * 3] * 3; val b = faces[f * 3 + 1] * 3; val c = faces[f * 3 + 2] * 3
            val ux = points[b] - points[a]; val uy = points[b + 1] - points[a + 1]; val uz = points[b + 2] - points[a + 2]
            val wx = points[c] - points[a]; val wy = points[c + 1] - points[a + 1]; val wz = points[c + 2] - points[a + 2]
            val x = uy * wz - uz * wy; val y = uz * wx - ux * wz; val z = ux * wy - uy * wx
            val length = sqrt(x * x + y * y + z * z)
            if (length == 0.0) continue
            val area = length / 2
            val nx = x / length; val ny = y / length; val nz = z / length
            val d = -(nx * points[a] + ny * points[a + 1] + nz * points[a + 2])
            for (k in 0 until 3) {
                val i = faces[f * 3 + k]
                addPlane(i, nx, ny, nz, d, area)
                addPoint(i, area * SHAPE)
            }
        }
    }

    /** Planes standing on the open borders hold them in place. Also fills the heap with every edge. */
    private fun borderQuadricsAndEdges() {
        val edges = LongIntMap(faces.size / 2)
        val first = IntArray(faces.size)
        val uses = IntArray(faces.size)
        for (slot in faces.indices) {
            val f = slot / 3
            val a = faces[slot]; val b = faces[f * 3 + (slot - f * 3 + 1) % 3]
            val known = edges.size
            val e = edges.getOrAdd((minOf(a, b).toLong() shl 32) or maxOf(a, b).toLong())
            if (e == known) first[e] = slot
            uses[e]++
        }
        for (e in 0 until edges.size) {
            if (uses[e] != 1) continue
            val slot = first[e]; val f = slot / 3
            val a = faces[slot]; val b = faces[f * 3 + (slot - f * 3 + 1) % 3]; val c = faces[f * 3 + (slot - f * 3 + 2) % 3]
            onBorder[a] = true; onBorder[b] = true
            val ex = points[b * 3] - points[a * 3]; val ey = points[b * 3 + 1] - points[a * 3 + 1]; val ez = points[b * 3 + 2] - points[a * 3 + 2]
            val square = ex * ex + ey * ey + ez * ez
            if (square == 0.0) continue
            // Within the face, at right angles to the edge.
            val cx = points[c * 3] - points[a * 3]; val cy = points[c * 3 + 1] - points[a * 3 + 1]; val cz = points[c * 3 + 2] - points[a * 3 + 2]
            val t = (cx * ex + cy * ey + cz * ez) / square
            val x = cx - t * ex; val y = cy - t * ey; val z = cz - t * ez
            val length = sqrt(x * x + y * y + z * z)
            if (length == 0.0) continue
            val nx = x / length; val ny = y / length; val nz = z / length
            val d = -(nx * points[a * 3] + ny * points[a * 3 + 1] + nz * points[a * 3 + 2])
            addPlane(a, nx, ny, nz, d, square * BORDER)
            addPlane(b, nx, ny, nz, d, square * BORDER)
        }
        checkpoint()
        for (e in 0 until edges.size) {
            val slot = first[e]; val f = slot / 3
            push(faces[slot], faces[f * 3 + (slot - f * 3 + 1) % 3])
        }
    }

    private fun addPlane(i: Int, a: Double, b: Double, c: Double, d: Double, w: Double) {
        val q = i * 10
        quadrics[q] += w * a * a; quadrics[q + 1] += w * a * b; quadrics[q + 2] += w * a * c; quadrics[q + 3] += w * a * d
        quadrics[q + 4] += w * b * b; quadrics[q + 5] += w * b * c; quadrics[q + 6] += w * b * d
        quadrics[q + 7] += w * c * c; quadrics[q + 8] += w * c * d
        quadrics[q + 9] += w * d * d
    }

    /** A slight pull to where the corner is: it keeps triangles in flat areas from becoming slivers. */
    private fun addPoint(i: Int, w: Double) {
        val q = i * 10
        val x = points[i * 3]; val y = points[i * 3 + 1]; val z = points[i * 3 + 2]
        quadrics[q] += w; quadrics[q + 4] += w; quadrics[q + 7] += w
        quadrics[q + 3] -= w * x; quadrics[q + 6] -= w * y; quadrics[q + 8] -= w * z
        quadrics[q + 9] += w * (x * x + y * y + z * z)
    }

    /** Sets [x], [y], [z] to the best place for the joined corner and returns its error. */
    private fun place(a: Int, b: Int): Double {
        for (i in 0 until 10) sum[i] = quadrics[a * 10 + i] + quadrics[b * 10 + i]
        val s = sum
        // Cramer's rule for the 3 × 3 system; the pull of addPoint keeps it solvable.
        val c00 = s[4] * s[7] - s[5] * s[5]; val c01 = s[2] * s[5] - s[1] * s[7]; val c02 = s[1] * s[5] - s[2] * s[4]
        val det = s[0] * c00 + s[1] * c01 + s[2] * c02
        val scale = s[0] + s[4] + s[7]
        if (abs(det) > 1e-14 * scale * scale * scale) {
            val c11 = s[0] * s[7] - s[2] * s[2]; val c12 = s[1] * s[2] - s[0] * s[5]; val c22 = s[0] * s[4] - s[1] * s[1]
            x = -(c00 * s[3] + c01 * s[6] + c02 * s[8]) / det
            y = -(c01 * s[3] + c11 * s[6] + c12 * s[8]) / det
            z = -(c02 * s[3] + c12 * s[6] + c22 * s[8]) / det
            return error(x, y, z)
        }
        var best = Double.POSITIVE_INFINITY
        var bx = 0.0; var by = 0.0; var bz = 0.0
        for (t in TRIES) {
            val tx = points[a * 3] * (1 - t) + points[b * 3] * t
            val ty = points[a * 3 + 1] * (1 - t) + points[b * 3 + 1] * t
            val tz = points[a * 3 + 2] * (1 - t) + points[b * 3 + 2] * t
            val e = error(tx, ty, tz)
            if (e < best) { best = e; bx = tx; by = ty; bz = tz }
        }
        x = bx; y = by; z = bz
        return best
    }

    private fun error(x: Double, y: Double, z: Double): Double {
        val s = sum
        return maxOf(
            0.0,
            s[0] * x * x + s[4] * y * y + s[7] * z * z + 2 * (s[1] * x * y + s[2] * x * z + s[5] * y * z) +
                2 * (s[3] * x + s[6] * y + s[8] * z) + s[9],
        )
    }

    private fun push(a: Int, b: Int) = heap.add(place(a, b), a, b, version[a] + version[b])

    /** Whether joining [a] and [b] at [x], [y], [z] keeps the surface intact. */
    private fun allowed(a: Int, b: Int): Boolean {
        var shared = 0
        for (f in facesAt[a]) if (faces[f * 3] == b || faces[f * 3 + 1] == b || faces[f * 3 + 2] == b) shared++
        if (shared == 0 || shared > 2) return false
        // Two border corners across the inside of the surface: joining them would pinch it.
        if (onBorder[a] && onBorder[b] && shared != 1) return false
        // The corners next to both may only be those of the shared faces.
        markId++
        for (f in facesAt[a]) for (k in 0 until 3) mark[faces[f * 3 + k]] = markId
        var common = 0
        val seen = -markId
        for (f in facesAt[b]) for (k in 0 until 3) {
            val c = faces[f * 3 + k]
            if (c != a && c != b && mark[c] == markId) { mark[c] = seen; common++ }
        }
        if (common != shared) return false
        return !folds(a, b) && !folds(b, a)
    }

    /** Whether a face at [corner], other than those that vanish with [other], would turn over or lose its area. */
    private fun folds(corner: Int, other: Int): Boolean {
        for (f in facesAt[corner]) {
            val at = if (faces[f * 3] == corner) 0 else if (faces[f * 3 + 1] == corner) 1 else 2
            val p = faces[f * 3 + (at + 1) % 3]; val q = faces[f * 3 + (at + 2) % 3]
            if (p == other || q == other) continue
            val px = points[p * 3]; val py = points[p * 3 + 1]; val pz = points[p * 3 + 2]
            val ex = points[q * 3] - px; val ey = points[q * 3 + 1] - py; val ez = points[q * 3 + 2] - pz
            val ox = points[corner * 3] - px; val oy = points[corner * 3 + 1] - py; val oz = points[corner * 3 + 2] - pz
            val nx = x - px; val ny = y - py; val nz = z - pz
            val o0 = ey * oz - ez * oy; val o1 = ez * ox - ex * oz; val o2 = ex * oy - ey * ox
            val n0 = ey * nz - ez * ny; val n1 = ez * nx - ex * nz; val n2 = ex * ny - ey * nx
            val dot = o0 * n0 + o1 * n1 + o2 * n2
            val before = o0 * o0 + o1 * o1 + o2 * o2
            val after = n0 * n0 + n1 * n1 + n2 * n2
            if (dot <= 0 || dot * dot < MAX_TURN_COS2 * before * after) return true
            // Height over the longest side: no slivers.
            val edge = maxOf(ex * ex + ey * ey + ez * ez, nx * nx + ny * ny + nz * nz)
            if (after < MIN_HEIGHT2 * edge * edge) return true
        }
        return false
    }

    private fun join(a: Int, b: Int) {
        points[a * 3] = x; points[a * 3 + 1] = y; points[a * 3 + 2] = z
        for (i in 0 until 10) quadrics[a * 10 + i] += quadrics[b * 10 + i]
        onBorder[a] = onBorder[a] || onBorder[b]
        val kept = IntArray(facesAt[a].size + facesAt[b].size)
        var n = 0
        for (f in facesAt[b]) {
            val at = if (faces[f * 3] == b) 0 else if (faces[f * 3 + 1] == b) 1 else 2
            if (faces[f * 3 + (at + 1) % 3] == a || faces[f * 3 + (at + 2) % 3] == a) {
                dead[f] = true
                faceCount--
                for (k in 0 until 3) { val c = faces[f * 3 + k]; if (c != a && c != b) facesAt[c] = without(facesAt[c], f) }
            } else {
                faces[f * 3 + at] = a
                kept[n++] = f
            }
        }
        for (f in facesAt[a]) if (!dead[f]) kept[n++] = f
        facesAt[a] = kept.copyOf(n)
        facesAt[b] = NONE
        version[a]++
        markId++
        for (f in facesAt[a]) for (k in 0 until 3) {
            val c = faces[f * 3 + k]
            if (c != a && mark[c] != markId) { mark[c] = markId; push(a, c) }
        }
    }

    private fun without(list: IntArray, f: Int): IntArray {
        val out = IntArray(list.size - 1)
        var n = 0
        for (g in list) if (g != f) out[n++] = g
        return out
    }

    private fun result(): SolidMesh {
        val number = IntArray(pointCount) { -1 }
        val out = IntArray(faceCount * 3)
        var n = 0
        var used = 0
        for (f in dead.indices) {
            if (dead[f]) continue
            for (k in 0 until 3) {
                val c = faces[f * 3 + k]
                if (number[c] < 0) number[c] = used++
                out[n++] = number[c]
            }
        }
        val kept = DoubleArray(used * 3)
        for (c in number.indices) if (number[c] >= 0) for (q in 0 until 3) kept[number[c] * 3 + q] = points[c * 3 + q] + centre[q]
        return SolidMesh(kept, out)
    }

    /** A binary heap of edges, smallest error first, without an object per entry. */
    private class Heap(capacity: Int) {
        private var errors = DoubleArray(maxOf(16, capacity))
        private var entries = IntArray(errors.size * 3)
        private var size = 0
        var a = 0
            private set
        var b = 0
            private set
        var stamp = 0
            private set

        fun add(error: Double, a: Int, b: Int, stamp: Int) {
            if (size == errors.size) { errors = errors.copyOf(size * 2); entries = entries.copyOf(size * 6) }
            var i = size++
            while (i > 0) {
                val up = (i - 1) / 2
                if (errors[up] <= error) break
                move(up, i)
                i = up
            }
            errors[i] = error; entries[i * 3] = a; entries[i * 3 + 1] = b; entries[i * 3 + 2] = stamp
        }

        /** Takes the smallest entry into [a], [b] and [stamp]; false when the heap is empty. */
        fun next(): Boolean {
            if (size == 0) return false
            a = entries[0]; b = entries[1]; stamp = entries[2]
            val last = --size
            val error = errors[last]
            val la = entries[last * 3]; val lb = entries[last * 3 + 1]; val ls = entries[last * 3 + 2]
            var i = 0
            while (true) {
                var child = i * 2 + 1
                if (child >= size) break
                if (child + 1 < size && errors[child + 1] < errors[child]) child++
                if (errors[child] >= error) break
                move(child, i)
                i = child
            }
            if (size > 0) { errors[i] = error; entries[i * 3] = la; entries[i * 3 + 1] = lb; entries[i * 3 + 2] = ls }
            return true
        }

        private fun move(from: Int, to: Int) {
            errors[to] = errors[from]
            entries[to * 3] = entries[from * 3]; entries[to * 3 + 1] = entries[from * 3 + 1]; entries[to * 3 + 2] = entries[from * 3 + 2]
        }
    }

    private companion object {
        val NONE = IntArray(0)
        val TRIES = doubleArrayOf(0.0, 0.5, 1.0)
        const val SHAPE = 1e-4
        const val BORDER = 10.0
        /** A face may turn by about 60° in one join. */
        const val MAX_TURN_COS2 = 0.25
        const val MIN_HEIGHT2 = 1e-4
    }
}

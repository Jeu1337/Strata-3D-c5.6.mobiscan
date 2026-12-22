package app.strata3d.parts

import app.strata3d.diagnostics.LongIntMap
import app.strata3d.model.Mesh
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.sqrt

/**
 * An indexed copy of a triangle soup with face neighbours and denoised face normals, for [HoleDetector].
 * Corners in the same grid cell of size [cell] become one vertex at their average position. A tiny cell only welds the
 * mesh; a larger one simplifies it, which also evens out the noise of a scan.
 */
internal class FaceGraph(mesh: Mesh, cell: Double, checkpoint: () -> Unit) {
    val faceCount: Int
    /** Vertex id per corner. */
    val corner: IntArray
    val px: DoubleArray
    val py: DoubleArray
    val pz: DoubleArray
    /** Neighbour across the edge (k, k+1) of face f at `f * 3 + k`, or -1 (open or non-manifold edge). */
    val neighbour: IntArray
    val area: DoubleArray
    /** Face centres. */
    val cx: DoubleArray
    val cy: DoubleArray
    val cz: DoubleArray
    /** Outward unit normals, smoothed across flat and gently curved areas only (sharp edges stay sharp). */
    var nx: DoubleArray
        private set
    var ny: DoubleArray
        private set
    var nz: DoubleArray
        private set
    /** The model is inside out: its triangles face inwards, and the normals here are turned round. */
    val flipped: Boolean

    init {
        val b = mesh.bounds
        val v = mesh.vertices
        val corners = mesh.triangleCount * 3
        val ids = LongIntMap(corners / 4)
        val vertexOf = IntArray(corners)
        for (c in 0 until corners) {
            val kx = floor((v.get(c * 3) - b.minX) / cell + 0.5).toLong() and MASK
            val ky = floor((v.get(c * 3 + 1) - b.minY) / cell + 0.5).toLong() and MASK
            val kz = floor((v.get(c * 3 + 2) - b.minZ) / cell + 0.5).toLong() and MASK
            vertexOf[c] = ids.getOrAdd((kx shl 42) or (ky shl 21) or kz)
            if (c and 0xFFFF == 0) checkpoint()
        }
        px = DoubleArray(ids.size); py = DoubleArray(ids.size); pz = DoubleArray(ids.size)
        val uses = IntArray(ids.size)
        for (c in 0 until corners) {
            val i = vertexOf[c]
            px[i] += v.get(c * 3).toDouble(); py[i] += v.get(c * 3 + 1).toDouble(); pz[i] += v.get(c * 3 + 2).toDouble()
            uses[i]++
        }
        for (i in uses.indices) { px[i] /= uses[i]; py[i] /= uses[i]; pz[i] /= uses[i] }
        checkpoint()

        // Faces with two corners in one cell have no surface left.
        var kept = 0
        for (f in 0 until mesh.triangleCount) {
            val i = vertexOf[f * 3]; val j = vertexOf[f * 3 + 1]; val k = vertexOf[f * 3 + 2]
            if (i == j || j == k || k == i) continue
            vertexOf[kept * 3] = i; vertexOf[kept * 3 + 1] = j; vertexOf[kept * 3 + 2] = k
            kept++
        }
        faceCount = kept
        corner = vertexOf.copyOf(kept * 3)
        neighbour = IntArray(kept * 3) { -1 }
        linkNeighbours(checkpoint)

        area = DoubleArray(kept)
        cx = DoubleArray(kept); cy = DoubleArray(kept); cz = DoubleArray(kept)
        nx = DoubleArray(kept); ny = DoubleArray(kept); nz = DoubleArray(kept)
        flipped = rawNormals(b.centerX.toDouble(), b.centerY.toDouble(), b.centerZ.toDouble()) < 0
        if (flipped) for (f in 0 until kept) { nx[f] = -nx[f]; ny[f] = -ny[f]; nz[f] = -nz[f] }
        repeat(SMOOTHING_PASSES) { smoothNormals(); checkpoint() }
    }

    fun centroid(f: Int) = Vec3(cx[f], cy[f], cz[f])

    fun normal(f: Int) = Vec3(nx[f], ny[f], nz[f])

    private fun linkNeighbours(checkpoint: () -> Unit) {
        val edges = LongIntMap(corner.size / 2)
        val firstSlot = IntArray(corner.size)
        for (slot in corner.indices) {
            val f = slot / 3
            val a = corner[slot]
            val b = corner[f * 3 + (slot - f * 3 + 1) % 3]
            val known = edges.size
            val edge = edges.getOrAdd((minOf(a, b).toLong() shl 32) or maxOf(a, b).toLong())
            if (edge == known) {
                firstSlot[edge] = slot
            } else if (neighbour[firstSlot[edge]] == -1) {
                neighbour[firstSlot[edge]] = f; neighbour[slot] = firstSlot[edge] / 3
            }
            if (slot and 0xFFFF == 0) checkpoint()
        }
    }

    /** Fills centres, areas and normals; returns a value with the sign of the enclosed volume. */
    private fun rawNormals(ox: Double, oy: Double, oz: Double): Double {
        var volume = 0.0
        for (f in 0 until faceCount) {
            val a = corner[f * 3]; val b = corner[f * 3 + 1]; val c = corner[f * 3 + 2]
            val ux = px[b] - px[a]; val uy = py[b] - py[a]; val uz = pz[b] - pz[a]
            val wx = px[c] - px[a]; val wy = py[c] - py[a]; val wz = pz[c] - pz[a]
            val x = uy * wz - uz * wy; val y = uz * wx - ux * wz; val z = ux * wy - uy * wx
            val len = sqrt(x * x + y * y + z * z)
            volume += (px[a] - ox) * x + (py[a] - oy) * y + (pz[a] - oz) * z
            area[f] = len / 2
            cx[f] = (px[a] + px[b] + px[c]) / 3; cy[f] = (py[a] + py[b] + py[c]) / 3; cz[f] = (pz[a] + pz[b] + pz[c]) / 3
            if (len > 0) { nx[f] = x / len; ny[f] = y / len; nz[f] = z / len }
        }
        return volume
    }

    private fun smoothNormals() {
        val ox = DoubleArray(faceCount); val oy = DoubleArray(faceCount); val oz = DoubleArray(faceCount)
        for (f in 0 until faceCount) {
            var x = nx[f] * area[f]; var y = ny[f] * area[f]; var z = nz[f] * area[f]
            for (k in 0 until 3) {
                val g = neighbour[f * 3 + k]
                if (g < 0 || nx[f] * nx[g] + ny[f] * ny[g] + nz[f] * nz[g] < SMOOTH_MIN_COS) continue
                x += nx[g] * area[g]; y += ny[g] * area[g]; z += nz[g] * area[g]
            }
            val len = sqrt(x * x + y * y + z * z)
            if (len > 0) { ox[f] = x / len; oy[f] = y / len; oz[f] = z / len }
        }
        nx = ox; ny = oy; nz = oz
    }

    companion object {
        private const val MASK = (1L shl 21) - 1
        private const val SMOOTHING_PASSES = 3
        private const val SMOOTH_MIN_COS = 0.7

        /** The cell that only joins corners at the same place (as in the mesh check). */
        fun weldCell(mesh: Mesh) = max(1e-30, 2.0 * mesh.bounds.radius) * 1e-6

        /** The cell that leaves about [faces] faces of [mesh]. */
        fun cellFor(mesh: Mesh, faces: Int): Double {
            var area = 0.0
            val v = mesh.vertices
            for (f in 0 until mesh.triangleCount) {
                val i = f * 9
                val ux = v.get(i + 3) - v.get(i); val uy = v.get(i + 4) - v.get(i + 1); val uz = v.get(i + 5) - v.get(i + 2)
                val wx = v.get(i + 6) - v.get(i); val wy = v.get(i + 7) - v.get(i + 1); val wz = v.get(i + 8) - v.get(i + 2)
                val x = (uy * wz - uz * wy).toDouble(); val y = (uz * wx - ux * wz).toDouble(); val z = (ux * wy - uy * wx).toDouble()
                area += sqrt(x * x + y * y + z * z) / 2
            }
            return max(weldCell(mesh), sqrt(2.4 * area / faces))
        }
    }
}

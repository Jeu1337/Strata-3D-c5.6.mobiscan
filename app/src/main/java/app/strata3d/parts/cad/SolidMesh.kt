package app.strata3d.parts.cad

import app.strata3d.diagnostics.LongIntMap
import app.strata3d.model.Mesh
import app.strata3d.parts.FaceGraph
import java.io.IOException
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * A mesh with shared corners, in millimetres: what the CAD formats store. [points] holds x, y, z per corner and
 * [faces] three corner numbers per triangle, wound so that the normals point outwards.
 */
class SolidMesh(val points: DoubleArray, val faces: IntArray) {
    val pointCount: Int get() = points.size / 3
    val faceCount: Int get() = faces.size / 3

    /**
     * Six times the enclosed volume, signed by the winding. An open mesh is closed towards [apex] for it, which has to
     * be the middle of its open edges then; for a closed one any place near the mesh gives the same result.
     */
    internal fun signedVolume6(apex: DoubleArray = points): Double {
        if (points.isEmpty()) return 0.0
        // Relative to a place on the mesh, so that a part far from the origin keeps its precision.
        val ox = apex[0]; val oy = apex[1]; val oz = apex[2]
        var sum = 0.0
        for (f in 0 until faceCount) {
            val a = faces[f * 3] * 3; val b = faces[f * 3 + 1] * 3; val c = faces[f * 3 + 2] * 3
            val ax = points[a] - ox; val ay = points[a + 1] - oy; val az = points[a + 2] - oz
            val bx = points[b] - ox; val by = points[b + 1] - oy; val bz = points[b + 2] - oz
            val cx = points[c] - ox; val cy = points[c + 1] - oy; val cz = points[c + 2] - oz
            sum += ax * (by * cz - bz * cy) + ay * (bz * cx - bx * cz) + az * (bx * cy - by * cx)
        }
        return sum
    }

    companion object {
        /** [mmPerUnit] turns the units of [mesh] into millimetres. Corners at the same place become one. */
        fun of(mesh: Mesh, mmPerUnit: Double, checkpoint: () -> Unit = {}): SolidMesh {
            if (!(mmPerUnit > 0) || mmPerUnit.isInfinite()) throw IOException("The model has no valid scale")
            val cell = FaceGraph.weldCell(mesh)
            val b = mesh.bounds
            val v = mesh.vertices
            val corners = mesh.triangleCount * 3
            val ids = LongIntMap(corners / 4)
            var points = DoubleArray(maxOf(48, corners / 2))
            val faces = IntArray(corners)
            for (c in 0 until corners) {
                val x = v.get(c * 3); val y = v.get(c * 3 + 1); val z = v.get(c * 3 + 2)
                val kx = floor((x - b.minX) / cell + 0.5).toLong() and MASK
                val ky = floor((y - b.minY) / cell + 0.5).toLong() and MASK
                val kz = floor((z - b.minZ) / cell + 0.5).toLong() and MASK
                val known = ids.size
                val id = ids.getOrAdd((kx shl 42) or (ky shl 21) or kz)
                if (id == known) {
                    if (id * 3 + 3 > points.size) points = points.copyOf(points.size * 2)
                    points[id * 3] = x * mmPerUnit; points[id * 3 + 1] = y * mmPerUnit; points[id * 3 + 2] = z * mmPerUnit
                }
                faces[c] = id
                if (c and 0xFFFF == 0) checkpoint()
            }
            var kept = 0
            for (f in 0 until mesh.triangleCount) {
                val i = faces[f * 3]; val j = faces[f * 3 + 1]; val k = faces[f * 3 + 2]
                if (i == j || j == k || k == i) continue
                faces[kept * 3] = i; faces[kept * 3 + 1] = j; faces[kept * 3 + 2] = k
                kept++
            }
            val solid = SolidMesh(points.copyOf(ids.size * 3), faces.copyOf(kept * 3))
            val apex = solid.alignNeighbours(checkpoint) ?: solid.points
            if (solid.signedVolume6(apex) < 0) for (f in 0 until solid.faceCount) solid.turn(f)
            return solid
        }

        private const val MASK = (1L shl 21) - 1
        private const val MANY = -2
    }

    private fun turn(f: Int) {
        val t = faces[f * 3 + 1]
        faces[f * 3 + 1] = faces[f * 3 + 2]
        faces[f * 3 + 2] = t
    }

    /**
     * Turns single triangles that face the other way than their neighbours, as scans have them: CAD programs take only a
     * consistent surface for a solid. In every connected piece the larger part by area decides.
     *
     * Returns the middle of the open edges, or null when there are none.
     */
    private fun alignNeighbours(checkpoint: () -> Unit): DoubleArray? {
        val edges = LongIntMap(faces.size / 2)
        val first = IntArray(faces.size)
        val second = IntArray(faces.size) { -1 }
        val edgeOf = IntArray(faces.size)
        for (slot in faces.indices) {
            if (slot and 0xFFFF == 0) checkpoint()
            val a = faces[slot]; val b = faces[nextSlot(slot)]
            val known = edges.size
            val e = edges.getOrAdd((minOf(a, b).toLong() shl 32) or maxOf(a, b).toLong())
            edgeOf[slot] = e
            if (e == known) first[e] = slot else second[e] = if (second[e] == -1) slot else MANY
        }
        val side = ByteArray(faceCount)    // 0 not visited, 1 as it is, -1 to be turned
        val queue = IntArray(faceCount)
        val normal = DoubleArray(3)
        for (seed in 0 until faceCount) {
            if (side[seed] != 0.toByte()) continue
            checkpoint()
            side[seed] = 1
            queue[0] = seed
            var end = 1
            var at = 0
            var balance = 0.0
            while (at < end) {
                val f = queue[at++]
                balance += side[f] * area(f, normal)
                for (k in 0 until 3) {
                    val slot = f * 3 + k
                    val e = edgeOf[slot]
                    if (second[e] < 0) continue
                    val other = if (first[e] == slot) second[e] else first[e]
                    val g = other / 3
                    if (side[g] != 0.toByte()) continue
                    // Neighbours run along their shared edge in opposite directions.
                    side[g] = if (faces[slot] != faces[other]) side[f] else (-side[f]).toByte()
                    queue[end++] = g
                }
            }
            val turned: Byte = if (balance >= 0) -1 else 1
            for (i in 0 until end) if (side[queue[i]] == turned) turn(queue[i])
        }
        val middle = DoubleArray(3)
        var open = 0
        for (e in 0 until edges.size) {
            if (second[e] != -1) continue
            open++
            for (corner in intArrayOf(faces[first[e]], faces[nextSlot(first[e])])) for (q in 0 until 3) middle[q] += points[corner * 3 + q]
        }
        if (open == 0) return null
        for (q in 0 until 3) middle[q] /= 2.0 * open
        return middle
    }

    private fun nextSlot(slot: Int) = if (slot % 3 == 2) slot - 2 else slot + 1

    private fun area(f: Int, scratch: DoubleArray): Double {
        val a = faces[f * 3] * 3; val b = faces[f * 3 + 1] * 3; val c = faces[f * 3 + 2] * 3
        for (q in 0 until 3) {
            val r = (q + 1) % 3; val t = (q + 2) % 3
            scratch[q] = (points[b + r] - points[a + r]) * (points[c + t] - points[a + t]) - (points[b + t] - points[a + t]) * (points[c + r] - points[a + r])
        }
        return sqrt(scratch[0] * scratch[0] + scratch[1] * scratch[1] + scratch[2] * scratch[2]) / 2
    }

    /** The unit normal of face [f] in [out], or false when the face has no area. */
    internal fun normal(f: Int, out: DoubleArray): Boolean {
        val a = faces[f * 3] * 3; val b = faces[f * 3 + 1] * 3; val c = faces[f * 3 + 2] * 3
        val ux = points[b] - points[a]; val uy = points[b + 1] - points[a + 1]; val uz = points[b + 2] - points[a + 2]
        val wx = points[c] - points[a]; val wy = points[c + 1] - points[a + 1]; val wz = points[c + 2] - points[a + 2]
        val x = uy * wz - uz * wy; val y = uz * wx - ux * wz; val z = ux * wy - uy * wx
        val length = sqrt(x * x + y * y + z * z)
        val longest = maxOf(ux * ux + uy * uy + uz * uz, wx * wx + wy * wy + wz * wz)
        if (!(length > 1e-9 * longest) || length == 0.0) return false
        out[0] = x / length; out[1] = y / length; out[2] = z / length
        return true
    }
}

package app.strata3d.parts

import app.strata3d.diagnostics.LongIntMap
import app.strata3d.model.Mesh
import app.strata3d.parts.cad.SolidMesh
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * A place where the surface of a scan is missing, in model units.
 *
 * @property centre the middle of its rim.
 * @property outward unit vector away from the part: a photo that fills the gap is taken from there.
 * @property width the largest distance across the rim.
 * @property rims the corners around it, x, y, z each; the last one joins the first. The first rim is the outer one, any
 *   others go round what stands in the gap, such as the end of a hole in a missing underside.
 */
class Gap internal constructor(
    val centre: Vec3, val outward: Vec3, val width: Double, val rims: List<FloatArray>,
    /** How far the surface at the rim runs along [outward]: 0 around a gap in a flat side, 1 at the end of a hole. */
    private val rise: Double,
) {
    internal fun with(more: Gap) = Gap(centre, outward, width, rims + more.rims, rise)

    /** It faces the ground: no photo reaches it while the part stands the way it was scanned. */
    val underneath: Boolean get() = outward.z < UNDERNEATH

    /** The rims as line segments (two points each), for drawing. */
    fun lines(): FloatArray {
        val out = FloatArray(rims.sumOf { it.size } * 2)
        var at = 0
        for (rim in rims) for (i in rim.indices step 3) {
            rim.copyInto(out, at, i, i + 3)
            val next = (i + 3) % rim.size
            rim.copyInto(out, at + 3, next, next + 3)
            at += 6
        }
        return out
    }

    /** Whether [other] is only the end of a hole that opens into this gap: in the same plane, inside, and facing back. */
    internal fun surrounds(other: Gap): Boolean {
        if (other.rise < 0.5 || (outward dot other.outward) > -0.5) return false
        val offset = other.centre - centre
        if (abs(offset dot outward) > other.width / 4) return false
        val (u, v) = outward.perpendiculars()
        val x = offset dot u; val y = offset dot v
        val rim = rims.first()
        fun flat(i: Int) = (Vec3(rim[i].toDouble(), rim[i + 1].toDouble(), rim[i + 2].toDouble()) - centre).let { (it dot u) to (it dot v) }
        var inside = false
        var (ax, ay) = flat(rim.size - 3)
        for (i in rim.indices step 3) {
            val (bx, by) = flat(i)
            if ((ay > y) != (by > y) && x < ax + (y - ay) / (by - ay) * (bx - ax)) inside = !inside
            ax = bx; ay = by
        }
        return inside
    }

    private companion object {
        /** 45° below the horizon. */
        const val UNDERNEATH = -0.707
    }
}

/** [gaps] are worth a photo, largest first and those [Gap.underneath] last; [small] counts the ones too small for that. */
class GapReport(val gaps: List<Gap>, val small: Int)

/**
 * Finds what the photos of a scan didn't show. The reconstruction leaves out every surface that no photo saw, so each
 * closed line of open edges is the rim of such a place. Pure, and it never changes the mesh.
 */
object GapFinder {
    /** Smaller gaps than this part of the model's diagonal are only counted. */
    const val MIN_WIDTH = 0.02

    fun find(mesh: Mesh, checkpoint: () -> Unit = {}): GapReport {
        val solid = SolidMesh.of(mesh, 1.0, checkpoint)
        val b = mesh.bounds
        val diagonal = Vec3((b.maxX - b.minX).toDouble(), (b.maxY - b.minY).toDouble(), (b.maxZ - b.minZ).toDouble()).length
        val all = ArrayList<Gap>()
        for (g in rims(solid, checkpoint).mapNotNull { gap(solid, it) }.sortedByDescending { it.width }) {
            val around = all.indexOfFirst { it.surrounds(g) }
            if (around < 0) all += g
            else all[around] = all[around].with(g)
        }
        val (large, small) = all.partition { it.width >= MIN_WIDTH * diagonal }
        return GapReport(large.sortedWith(compareBy<Gap> { it.underneath }.thenByDescending { it.width }), small.size)
    }

    /**
     * Every closed line of edges that belong to one face only. An edge is given by the slot of its face it starts at
     * there; the line runs the other way.
     */
    private fun rims(m: SolidMesh, checkpoint: () -> Unit): List<IntArray> {
        val faces = m.faces
        val edges = LongIntMap(faces.size / 2)
        val uses = IntArray(faces.size)
        val slotOf = IntArray(faces.size)
        for (slot in faces.indices) {
            if (slot and 0xFFFF == 0) checkpoint()
            val a = faces[slot]; val c = faces[next(slot)]
            val e = edges.getOrAdd((minOf(a, c).toLong() shl 32) or maxOf(a, c).toLong())
            uses[e]++
            slotOf[e] = slot
        }
        // A face runs along its rim with the gap on the right; turned round, the gap is on the left, and a loop seen
        // from outside goes counter-clockwise.
        val open = (0 until edges.size).filter { uses[it] == 1 }.map { slotOf[it] }.toIntArray()
        val from = IntArray(open.size) { faces[next(open[it])] }
        val to = IntArray(open.size) { faces[open[it]] }
        val order = open.indices.sortedBy { from[it] }
        val starts = order.map { from[it] }.toIntArray()
        val used = BooleanArray(open.size)

        fun leaving(corner: Int): Int {
            var at = starts.binarySearch(corner)
            if (at < 0) return -1
            while (at > 0 && starts[at - 1] == corner) at--
            while (at < starts.size && starts[at] == corner) {
                if (!used[order[at]]) return order[at]
                at++
            }
            return -1
        }

        val rims = ArrayList<IntArray>()
        val path = IntList()               // slots; the line reached the start of each
        val place = HashMap<Int, Int>()    // corner -> the slot on the path that leaves it
        for (first in open.indices) {
            if (used[first]) continue
            checkpoint()
            path.shrink(0); place.clear()
            var edge = first
            while (edge >= 0) {
                used[edge] = true
                place[from[edge]] = path.size
                path.add(open[edge])
                val back = place[to[edge]]
                if (back != null) {
                    // At a corner of the path again: what lies between is a rim of its own. Two gaps can touch in a corner.
                    if (path.size - back >= 3) rims += path.from(back)
                    for (i in back until path.size) place.remove(faces[next(path[i])])
                    path.shrink(back)
                }
                edge = leaving(to[edge])
            }
        }
        return rims
    }

    private fun gap(m: SolidMesh, rim: IntArray): Gap? {
        fun corner(slot: Int) = (m.faces[slot] * 3).let { Vec3(m.points[it], m.points[it + 1], m.points[it + 2]) }
        val points = Array(rim.size) { corner(next(rim[it])) }
        fun point(i: Int) = points[i % points.size]
        var centre = Vec3(0.0, 0.0, 0.0)
        var around = 0.0
        for (i in rim.indices) {
            val length = (point(i + 1) - point(i)).length
            centre += (point(i) + point(i + 1)) * (length / 2)
            around += length
        }
        if (!(around > 0)) return null
        centre *= 1 / around
        // Twice the area the rim encloses, pointing out of the part.
        var area = Vec3(0.0, 0.0, 0.0)
        for (i in rim.indices) area += (point(i) - centre) cross (point(i + 1) - centre)
        val outward = area.normalizedOrNull() ?: return null
        var rise = 0.0
        for (i in rim.indices) {
            val edge = point(i + 1) - point(i)
            val along = edge.normalizedOrNull() ?: continue
            val side = corner(next(next(rim[i]))) - point(i)
            val away = (side - along * (side dot along)).normalizedOrNull() ?: continue
            rise += edge.length * (away dot outward)
        }
        // Enough points for the width; a rim of thousands would take their square.
        val step = maxOf(1, rim.size / 200)
        var width2 = 0.0
        for (i in points.indices step step) for (j in i + step until points.size step step) {
            val d = points[i] - points[j]
            width2 = maxOf(width2, d dot d)
        }
        val line = FloatArray(points.size * 3)
        points.forEachIndexed { i, p -> p.toFloatArray().copyInto(line, i * 3) }
        return Gap(centre, outward, sqrt(width2), listOf(line), rise / around)
    }

    private fun next(slot: Int) = if (slot % 3 == 2) slot - 2 else slot + 1

    private class IntList {
        private var items = IntArray(64)
        var size = 0
            private set

        operator fun get(i: Int) = items[i]
        fun add(v: Int) { if (size == items.size) items = items.copyOf(size * 2); items[size++] = v }
        fun shrink(to: Int) { size = to }
        fun from(index: Int): IntArray = items.copyOfRange(index, size)
    }
}

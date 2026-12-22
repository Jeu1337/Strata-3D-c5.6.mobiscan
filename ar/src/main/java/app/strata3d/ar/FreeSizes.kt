package app.strata3d.ar

import kotlin.math.sqrt

/** A place in the room, in metres. */
data class RoomPoint(val x: Float, val y: Float, val z: Float) {
    fun distanceTo(o: RoomPoint): Float {
        val dx = x - o.x; val dy = y - o.y; val dz = z - o.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}

/**
 * Collects the place the phone aims at over several camera pictures, because a single one jumps by some millimetres.
 * The result is the middle value in each direction, which single wrong places don't move.
 */
class SteadyPoint(private val needed: Int = 15) {
    private val points = ArrayList<RoomPoint>()
    private var missed = 0

    /** Adds what the phone aims at now (null: nothing). Returns the place once there is enough. */
    fun add(p: RoomPoint?): RoomPoint? {
        if (p == null) { missed++; return null }
        // Aiming at something else by now: start again.
        if (points.isNotEmpty() && middle().distanceTo(p) > JUMP) points.clear()
        points += p
        return if (points.size >= needed) middle() else null
    }

    /** Nothing to aim at for too long. */
    val lost: Boolean get() = missed > needed

    private fun middle(): RoomPoint {
        fun of(axis: (RoomPoint) -> Float): Float {
            val s = points.map(axis).sorted()
            return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
        }
        return RoomPoint(of { it.x }, of { it.y }, of { it.z })
    }

    private companion object { const val JUMP = 0.03f }
}

/** Shows room points on the screen, with the camera's combined 4 × 4 [matrix] (projection × view, by columns). */
class ScreenView(private val matrix: FloatArray, private val width: Float, private val height: Float) {
    /** x and y in pixels, or null when the point is behind the camera. */
    fun place(p: RoomPoint): Pair<Float, Float>? {
        val x = matrix[0] * p.x + matrix[4] * p.y + matrix[8] * p.z + matrix[12]
        val y = matrix[1] * p.x + matrix[5] * p.y + matrix[9] * p.z + matrix[13]
        val w = matrix[3] * p.x + matrix[7] * p.y + matrix[11] * p.z + matrix[15]
        if (w < 0.01f) return null
        return (x / w + 1) / 2 * width to (1 - y / w) / 2 * height
    }
}

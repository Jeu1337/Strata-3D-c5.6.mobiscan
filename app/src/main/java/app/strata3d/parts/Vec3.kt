package app.strata3d.parts

import kotlin.math.abs
import kotlin.math.sqrt

/** A small double-precision vector for fitting (positions are in model units, directions are unit length). */
data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(f: Double) = Vec3(x * f, y * f, z * f)
    infix fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    val length: Double get() = sqrt(this dot this)
    val isFinite: Boolean get() = x.isFinite() && y.isFinite() && z.isFinite()

    /** Unit vector in the same direction, or null for a zero (or not finite) vector. */
    fun normalizedOrNull(): Vec3? = length.let { if (it > 1e-300 && it.isFinite()) this * (1.0 / it) else null }

    /** Two unit vectors that form a right-handed frame with this unit vector. */
    fun perpendiculars(): Pair<Vec3, Vec3> {
        val helper = if (abs(x) < 0.6) Vec3(1.0, 0.0, 0.0) else Vec3(0.0, 1.0, 0.0)
        val u = (this cross helper).normalizedOrNull()!!
        return u to (this cross u)
    }

    fun toFloatArray() = floatArrayOf(x.toFloat(), y.toFloat(), z.toFloat())

    companion object {
        fun of(p: FloatArray) = Vec3(p[0].toDouble(), p[1].toDouble(), p[2].toDouble())
    }
}

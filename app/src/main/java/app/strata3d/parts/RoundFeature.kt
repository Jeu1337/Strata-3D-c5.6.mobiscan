package app.strata3d.parts

import kotlin.math.abs
import kotlin.math.sqrt

enum class RoundKind { HOLE, SHAFT }

/** A cylindrical surface found in a model (all lengths in model units). */
data class RoundFeature(
    val kind: RoundKind,
    /** Centres of the two ends. For a blind hole [start] is the open end and [end] the bottom. */
    val start: Vec3,
    val end: Vec3,
    val radius: Double,
    /** How much of the full turn the surface covers, 0..1 (scans often miss a side). */
    val coverage: Double,
    /** RMS distance of the surface from the fitted cylinder. */
    val rms: Double,
    /** Open at both ends (holes only). */
    val through: Boolean,
) {
    val axis: Vec3 get() = (end - start).normalizedOrNull() ?: Vec3(0.0, 0.0, 1.0)
    val depth: Double get() = (end - start).length
    val diameter: Double get() = radius * 2
    internal val cylinder: Cylinder get() = Cylinder(axis, start, radius, if (kind == RoundKind.HOLE) -1 else 1)
}

/** A circle in space, for holes the detection misses: the user taps three points on the rim. */
data class Circle3(val center: Vec3, val normal: Vec3, val radius: Double) {
    companion object {
        /** The circle through three points, or null when they are (nearly) on one line. */
        fun through(a: Vec3, b: Vec3, c: Vec3): Circle3? {
            val ab = b - a
            val ac = c - a
            val n = ab cross ac
            val n2 = n dot n
            val longest = maxOf(ab dot ab, ac dot ac, (c - b).let { it dot it })
            if (!n2.isFinite() || n2 <= 1e-6 * longest * longest) return null
            val center = a + ((n cross ab) * (ac dot ac) + (ac cross n) * (ab dot ab)) * (1.0 / (2 * n2))
            val radius = (a - center).length
            return if (radius.isFinite()) Circle3(center, n * (1.0 / sqrt(n2)), radius) else null
        }
    }
}

internal fun coaxial(a: RoundFeature, b: RoundFeature): Boolean {
    if (abs(a.axis dot b.axis) < 0.98) return false
    val d = b.start - a.start
    return (d - a.axis * (d dot a.axis)).length < 0.35 * maxOf(a.radius, b.radius)
}

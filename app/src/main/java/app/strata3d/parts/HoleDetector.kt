package app.strata3d.parts

import app.strata3d.diagnostics.IntList
import app.strata3d.model.Mesh
import app.strata3d.render.Ray
import app.strata3d.render.Raycaster
import java.util.Random
import java.util.concurrent.CancellationException
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Finds round holes and shafts in a triangle mesh (pure JVM; unit-tested on exact and on noisy, scan-like models).
 *
 * 1. The search runs on simplified copies of the mesh ([FaceGraph]): a coarse one, where scan noise is averaged out,
 *    then a finer one for small holes. Its time therefore hardly grows with the size of the model.
 * 2. From seed faces spread over the model, patches of growing size are collected without crossing sharp edges.
 *    Patches that don't curve around one axis are dropped at once.
 * 3. On the others, pairs of faces propose cylinders: both normals of a cylinder point at its axis. The proposal most
 *    of the patch agrees with is kept, grows over neighbouring faces that lie on it, and is refitted.
 * 4. The cylinder is then fitted to the full mesh, which gives the exact size.
 * 5. Only surfaces that go most of the way round count, so rounded corners and slot ends are not taken for holes.
 */
object HoleDetector {

    private val LEVELS = intArrayOf(12_000, 60_000)
    private val PATCH_SIZES = intArrayOf(16, 64, 256)
    private const val MAX_SEEDS = 6000
    private const val PROPOSALS = 40
    private const val SCORE_SAMPLES = 64
    private const val FIT_FACES = 600
    private val COS_PATCH_EDGE = cos(Math.toRadians(50.0))
    private val COS_NORMAL = cos(Math.toRadians(32.0))
    private const val MAX_MISSES = 3
    private const val ANGLE_BINS = 36
    private const val MIN_COVERAGE = 0.65
    private val MAX_LEAN = sin(Math.toRadians(10.0))

    /** The features, holes first, then by size. [isCancelled] is polled and ends the search with a [CancellationException]. */
    fun detect(mesh: Mesh, isCancelled: () -> Boolean = { false }): List<RoundFeature> {
        if (mesh.triangleCount < 8) return emptyList()
        val found = ArrayList<RoundFeature>()
        for (level in LEVELS) {
            val exact = mesh.triangleCount <= level
            val cell = if (exact) FaceGraph.weldCell(mesh) else FaceGraph.cellFor(mesh, level)
            Search(mesh, cell, found) { if (isCancelled()) throw CancellationException("Hole detection cancelled") }.run()
            if (exact) break // Finer levels would be the same mesh again.
        }
        return found.sortedWith(compareBy({ it.kind }, { -it.radius }))
    }

    /** One pass over the simplified mesh; adds what it finds to [found]. */
    private class Search(
        private val mesh: Mesh, cell: Double, private val found: MutableList<RoundFeature>, private val checkpoint: () -> Unit,
    ) {
        private val g = FaceGraph(mesh, cell, checkpoint)
        private val minRadius = 0.002 * 2 * mesh.bounds.radius
        private val maxRadius = 0.5 * 2 * mesh.bounds.radius
        /** Slack along the axis when a cylinder found here is looked up in the full mesh. */
        private val slack = cell
        private val random = Random(7) // Fixed: the same model always gives the same result.
        private val claimed = BooleanArray(g.faceCount)
        /** How many failed cylinders each face was part of: long rounded edges would be tried again from every seed. */
        private val misses = ByteArray(g.faceCount)
        private val stamp = IntArray(g.faceCount)
        private var stampId = 0

        fun run() {
            if (g.faceCount < 8) return
            for (feature in found) claim(feature)
            val stride = max(1, g.faceCount / MAX_SEEDS)
            val seeds = min(g.faceCount, MAX_SEEDS)
            for (i in 0 until seeds) {
                if (i and 0x3F == 0) checkpoint()
                val seed = min(g.faceCount - 1, i * stride + random.nextInt(stride))
                for (size in PATCH_SIZES) {
                    if (claimed[seed] || misses[seed] >= MAX_MISSES) break
                    val patch = patch(seed, size)
                    if (patch.size < 6) break
                    if (curvesAroundAnAxis(patch)) {
                        val feature = propose(patch)?.let { grow(patch, it) }
                        if (feature != null) {
                            val twin = found.indexOfFirst { same(it, feature) }
                            if (twin < 0) found += feature else if (feature.coverage > found[twin].coverage) found[twin] = feature
                            claim(feature)
                            break
                        }
                    }
                    if (patch.size < size) break // The whole smooth area is used up: larger patches are the same.
                }
            }
        }

        /** Marks the faces of [feature], so it isn't found again. */
        private fun claim(feature: RoundFeature) {
            val c = feature.cylinder
            val from = -slack - 0.2 * feature.radius
            val to = feature.depth - from
            for (f in claimed.indices) {
                val h = (g.centroid(f) - feature.start) dot feature.axis
                if (h in from..to && fits(c, f, 0.2, 0.5)) claimed[f] = true
            }
        }

        private fun fits(c: Cylinder, f: Int, tolerance: Double, minCos: Double = COS_NORMAL) =
            c.fits(g.cx[f], g.cy[f], g.cz[f], g.nx[f], g.ny[f], g.nz[f], tolerance, minCos)

        /** Up to [size] connected faces around [seed], without crossing sharp edges. */
        private fun patch(seed: Int, size: Int): IntArray {
            val id = ++stampId
            val out = IntArray(size)
            var n = 0
            out[n++] = seed; stamp[seed] = id
            var head = 0
            while (head < n && n < size) {
                val f = out[head++]
                for (k in 0 until 3) {
                    val o = g.neighbour[f * 3 + k]
                    if (o < 0 || stamp[o] == id || claimed[o] || n >= size) continue
                    if (g.nx[f] * g.nx[o] + g.ny[f] * g.ny[o] + g.nz[f] * g.nz[o] < COS_PATCH_EDGE) continue
                    stamp[o] = id
                    out[n++] = o
                }
            }
            return if (n == size) out else out.copyOf(n)
        }

        /**
         * The normals of a cylinder lie in one plane and spread out in it. On a flat patch they hardly spread, and
         * noise or a ball spreads them the same in every direction.
         */
        private fun curvesAroundAnAxis(patch: IntArray): Boolean {
            var xx = 0.0; var yy = 0.0; var zz = 0.0; var xy = 0.0; var xz = 0.0; var yz = 0.0; var sum = 0.0
            for (f in patch) {
                val w = g.area[f]; val x = g.nx[f]; val y = g.ny[f]; val z = g.nz[f]
                xx += w * x * x; yy += w * y * y; zz += w * z * z; xy += w * x * y; xz += w * x * z; yz += w * y * z; sum += w
            }
            if (!(sum > 0)) return false
            // Eigenvalues of the symmetric matrix, in closed form.
            val q = (xx + yy + zz) / 3
            val p = sqrt(((xx - q) * (xx - q) + (yy - q) * (yy - q) + (zz - q) * (zz - q) + 2 * (xy * xy + xz * xz + yz * yz)) / 6)
            if (p <= 1e-12 * sum) return false
            val a = (xx - q) / p; val b = (yy - q) / p; val c = (zz - q) / p; val d = xy / p; val e = xz / p; val f = yz / p
            val phi = acos(((a * (b * c - f * f) - d * (d * c - f * e) + e * (d * f - b * e)) / 2).coerceIn(-1.0, 1.0)) / 3
            val largest = q + 2 * p * cos(phi)
            val smallest = q + 2 * p * cos(phi + 2 * PI / 3)
            val middle = 3 * q - largest - smallest
            return middle > 0.015 * sum && middle > 2.5 * smallest
        }

        private fun propose(patch: IntArray): Cylinder? {
            val sample = if (patch.size <= SCORE_SAMPLES) patch else IntArray(SCORE_SAMPLES) { patch[random.nextInt(patch.size)] }
            var best: Cylinder? = null
            var bestScore = 0.55 * sample.sumOf { g.area[it] }
            repeat(PROPOSALS) {
                val i = sample[random.nextInt(sample.size)]; val j = sample[random.nextInt(sample.size)]
                val c = Cylinder.through(g.centroid(i), g.normal(i), g.centroid(j), g.normal(j), minRadius, maxRadius) ?: return@repeat
                var score = 0.0
                for (f in sample) if (fits(c, f, 0.12)) score += g.area[f]
                if (score > bestScore) { bestScore = score; best = c }
            }
            return best
        }

        private fun grow(patch: IntArray, start: Cylinder): RoundFeature? {
            var c = start
            var faces = IntArray(0)
            for (pass in 0 until 4) {
                faces = flood(patch, c, if (pass < 2) 0.15 else 0.10)
                if (faces.size < 6) return null
                // Early out: a surface that has hardly grown round by now is a fillet or a bulge.
                if (pass > 0 && coverage(faces, c) < 0.6 * MIN_COVERAGE) return miss(faces)
                c = samples(faces).fit(c, rounds = 4, minRadius, maxRadius) ?: return miss(faces)
            }
            var low = Double.POSITIVE_INFINITY; var high = Double.NEGATIVE_INFINITY
            for (f in faces) for (k in 0 until 3) {
                val v = g.corner[f * 3 + k]
                val h = (Vec3(g.px[v], g.py[v], g.pz[v]) - c.point) dot c.axis
                low = min(low, h); high = max(high, h)
            }
            return measure(c, low - slack, high + slack) ?: miss(faces)
        }

        private fun miss(faces: IntArray): RoundFeature? {
            for (f in faces) if (misses[f] < MAX_MISSES) misses[f]++
            return null
        }

        /** Every face connected to the patch that lies on [c]; single bad faces (scan noise) are stepped over. */
        private fun flood(patch: IntArray, c: Cylinder, tolerance: Double): IntArray {
            val id = ++stampId
            val on = IntList(64)
            for (f in patch) if (!claimed[f] && fits(c, f, tolerance)) { stamp[f] = id; on.add(f) }
            var head = 0
            while (head < on.size) {
                val f = on[head++]
                for (k in 0 until 3) {
                    val o = g.neighbour[f * 3 + k]
                    if (o < 0 || claimed[o] || stamp[o] == id) continue
                    stamp[o] = id
                    if (fits(c, o, tolerance)) { on.add(o); continue }
                    for (m in 0 until 3) {
                        val p = g.neighbour[o * 3 + m]
                        if (p >= 0 && !claimed[p] && stamp[p] != id && fits(c, p, tolerance)) { stamp[p] = id; on.add(p) }
                    }
                }
            }
            return on.toSortedArray()
        }

        private fun coverage(faces: IntArray, c: Cylinder): Double {
            val turn = Turn(c)
            for (f in faces) {
                val i = g.corner[f * 3]; val j = g.corner[f * 3 + 1]; val k = g.corner[f * 3 + 2]
                turn.add(
                    Vec3(g.px[i], g.py[i], g.pz[i]), Vec3(g.px[j], g.py[j], g.pz[j]), Vec3(g.px[k], g.py[k], g.pz[k]), g.normal(f), g.area[f],
                )
            }
            return turn.coverage
        }

        private fun samples(faces: IntArray): SurfaceSamples {
            val stride = max(1, faces.size / FIT_FACES)
            val out = SurfaceSamples(faces.size / stride + 1)
            for (i in faces.indices step stride) {
                val f = faces[i]
                val s = out.add(g.nx[f], g.ny[f], g.nz[f], g.area[f])
                for (k in 0 until 3) { val v = g.corner[f * 3 + k]; out.set(s, k, g.px[v], g.py[v], g.pz[v]) }
            }
            return out
        }

        /** The feature on the full mesh near [coarse], between the heights [low] and [high] along its axis. */
        private fun measure(coarse: Cylinder, low: Double, high: Double): RoundFeature? {
            var c = coarse
            var on = SurfaceSamples(0)
            for (pass in 0 until 2) {
                on = fullSamples(c, low, high, minCos = if (pass == 0) 0.5 else 0.7)
                if (on.faces < 6) return null
                c = on.fit(c, rounds = 6, minRadius, maxRadius) ?: return null
            }
            return describe(on, c)
        }

        private fun fullSamples(c: Cylinder, low: Double, high: Double, minCos: Double): SurfaceSamples {
            val out = SurfaceSamples(256)
            val v = mesh.vertices
            val turn = if (g.flipped) -1.0 else 1.0
            val reach = 1.15 * c.radius
            for (f in 0 until mesh.triangleCount) {
                val i = f * 9
                val ax = v.get(i).toDouble(); val ay = v.get(i + 1).toDouble(); val az = v.get(i + 2).toDouble()
                val bx = v.get(i + 3).toDouble(); val by = v.get(i + 4).toDouble(); val bz = v.get(i + 5).toDouble()
                val dx = v.get(i + 6).toDouble(); val dy = v.get(i + 7).toDouble(); val dz = v.get(i + 8).toDouble()
                val mx = (ax + bx + dx) / 3 - c.point.x; val my = (ay + by + dy) / 3 - c.point.y; val mz = (az + bz + dz) / 3 - c.point.z
                val h = mx * c.axis.x + my * c.axis.y + mz * c.axis.z
                if (h < low || h > high || mx * mx + my * my + mz * mz - h * h > reach * reach) continue
                val ux = bx - ax; val uy = by - ay; val uz = bz - az
                val wx = dx - ax; val wy = dy - ay; val wz = dz - az
                val nx = uy * wz - uz * wy; val ny = uz * wx - ux * wz; val nz = ux * wy - uy * wx
                val len = sqrt(nx * nx + ny * ny + nz * nz) * turn
                if (len == 0.0) continue
                // Looser than in the search: these normals still have all the scan noise in them.
                if (!c.fits(mx + c.point.x, my + c.point.y, mz + c.point.z, nx / len, ny / len, nz / len, 0.12, minCos)) continue
                val s = out.add(nx / len, ny / len, nz / len, abs(len) / 2)
                out.set(s, 0, ax, ay, az); out.set(s, 1, bx, by, bz); out.set(s, 2, dx, dy, dz)
            }
            return out
        }

        private fun describe(on: SurfaceSamples, c: Cylinder): RoundFeature? {
            val turn = Turn(c)
            val heights = DoubleArray(on.faces * 3)
            var area = 0.0; var squares = 0.0
            for (f in 0 until on.faces) {
                for (k in 0 until 3) {
                    val q = on.corner(f, k) - c.point
                    val h = q dot c.axis
                    heights[f * 3 + k] = h
                    val e = (q - c.axis * h).length - c.radius
                    squares += e * e * on.area(f) / 3
                }
                area += on.area(f)
                turn.add(on.corner(f, 0), on.corner(f, 1), on.corner(f, 2), on.normal(f), on.area(f))
            }
            val coverage = turn.coverage
            val rms = sqrt(squares / area)
            heights.sort()
            val trim = heights.size / 100
            val low = heights[trim]; val high = heights[heights.size - 1 - trim]
            val height = high - low
            if (coverage < MIN_COVERAGE || rms > 0.09 * c.radius) return null
            if (height < 0.1 * c.radius || (height < 0.3 * c.radius && coverage < 0.85)) return null
            // Mostly there, not just a few scattered faces that happen to fit.
            if (area < 0.45 * coverage * 2 * PI * c.radius * height) return null
            if (tapers(on, c, (low + high) / 2)) return null

            val a = c.point + c.axis * low
            val b = c.point + c.axis * high
            if (c.side > 0) return RoundFeature(RoundKind.SHAFT, a, b, c.radius, coverage, rms, through = false)

            // Look along the axis from the middle: a bottom close behind the wall's end closes the hole there.
            val middle = (a + b) * 0.5
            val up = bottom(middle, c.axis, height / 2 + c.radius)
            val down = bottom(middle, c.axis * -1.0, height / 2 + c.radius)
            return when {
                up != null && down == null -> RoundFeature(RoundKind.HOLE, a, middle + c.axis * up, c.radius, coverage, rms, false)
                down != null && up == null -> RoundFeature(RoundKind.HOLE, b, middle - c.axis * down, c.radius, coverage, rms, false)
                else -> RoundFeature(RoundKind.HOLE, a, b, c.radius, coverage, rms, through = up == null)
            }
        }

        /** Whether the surface leans over towards its ends, as a ball or a cone does (a casting's slight draft is fine). */
        private fun tapers(on: SurfaceSamples, c: Cylinder, middle: Double): Boolean {
            val lean = DoubleArray(2); val area = DoubleArray(2)
            for (f in 0 until on.faces) {
                val h = ((on.corner(f, 0) + on.corner(f, 1) + on.corner(f, 2)) * (1.0 / 3) - c.point) dot c.axis
                val half = if (h > middle) 1 else 0
                lean[half] += on.area(f) * (on.normal(f) dot c.axis); area[half] += on.area(f)
            }
            return (0..1).any { abs(lean[it]) > MAX_LEAN * area[it] }
        }

        /** How far the first surface is from [from] towards [direction], if it is within [reach]. */
        private fun bottom(from: Vec3, direction: Vec3, reach: Double): Double? {
            val ray = Ray(
                from.x.toFloat(), from.y.toFloat(), from.z.toFloat(),
                direction.x.toFloat(), direction.y.toFloat(), direction.z.toFloat(),
            )
            return Raycaster.intersect(mesh, ray)?.distance?.toDouble()?.takeIf { it < reach }
        }
    }

    private fun same(a: RoundFeature, b: RoundFeature): Boolean {
        if (a.kind != b.kind || !coaxial(a, b) || abs(a.radius - b.radius) > 0.12 * max(a.radius, b.radius)) return false
        val t0 = (b.start - a.start) dot a.axis
        val t1 = (b.end - a.start) dot a.axis
        return min(t0, t1) < a.depth && max(t0, t1) > 0
    }

    /**
     * How far round a cylinder its faces go. A direction only counts when the faces there also look straight at the
     * axis on average: the flat sides of a square bar touch the circle inside it, but turn away from it quickly.
     */
    private class Turn(private val c: Cylinder) {
        private val u = c.axis.perpendiculars().first
        private val v = c.axis cross u
        private val area = DoubleArray(ANGLE_BINS)
        private val skew = DoubleArray(ANGLE_BINS)

        val coverage: Double get() = (0 until ANGLE_BINS).count { area[it] > 0 && abs(skew[it]) < MAX_SKEW * area[it] } / ANGLE_BINS.toDouble()

        fun add(p0: Vec3, p1: Vec3, p2: Vec3, normal: Vec3, weight: Double) {
            val a0 = angle(p0)
            // The short way round to the other two corners.
            val d1 = shortTurn(angle(p1) - a0); val d2 = shortTurn(angle(p2) - a0)
            val from = min(0.0, min(d1, d2)); val span = max(0.0, max(d1, d2)) - from
            if (span > MAX_FACE_TURN) return
            val middle = angle((p0 + p1 + p2) * (1.0 / 3))
            val tangential = (normal dot v) * cos(middle) - (normal dot u) * sin(middle)
            val steps = (span / (2 * PI) * ANGLE_BINS * 2).toInt() + 1
            var last = -1
            for (s in 0..steps) {
                val turn = (a0 + from + span * s / steps) / (2 * PI)
                val bin = (((turn % 1.0) + 1.0) % 1.0 * ANGLE_BINS).toInt().coerceIn(0, ANGLE_BINS - 1)
                if (bin == last) continue
                last = bin
                area[bin] += weight; skew[bin] += weight * tangential
            }
        }

        private fun angle(p: Vec3): Double = (p - c.point).let { atan2(it dot v, it dot u) }

        private fun shortTurn(a: Double) = if (a > PI) a - 2 * PI else if (a < -PI) a + 2 * PI else a

        private companion object {
            val MAX_SKEW = sin(Math.toRadians(14.0))
            /** An eight-sided hole still counts as round; one with fewer sides is a socket. */
            val MAX_FACE_TURN = Math.toRadians(47.0)
        }
    }
}

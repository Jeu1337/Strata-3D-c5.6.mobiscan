package app.strata3d.measure

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Looks for a card anywhere in a photo. It collects the longest straight edges of a small copy of the photo and tries
 * the rectangles they form: one with the proportions of a card, seen from the camera's angle, edges all around and round
 * corners.
 */
object CardFinder {
    fun find(image: GrayImage, guess: LensGuess, cancelled: () -> Boolean = { false }): FoundCard? {
        val factor = max(1, (max(image.width, image.height) / WORK_SIZE).roundToInt())
        val small = image.reduced(factor)
        // The middle of a small pixel lies between the pixels it replaces.
        val offset = (factor - 1) / 2.0
        val lens = PhotoLens(guess.lens.focal / factor, (guess.lens.cx - offset) / factor, (guess.lens.cy - offset) / factor)
        val slopes = Slopes(small)
        var best: FoundCard? = null
        for (corners in rectangles(slopes, strongestLines(slopes), lens, cancelled)) {
            if (cancelled()) return null
            val card = CardFit.fit(image, corners.map { Pixel(it.x * factor + offset, it.y * factor + offset) }, guess) ?: continue
            // Boxes, plates and windows can have the shape of a card, but not its round corners. A wrong one would give wrong
            // sizes without a warning; for a card that isn't found, the user can still drag the outline.
            if (card.roundCorners < ROUND_CORNERS || card.roundCorners <= (best?.roundCorners ?: 0)) continue
            best = card
            if (card.roundCorners == 4) break
        }
        return best
    }

    /** Strength and direction (across the edge, 0..π) of the change of brightness at every pixel. */
    private class Slopes(image: GrayImage) {
        val width = image.width; val height = image.height
        val strength = FloatArray(width * height)
        val angle = FloatArray(width * height)
        val weakest: Float

        init {
            for (y in 1 until height - 1) for (x in 1 until width - 1) {
                val dx = (image[x + 1, y - 1] + 2 * image[x + 1, y] + image[x + 1, y + 1] - image[x - 1, y - 1] - 2 * image[x - 1, y] - image[x - 1, y + 1]) / 8f
                val dy = (image[x - 1, y + 1] + 2 * image[x, y + 1] + image[x + 1, y + 1] - image[x - 1, y - 1] - 2 * image[x, y - 1] - image[x + 1, y - 1]) / 8f
                strength[y * width + x] = hypot(dx, dy)
                angle[y * width + x] = ((atan2(dy, dx) + 2 * PI) % PI).toFloat()
            }
            // About a tenth of the photo counts as edge, but never plain grain.
            val sorted = strength.copyOf().also { it.sort() }
            weakest = max(sorted[(sorted.size * 0.9).toInt()], 3f)
        }
    }

    /** All points with x·cos + y·sin = rho. */
    private class Straight(val theta: Double, val rho: Double) {
        val c = cos(theta); val s = sin(theta)
        fun crossing(o: Straight): Pixel? {
            val d = c * o.s - s * o.c
            return if (abs(d) < 0.2) null else Pixel((rho * o.s - s * o.rho) / d, (c * o.rho - rho * o.c) / d)
        }
    }

    private fun strongestLines(e: Slopes): List<Straight> {
        val reach = hypot(e.width.toDouble(), e.height.toDouble()).toInt() + 2
        val rhos = 2 * reach + 1
        val votes = FloatArray(ANGLES * rhos)
        val c = DoubleArray(ANGLES) { cos(it * PI / ANGLES) }; val s = DoubleArray(ANGLES) { sin(it * PI / ANGLES) }
        for (y in 1 until e.height - 1) for (x in 1 until e.width - 1) {
            val g = e.strength[y * e.width + x]
            if (g < e.weakest) continue
            val weight = min(g, 3 * e.weakest) / (3 * e.weakest)
            val middle = (e.angle[y * e.width + x] / PI * ANGLES).roundToInt()
            for (d in -SPREAD..SPREAD) {
                val a = Math.floorMod(middle + d, ANGLES)
                // Shared between the two nearest lines, so that no line loses half of its pixels to the next one.
                val rho = x * c[a] + y * s[a] + reach
                val r = rho.toInt()
                val part = (rho - r).toFloat()
                votes[a * rhos + r] += weight * (1 - part)
                votes[a * rhos + r + 1] += weight * part
            }
        }
        val smallest = 0.025f * max(e.width, e.height)
        val out = ArrayList<Straight>()
        while (out.size < LINES) {
            var best = 0
            for (i in votes.indices) if (votes[i] > votes[best]) best = i
            if (votes[best] < smallest) break
            val a = best / rhos; val r = best % rhos
            out += Straight(a * PI / ANGLES, (r - reach).toDouble())
            // The same line again, a little turned or shifted. Past 180° it continues with the opposite sign.
            for (da in -4..4) for (dr in -3..3) {
                val a2 = a + da
                val flipped = a2 < 0 || a2 >= ANGLES
                val r2 = (if (flipped) 2 * reach - r else r) + dr
                if (r2 in 0 until rhos) votes[Math.floorMod(a2, ANGLES) * rhos + r2] = 0f
            }
        }
        return out
    }

    /** Four-sided shapes that could be a card, the best one first. */
    private fun rectangles(e: Slopes, lines: List<Straight>, lens: PhotoLens, cancelled: () -> Boolean): List<List<Pixel>> {
        class Pair2(val a: Straight, val b: Straight, val theta: Double)
        fun apart(a: Double, b: Double) = abs(a - b).let { min(it, PI - it) }
        val smallest = 0.04 * max(e.width, e.height)
        val pairs = ArrayList<Pair2>()
        for (i in lines.indices) for (k in 0 until i) {
            val a = lines[i]; val b = lines[k]
            if (apart(a.theta, b.theta) > Math.toRadians(20.0)) continue
            val rho = if (abs(a.theta - b.theta) > PI / 2) -b.rho else b.rho
            if (abs(a.rho - rho) < smallest) continue
            pairs += Pair2(a, b, a.theta)
        }
        val scored = ArrayList<kotlin.Pair<Double, List<Pixel>>>()
        for (i in pairs.indices) {
            if (cancelled()) return emptyList()
            for (k in 0 until i) {
                val p = pairs[i]; val q = pairs[k]
                if (apart(p.theta, q.theta) < Math.toRadians(55.0)) continue
                val corners = listOf(p.a.crossing(q.a), p.a.crossing(q.b), p.b.crossing(q.b), p.b.crossing(q.a))
                if (corners.any { it == null || it.x < 0 || it.y < 0 || it.x > e.width - 1 || it.y > e.height - 1 }) continue
                val c = corners.filterNotNull()
                val misfit = min(CardPose.misfit(c, lens, Card.WIDTH, Card.HEIGHT), CardPose.misfit(c.drop(1) + c.first(), lens, Card.WIDTH, Card.HEIGHT))
                if (misfit > WORST_SHAPE) continue
                val sides = (0..3).map { support(e, c[it], c[(it + 1) % 4]) }
                if (sides.min() < 0.4) continue
                scored += (sides.average() + 0.5 * sides.min() - 2 * misfit) to c
            }
        }
        scored.sortByDescending { it.first }
        // Without the ones that are nearly the same as a better one.
        val out = ArrayList<List<Pixel>>()
        for ((_, c) in scored) {
            val middle = Pixel(c.sumOf { it.x } / 4, c.sumOf { it.y } / 4)
            val same = out.any { o ->
                (Pixel(o.sumOf { it.x } / 4, o.sumOf { it.y } / 4) - middle).length < 4 && abs((o[0] - o[2]).length - (c[0] - c[2]).length) < 8
            }
            if (!same) out += c
            if (out.size == ATTEMPTS) break
        }
        return out
    }

    /** The share of the side that lies on an edge of the photo running in its direction. */
    private fun support(e: Slopes, a: Pixel, b: Pixel): Double {
        val d = b - a
        val normal = (atan2(d.x, -d.y) + 2 * PI) % PI
        var hits = 0
        for (i in 0 until CHECKS) {
            val p = a + d * (0.1 + 0.8 * i / (CHECKS - 1))
            var hit = false
            for (o in -2..2) {
                val x = (p.x - o * d.y / d.length).roundToInt(); val y = (p.y + o * d.x / d.length).roundToInt()
                if (x !in 1 until e.width - 1 || y !in 1 until e.height - 1) continue
                val k = y * e.width + x
                val off = abs(e.angle[k] - normal).let { min(it, PI - it) }
                if (e.strength[k] >= 0.6f * e.weakest && off < Math.toRadians(20.0)) { hit = true; break }
            }
            if (hit) hits++
        }
        return hits.toDouble() / CHECKS
    }

    private const val WORK_SIZE = 640.0
    private const val ANGLES = 180
    private const val SPREAD = 3
    private const val LINES = 60
    private const val CHECKS = 40
    private const val ATTEMPTS = 20
    private const val ROUND_CORNERS = 3
    private const val WORST_SHAPE = 0.1
}

package app.strata3d.measure

import app.strata3d.parts.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** A bank card, identity card or driving licence: the ID-1 format of ISO/IEC 7810, in mm. */
object Card {
    const val WIDTH = 85.60
    const val HEIGHT = 53.98
    /** Radius of the corners (2.88 to 3.48 allowed): the outline is only straight away from them. */
    const val CORNER = 3.48
    /** Cards may be about this much larger or smaller, as a share. */
    const val TOLERANCE = 0.0015
}

/** What is known about the lens before the card is found, with its uncertainty as a share of the focal length. */
class LensGuess(val lens: PhotoLens, val focalUncertainty: Double)

/**
 * A card found in a photo. [pose] is the camera's place, [rms] the mean distance between the outline and the edges in
 * the photo in pixels, [support] the share of the outline (0..1, on its worst side) where the photo has an edge.
 * [roundCorners] of its four corners look round as those of a card.
 */
class FoundCard internal constructor(
    val pose: CardPose, val rms: Double, val support: Double, val roundCorners: Int, private val covariance: Array<DoubleArray>,
) {

    /** The four corners in the photo, as if they weren't rounded. */
    val corners: List<Pixel> = CORNERS.map { pose.toPhoto(it)!! }

    /**
     * The distance in mm between what two pixels show, [height] mm above the card. The pixels are taken as exact to
     * [pixelError] pixels.
     */
    fun distance(a: Pixel, b: Pixel, height: Double = 0.0, pixelError: Double = SNAPPED): Length? {
        fun of(pose: CardPose, p: Pixel, q: Pixel): Double? {
            return (pose.toPlane(p, height) ?: return null).distanceTo(pose.toPlane(q, height) ?: return null)
        }
        val mm = of(pose, a, b) ?: return null
        // How the distance follows each unknown of the camera's place, and each pixel.
        val slope = DoubleArray(PoseSteps.COUNT) { i -> ((of(PoseSteps.moved(pose, i, 1.0), a, b) ?: mm) - (of(PoseSteps.moved(pose, i, -1.0), a, b) ?: mm)) / 2 }
        var variance = 0.0
        for (i in slope.indices) for (k in slope.indices) variance += slope[i] * covariance[i][k] * slope[k]
        for (d in listOf(Pixel(1.0, 0.0), Pixel(0.0, 1.0))) {
            variance += sq(((of(pose, a + d, b) ?: mm) - mm) * pixelError) + sq(((of(pose, a, b + d) ?: mm) - mm) * pixelError)
        }
        return Length(mm, uncertainty(mm, sqrt(max(variance, 0.0))))
    }

    /** The diameter of a circle of [radius] mm around [centre], which was found to [pixelError] pixels. */
    fun diameter(centre: PlanePoint, radius: Double, height: Double = 0.0, pixelError: Double = 0.2): Length? {
        fun end(x: Double, y: Double) = pose.toPhoto(PlanePoint(centre.x + x, centre.y + y), height)
        val across = distance(end(-radius, 0.0) ?: return null, end(radius, 0.0) ?: return null, height, pixelError) ?: return null
        val along = distance(end(0.0, -radius) ?: return null, end(0.0, radius) ?: return null, height, pixelError) ?: return null
        return Length(2 * radius, max(across.plusMinus, along.plusMinus))
    }

    companion object {
        /** A place that was moved onto an edge in the photo, and one that was only tapped, in pixels. */
        const val SNAPPED = 0.5
        const val TAPPED = 2.0
        /** What the fit can't see: a lens that bends straight lines a little, edges with a chamfer, a worn card. */
        const val LENS_ERROR = 0.002
        const val EDGE_ERROR_MM = 0.05

        internal val CORNERS = listOf(
            PlanePoint(-Card.WIDTH / 2, -Card.HEIGHT / 2), PlanePoint(Card.WIDTH / 2, -Card.HEIGHT / 2),
            PlanePoint(Card.WIDTH / 2, Card.HEIGHT / 2), PlanePoint(-Card.WIDTH / 2, Card.HEIGHT / 2),
        )

        private fun sq(v: Double) = v * v

        /** Twice the standard deviation: about 95 of 100 sizes are closer than this if the photo was taken as intended. */
        private fun uncertainty(mm: Double, sigma: Double) = 2 * sqrt(sq(sigma) + sq(mm * Card.TOLERANCE / 2) + sq(mm * LENS_ERROR) + sq(EDGE_ERROR_MM))
    }
}

/** A size in [mm], give or take [plusMinus]. */
data class Length(val mm: Double, val plusMinus: Double)

/** The unknowns of the camera's place as small steps, all of about the same effect in the photo. */
internal object PoseSteps {
    const val COUNT = 9
    private const val TURN = 1e-4
    private const val FOCAL = 1e-3
    private const val MIDDLE = 1.0

    /** [pose] moved by [amount] steps of unknown [i]: three turns, three shifts, focal length, middle of the picture. */
    fun moved(pose: CardPose, i: Int, amount: Double) = moved(pose, DoubleArray(COUNT).also { it[i] = amount })

    fun moved(pose: CardPose, by: DoubleArray): CardPose {
        val shift = pose.centre.z * TURN
        return CardPose(
            PhotoLens(pose.lens.focal * exp(by[6] * FOCAL), pose.lens.cx + by[7] * MIDDLE, pose.lens.cy + by[8] * MIDDLE),
            Rotation.around(Vec3(by[0], by[1], by[2]) * TURN) * pose.rotation,
            pose.centre + Vec3(by[3], by[4], by[5]) * shift,
        )
    }

    /** How many steps [pose] is away from the first [guess] of the lens, and how many are likely. */
    fun priors(pose: CardPose, guess: LensGuess, imageSize: Int) = listOf(
        Triple(6, ln(pose.lens.focal / guess.lens.focal) / FOCAL, guess.focalUncertainty / FOCAL),
        Triple(7, (pose.lens.cx - guess.lens.cx) / MIDDLE, imageSize * CENTRE_UNCERTAINTY / MIDDLE),
        Triple(8, (pose.lens.cy - guess.lens.cy) / MIDDLE, imageSize * CENTRE_UNCERTAINTY / MIDDLE),
    )

    private const val CENTRE_UNCERTAINTY = 0.005
}

/**
 * Finds the exact place of a card from a rough outline. Every side is fitted to the edges in the photo along its straight
 * part, then the camera's place is computed from all sides at once with the card's known size. That is far steadier than
 * using the four corners, which are round and can't be seen.
 */
object CardFit {
    /** [outline] are the four corners in order around the card. Null when there is no card along it. */
    fun fit(image: GrayImage, outline: List<Pixel>, guess: LensGuess): FoundCard? {
        // The outline may start with a long or a short side.
        val turned = listOf(outline, outline.drop(1) + outline.first())
        return turned.sortedBy { CardPose.misfit(it, guess.lens, Card.WIDTH, Card.HEIGHT) }
            .firstNotNullOfOrNull { fitTurned(image, it, guess) }
    }

    private fun fitTurned(image: GrayImage, outline: List<Pixel>, guess: LensGuess): FoundCard? {
        if (signedArea(outline) <= 0) return fitTurned(image, outline.reversed().let { it.drop(1) + it.first() }.takeIf { signedArea(it) > 0 } ?: return null, guess)
        var pose = CardPose.ofCorners(outline, guess.lens, Card.WIDTH, Card.HEIGHT) ?: return null
        val size = (0..3).minOf { (outline[it] - outline[(it + 1) % 4]).length }
        if (size < SMALLEST) return null
        var sides = List(4) { Side(outline[it], outline[(it + 1) % 4]) }
        var reach = max(size * FIRST_REACH, 6.0)
        var edges = emptyList<Line>()
        repeat(ROUNDS) { round ->
            // A line printed on the card can be stronger than its border. The border is the one with a card's proportions.
            edges = if (round == 0) bestCard(sides.map { lines(image, it, reach, 4) }, guess) ?: return null
            else sides.map { lines(image, it, reach, 1).firstOrNull() ?: return null }
            pose = refine(pose, edges, guess, image) ?: return null
            sides = sidesOf(pose) ?: return null
            reach = max(reach * 0.35, 4.0)
        }
        val residuals = residuals(pose, edges) ?: return null
        val rms = sqrt(residuals.sumOf { it * it } / residuals.size)
        val support = edges.minOf { it.points.size.toDouble() / SAMPLES }
        if (support < SUPPORT || rms > max(WORST_RMS, size * 0.002)) return null
        // Neighbouring samples see the same grain, so they count as fewer than they are.
        val sigma = max(rms, 0.1) * CORRELATION
        val normal = normal(pose, edges, guess, image, sigma) ?: return null
        return FoundCard(pose, rms, support, roundCorners(image, pose), LinearSolver.inverse(normal.first) ?: return null)
    }

    /**
     * Follows the rounding of every corner. On the diagonal it ends 1.3 mm before a sharp corner would, and all along it the
     * strongest edge has to lie on it, with the card always on the darker or always on the brighter side.
     */
    private fun roundCorners(image: GrayImage, pose: CardPose): Int = FoundCard.CORNERS.count { c ->
        val sharp = pose.toPhoto(c) ?: return@count false
        val middle = PlanePoint(c.x - ROUND * sign(c.x), c.y - ROUND * sign(c.y))
        fun rim(angle: Double, radius: Double) = pose.toPhoto(PlanePoint(middle.x + radius * cos(angle) * sign(c.x), middle.y + radius * sin(angle) * sign(c.y)))
        val gap = (sharp - (rim(PI / 4, ROUND) ?: return@count false)).length
        if (gap < CLEAR_GAP || !image.contains(sharp)) return@count false
        val steps = CORNER_ANGLES.map { degrees ->
            val on = rim(Math.toRadians(degrees), ROUND) ?: return@count false
            val out = (rim(Math.toRadians(degrees), ROUND * 1.2) ?: return@count false) - on
            val edge = EdgeScan.along(image, on, out * (1 / out.length), max(gap * 1.8, 3.0), halfWidth = 1).maxByOrNull { abs(it.step) }
            if (edge != null && abs(edge.offset) < gap / 2) edge.step else 0.0
        }
        steps[CORNER_ANGLES.size / 2] != 0.0 && max(steps.count { it > 0 }, steps.count { it < 0 }) >= CORNER_ANGLES.size - 1
    }

    private class Side(val from: Pixel, val to: Pixel)
    /** The places in the photo that lie on one straight line from [from] to [to]. */
    private class Line(val points: List<Pixel>, val from: Pixel, val to: Pixel)

    /** One line for each side, so that they enclose something with the shape of a card and as many edges as possible. */
    private fun bestCard(choices: List<List<Line>>, guess: LensGuess): List<Line>? {
        var best: List<Line>? = null
        var bestScore = 0.0
        for (a in choices[0]) for (b in choices[1]) for (c in choices[2]) for (d in choices[3]) {
            val sides = listOf(a, b, c, d)
            val corners = List(4) { crossing(sides[(it + 3) % 4], sides[it]) }
            if (corners.any { it == null }) continue
            val misfit = CardPose.misfit(corners.filterNotNull(), guess.lens, Card.WIDTH, Card.HEIGHT)
            val score = sides.sumOf { it.points.size }.toDouble() / (4 * SAMPLES) * exp(-(misfit / SHAPE) * (misfit / SHAPE) / 2)
            if (score > bestScore) { bestScore = score; best = sides }
        }
        return best
    }

    private fun crossing(p: Line, q: Line): Pixel? {
        val a = p.to - p.from; val b = q.to - q.from
        val d = a.x * b.y - a.y * b.x
        if (abs(d) < 1e-9 * a.length * b.length) return null
        val t = ((q.from.x - p.from.x) * b.y - (q.from.y - p.from.y) * b.x) / d
        return p.from + a * t
    }

    private fun signedArea(c: List<Pixel>) = (0..3).sumOf { c[it].x * c[(it + 1) % 4].y - c[(it + 1) % 4].x * c[it].y } / 2

    private fun sidesOf(pose: CardPose): List<Side>? {
        val c = FoundCard.CORNERS.map { pose.toPhoto(it) ?: return null }
        return List(4) { Side(c[it], c[(it + 1) % 4]) }
    }

    /**
     * Looks for edges across the side and returns the straight lines that many of them agree on, the best one first and
     * at most [count].
     */
    private fun lines(image: GrayImage, side: Side, reach: Double, count: Int): List<Line> {
        val along = side.to - side.from
        val dir = along * (1 / along.length)
        val across = Pixel(-dir.y, dir.x)
        val candidates = ArrayList<DoubleArray>()   // sample, position along (-1..1), offset, weight
        for (i in 0 until SAMPLES) {
            val s = MARGIN + (1 - 2 * MARGIN) * i / (SAMPLES - 1)
            val at = side.from + along * s
            if (!image.contains(at)) continue
            for (e in EdgeScan.along(image, at, across, reach)) candidates += doubleArrayOf(i.toDouble(), s * 2 - 1, e.offset, min(abs(e.step), STRONG) / STRONG)
        }
        val random = Random(1)
        val tolerance = max(1.0, reach * 0.04)
        val found = ArrayList<Line>()
        while (found.size < count && candidates.size >= SAMPLES / 3) {
            var best = -1.0; var bestA = 0.0; var bestB = 0.0
            repeat(TRIES) {
                val p = candidates[random.nextInt(candidates.size)]; val q = candidates[random.nextInt(candidates.size)]
                if (abs(p[1] - q[1]) < 0.4) return@repeat
                val b = (p[2] - q[2]) / (p[1] - q[1]); val a = p[2] - b * p[1]
                if (abs(a) + abs(b) > reach * 1.2) return@repeat
                var score = 0.0
                for (c in candidates) if (abs(c[2] - a - b * c[1]) <= tolerance) score += 0.5 + 0.5 * c[3]
                // Of two edges as good as each other, the one closer to the outline.
                score *= 1 - 0.1 * (abs(a) / reach).coerceAtMost(1.0)
                if (score > best) { best = score; bestA = a; bestB = b }
            }
            if (best < 0) break
            var points = candidates.filter { abs(it[2] - bestA - bestB * it[1]) <= tolerance }
            repeat(3) {
                val (a, b) = straight(points) ?: return@repeat
                bestA = a; bestB = b
                points = candidates.filter { abs(it[2] - a - b * it[1]) <= max(tolerance * 0.6, 0.7) }
                    .groupBy { it[0] }.values.map { same -> same.minByOrNull { abs(it[2] - a - b * it[1]) }!! }
            }
            if (points.size >= SAMPLES / 4) {
                found += Line(points.map { side.from + along * ((it[1] + 1) / 2) + across * it[2] }, side.from + across * (bestA - bestB), side.to + across * (bestA + bestB))
            }
            candidates.removeAll { abs(it[2] - bestA - bestB * it[1]) <= tolerance * 1.5 }
        }
        return found
    }

    private fun straight(p: List<DoubleArray>): Pair<Double, Double>? {
        val n = p.size.toDouble()
        if (n < 4) return null
        val sx = p.sumOf { it[1] }; val sy = p.sumOf { it[2] }; val sxx = p.sumOf { it[1] * it[1] }; val sxy = p.sumOf { it[1] * it[2] }
        val d = n * sxx - sx * sx
        if (d < 1e-9) return null
        val b = (n * sxy - sx * sy) / d
        return (sy - b * sx) / n to b
    }

    /** Distances in pixels between the found places and the card's outline as [pose] shows it. */
    private fun residuals(pose: CardPose, lines: List<Line>): DoubleArray? {
        val sides = sidesOf(pose) ?: return null
        val out = DoubleArray(lines.sumOf { it.points.size })
        var i = 0
        for ((side, line) in sides.zip(lines)) {
            val d = side.to - side.from
            val l = d.length
            for (p in line.points) out[i++] = ((p.x - side.from.x) * d.y - (p.y - side.from.y) * d.x) / l
        }
        return out
    }

    /** The normal equations (factors and right side) for a step of the pose, for edges exact to [sigma] pixels. */
    private fun normal(pose: CardPose, lines: List<Line>, guess: LensGuess, image: GrayImage, sigma: Double): Pair<Array<DoubleArray>, DoubleArray>? {
        val n = PoseSteps.COUNT
        val r = residuals(pose, lines) ?: return null
        val slopes = Array(n) { i ->
            val up = residuals(PoseSteps.moved(pose, i, 1.0), lines) ?: return null
            val down = residuals(PoseSteps.moved(pose, i, -1.0), lines) ?: return null
            DoubleArray(r.size) { (up[it] - down[it]) / 2 }
        }
        val a = Array(n) { DoubleArray(n) }; val b = DoubleArray(n)
        for (k in r.indices) {
            // Tukey: places far from the outline stop counting.
            val u = r[k] / (OUTLIER * sigma)
            if (abs(u) >= 1) continue
            val w = (1 - u * u) * (1 - u * u) / (sigma * sigma)
            for (i in 0 until n) {
                b[i] -= w * slopes[i][k] * r[k]
                for (j in 0 until n) a[i][j] += w * slopes[i][k] * slopes[j][k]
            }
        }
        for ((i, off, likely) in PoseSteps.priors(pose, guess, max(image.width, image.height))) {
            a[i][i] += 1 / (likely * likely)
            b[i] -= off / (likely * likely)
        }
        return a to b
    }

    private fun refine(start: CardPose, lines: List<Line>, guess: LensGuess, image: GrayImage): CardPose? {
        var pose = start
        repeat(STEPS) {
            val r = residuals(pose, lines) ?: return null
            val middle = r.map(::abs).sorted()[r.size / 2]
            val (a, b) = normal(pose, lines, guess, image, max(1.5 * middle, 0.1)) ?: return null
            val step = LinearSolver.solve(Array(a.size) { i -> a[i] + b[i] }) ?: return null
            if (step.any { !it.isFinite() }) return null
            pose = PoseSteps.moved(pose, step)
            if (pose.centre.z < 1 || hypot(pose.centre.x, pose.centre.y) > 3 * pose.centre.z) return null
            if (step.all { abs(it) < 1e-3 }) return pose
        }
        return pose
    }

    private const val SAMPLES = 60
    private const val TRIES = 400
    private const val ROUNDS = 4
    private const val STEPS = 12
    /** Shortest side in pixels a card can be measured with. */
    private const val SMALLEST = 40.0
    /** How far a drawn outline may be off, as a share of its shortest side. */
    private const val FIRST_REACH = 0.12
    /** Share of a side at each end that is left out for the round corners. */
    private const val MARGIN = 0.09
    /** How far the shape of the lines may be from a card's (see [CardPose.misfit]) before that counts against them. */
    private const val SHAPE = 0.03
    /** The usual radius of a card's corners. */
    private const val ROUND = 3.18
    /** Where on a corner its rounding is looked for, in degrees; the diagonal is in the middle. */
    private val CORNER_ANGLES = listOf(15.0, 30.0, 45.0, 60.0, 75.0)
    /** Pixels a round corner has to end before a sharp one. With fewer, both look the same in the photo. */
    private const val CLEAR_GAP = 1.8
    private const val STRONG = 40.0
    private const val OUTLIER = 4.7
    private const val SUPPORT = 0.45
    private const val WORST_RMS = 1.5
    private const val CORRELATION = 2.0
}

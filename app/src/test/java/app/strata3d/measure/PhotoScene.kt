package app.strata3d.measure

import app.strata3d.parts.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** Draws a photo of a table with a card and a plate with holes, as a camera would see it, to check sizes against. */
internal class PhotoScene(
    val width: Int = 1600, val height: Int = 1200,
    tilt: Double = 8.0, turn: Double = 20.0, distance: Double = 330.0,
    shift: Pixel = Pixel(-60.0, 10.0),
    val plateHeight: Double = 0.0,
    private val cardShade: (Double, Double) -> Double = ::printed,
    private val table: Double = 95.0,
    private val noise: Double = 3.0,
    sharpCorners: Boolean = false,
) {
    class Hole(val x: Double, val y: Double, val diameter: Double)

    val lens = PhotoLens(width * 0.78, width / 2 - 0.5, height / 2 - 0.5)
    /** Exact up to a small error, as the camera reports it. */
    val guess = LensGuess(PhotoLens(lens.focal * 1.01, lens.cx, lens.cy), 0.03)
    val pose: CardPose = run {
        val a = Math.toRadians(turn); val t = Math.toRadians(tilt)
        val r = Rotation.around(Vec3(cos(a * 1.7), sin(a * 1.7), 0.0) * t) * Rotation.around(Vec3(0.0, 0.0, 1.0) * a)
        CardPose(lens, r, Vec3(shift.x, shift.y, distance))
    }
    // The plate, in mm from the middle of the card.
    val left = 60.0; val top = -35.0; val plateWidth = 80.0; val plateDepth = 60.0
    val holes = listOf(Hole(80.0, -15.0, 12.0), Hole(115.0, -10.0, 6.0), Hole(95.0, 12.0, 20.0))

    private val radius = if (sharpCorners) 0.01 else 3.18

    private fun shade(ray: Pixel): Double {
        val onPlate = pose.toPlane(ray, plateHeight)
        if (onPlate != null && onPlate.x in left..left + plateWidth && onPlate.y in top..top + plateDepth) {
            if (holes.none { hypot(onPlate.x - it.x, onPlate.y - it.y) < it.diameter / 2 }) return 175 + 6 * sin(onPlate.x * 0.9)
            return 35.0
        }
        val p = pose.toPlane(ray) ?: return table
        val dx = abs(p.x) - (Card.WIDTH / 2 - radius); val dy = abs(p.y) - (Card.HEIGHT / 2 - radius)
        val inside = if (dx > 0 && dy > 0) hypot(dx, dy) < radius else max(dx, dy) < radius
        if (inside) return cardShade(p.x, p.y)
        return table + 12 * sin(p.x * 0.21 + sin(p.y * 0.05)) + 5 * sin(p.y * 1.3)
    }

    val image: GrayImage by lazy {
        val random = java.util.Random(7)
        val out = ByteArray(width * height)
        val sub = 3
        for (y in 0 until height) for (x in 0 until width) {
            var sum = 0.0
            for (j in 0 until sub) for (i in 0 until sub) sum += shade(Pixel(x + (i - 1) / 2.6, y + (j - 1) / 2.6))
            out[y * width + x] = (sum / (sub * sub) + noise * random.nextGaussian()).toInt().coerceIn(0, 255).toByte()
        }
        GrayImage(width, height, out)
    }

    fun pixel(x: Double, y: Double, height: Double = plateHeight) = pose.toPhoto(PlanePoint(x, y), height)!!

    /** The card's corners, each moved by up to [error] pixels as a finger would. */
    fun outline(error: Double, seed: Int = 3): List<Pixel> {
        val random = Random(seed)
        return FoundCard.CORNERS.map { pixel(it.x, it.y, 0.0) + Pixel(random.nextDouble(-error, error), random.nextDouble(-error, error)) }
    }

    companion object {
        /** A blue card with a chip, a line of numbers and a stripe close to one edge. */
        fun printed(x: Double, y: Double): Double = when {
            y in -22.0..-13.0 -> 60.0
            x in -33.0..-21.0 && y in -6.0..4.0 -> 215.0
            y in 9.0..13.0 && x in -33.0..30.0 && floor(x / 2.0).toInt() % 3 != 0 -> 230.0
            else -> 150 + 20 * sin(x * 0.05 + y * 0.03) * cos(PI * y / 60)
        }
    }
}

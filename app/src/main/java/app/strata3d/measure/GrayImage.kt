package app.strata3d.measure

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot

/** A place in a photo, in pixels: x to the right, y down, whole numbers at the pixel centres. */
data class Pixel(val x: Double, val y: Double) {
    operator fun plus(o: Pixel) = Pixel(x + o.x, y + o.y)
    operator fun minus(o: Pixel) = Pixel(x - o.x, y - o.y)
    operator fun times(f: Double) = Pixel(x * f, y * f)
    val length: Double get() = hypot(x, y)
}

/** The brightness of a photo, one byte (0..255) per pixel, row by row. */
class GrayImage(val width: Int, val height: Int, private val data: ByteArray) {
    init { require(width > 1 && height > 1 && data.size == width * height) { "wrong size" } }

    operator fun get(x: Int, y: Int): Int = data[y * width + x].toInt() and 0xFF

    /** Brightness between the pixels; outside the photo, that of its border. */
    fun at(x: Double, y: Double): Double {
        val cx = x.coerceIn(0.0, width - 1.001)
        val cy = y.coerceIn(0.0, height - 1.001)
        val x0 = cx.toInt(); val y0 = cy.toInt()
        val fx = cx - x0; val fy = cy - y0
        return (get(x0, y0) * (1 - fx) + get(x0 + 1, y0) * fx) * (1 - fy) + (get(x0, y0 + 1) * (1 - fx) + get(x0 + 1, y0 + 1) * fx) * fy
    }

    fun contains(p: Pixel) = p.x >= 0 && p.y >= 0 && p.x <= width - 1 && p.y <= height - 1

    /** The photo made smaller by a whole [factor], each pixel the mean of the ones it replaces. */
    fun reduced(factor: Int): GrayImage {
        if (factor <= 1) return this
        val w = width / factor; val h = height / factor
        val out = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var sum = 0
            for (dy in 0 until factor) for (dx in 0 until factor) sum += get(x * factor + dx, y * factor + dy)
            out[y * w + x] = (sum / (factor * factor)).toByte()
        }
        return GrayImage(w, h, out)
    }
}

/** Finds where the brightness changes along a line across an edge, to a fraction of a pixel. */
object EdgeScan {
    /** An edge [offset] pixels from the middle of the scan; [step] is the change of brightness (positive: gets brighter). */
    class Edge(val offset: Double, val step: Double)

    /**
     * The edges within [reach] pixels of [at] in both directions along the unit vector [across], in the order of the
     * scan. The brightness is averaged over [halfWidth] pixels to both sides, so grain hardly moves an edge.
     */
    fun along(image: GrayImage, at: Pixel, across: Pixel, reach: Double, halfWidth: Int = 2, weakest: Double = WEAKEST): List<Edge> {
        val pad = KERNEL.size / 2
        val n = ceil(reach / STEP).toInt()
        val line = DoubleArray(2 * (n + pad) + 1)
        for (i in line.indices) {
            val t = (i - n - pad) * STEP
            var sum = 0.0
            for (w in -halfWidth..halfWidth) sum += image.at(at.x + across.x * t - across.y * w, at.y + across.y * t + across.x * w)
            line[i] = sum / (2 * halfWidth + 1)
        }
        val change = DoubleArray(2 * n + 1) { i ->
            var sum = 0.0
            for (k in KERNEL.indices) sum += KERNEL[k] * line[i + k]
            sum
        }
        val edges = ArrayList<Edge>()
        for (i in 1 until change.size - 1) {
            val c = abs(change[i])
            val before = abs(change[i - 1]); val after = abs(change[i + 1])
            if (c < weakest || c < before || c <= after) continue
            val bend = before - 2 * c + after
            val shift = if (bend < 0) (0.5 * (before - after) / bend).coerceIn(-0.5, 0.5) else 0.0
            edges += Edge((i - n + shift) * STEP, change[i])
        }
        return edges
    }

    private const val STEP = 0.5
    private const val SIGMA = 1.2
    /** Smaller changes of brightness (of 255) are grain. */
    const val WEAKEST = 6.0

    /** A smoothed difference: a step of 1 in the brightness gives about 1 at its place. */
    private val KERNEL: DoubleArray = run {
        val r = floor(3 * SIGMA / STEP).toInt()
        val k = DoubleArray(2 * r + 1) { i -> val t = (i - r) * STEP; t * exp(-t * t / (2 * SIGMA * SIGMA)) }
        // The answer to a step at the middle is the sum over the brighter half.
        val gain = (r + 1..2 * r).sumOf { k[it] }
        DoubleArray(k.size) { k[it] / gain }
    }
}

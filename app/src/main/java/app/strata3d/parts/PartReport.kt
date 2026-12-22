package app.strata3d.parts

import app.strata3d.model.ModelScale
import app.strata3d.model.UnitSource
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * The text that goes with an exported part: every dimension with its place on the model, so that the part can be
 * rebuilt exactly in Claude 3D Builds or a CAD program. Written for a reader who only has the files.
 */
object PartReport {

    /** More pairs than this say little; the positions are listed anyway. */
    private const val MAX_PAIRS = 40

    fun write(name: String, part: PartModel, scale: ModelScale, sizeMm: Vec3, stlName: String, viewName: String?, photoCount: Int): String = buildString {
        fun line(text: String = "") { append(text).append('\n') }
        val rounds = part.dimensions.filter { it.isRound }
        line("Part: $name")
        line("Scanned with Strata:3D. All lengths in millimetres, all positions in the coordinates of $stlName.")
        line()
        line("FILES")
        line("- $stlName: the scanned shape, ${mm(sizeMm.x)} x ${mm(sizeMm.y)} x ${mm(sizeMm.z)} mm (X x Y x Z). Open it as millimetres.")
        if (viewName != null) line("- $viewName: the model with the numbers used below.")
        if (photoCount > 0) line("- photo-*.jpg: $photoCount photos of the real part.")
        line()
        line("ACCURACY")
        line(scaleLine(part, scale))
        line("- \"Measured\" values were taken on the real part with a tool. Use them exactly.")
        line("- \"Scan\" values come from the scanned surface. They are approximate, often by some tenths of a millimetre, and edges and small details look rounded.")
        line()
        line("DIMENSIONS")
        if (part.dimensions.isEmpty()) line("None.")
        for (d in part.dimensions) line(describe(d, scale, part.scale))
        val pairs = parallelPairs(rounds)
        if (pairs.isNotEmpty()) {
            line()
            line("DISTANCES BETWEEN PARALLEL AXES (scan)")
            for ((a, b, distance) in pairs.take(MAX_PAIRS)) line("- $a to $b: ${mm(scale.toMm(distance))}")
        }
        line()
        line("TASK")
        line("Rebuild this part as a clean, solid, printable model in millimetres.")
        line("- Use the measured values exactly. Take everything else from the scan.")
        line("- Make flat faces flat, edges straight and holes round, instead of copying the uneven scan surface.")
        line("- Where scan values are close to a common size (whole or half millimetres, metric threads), name the likely size and ask before using it.")
        line("- Say which measurements are still missing for a part that fits.")
    }

    private fun scaleLine(part: PartModel, scale: ModelScale): String = when (scale.source) {
        UnitSource.CALIBRATED -> {
            val fit = part.scale
            val used = part.dimensions.filter { it.number in fit?.used.orEmpty() }
            val worst = used.maxOfOrNull { abs(scale.toMm(it.modelSize) - it.sizeMm!!) } ?: 0.0
            if (used.size > 1) "- The scale comes from ${used.size} measured values. The scan differs from them by up to ${mm(worst)} mm."
            else "- The scale comes from one measured value, so nothing confirms it."
        }
        UnitSource.FILE, UnitSource.USER -> "- The scale was given with the model."
        UnitSource.ASSUMED -> "- THE SCALE IS NOT KNOWN. The scan values may be wrong by any factor. Ask for one measured length first."
    }

    private fun describe(d: PartDimension, scale: ModelScale, fit: ScaleFit?): String = buildString {
        append(d.number).append(". ")
        append(
            when (d.kind) {
                DimensionKind.HOLE -> if (d.through) "Through hole" else "Blind hole"
                DimensionKind.SHAFT -> "Round outside (shaft or boss)"
                DimensionKind.CIRCLE -> "Round edge"
                DimensionKind.DISTANCE -> if (d.from != null && d.to != null) "Distance between the centres of ${d.from} and ${d.to}" else "Distance"
            },
        )
        append(if (d.isRound) ": diameter " else ": ")
        append(value(d.sizeMm, scale.toMm(d.modelSize)))
        d.modelDepth?.let { append(if (d.kind == DimensionKind.HOLE) "; depth " else "; length ").append(value(d.depthMm, scale.toMm(it))) }
        when {
            d.kind == DimensionKind.CIRCLE -> append("; centre ").append(point(d.a, scale)).append(", axis ").append(direction(d.axis))
            d.isRound && !d.through && d.kind == DimensionKind.HOLE ->
                append("; opens at ").append(point(d.a, scale)).append(", goes towards ").append(direction(d.axis))
            d.isRound -> append("; axis from ").append(point(d.a, scale)).append(" to ").append(point(d.b, scale))
            else -> append("; from ").append(point(d.a, scale)).append(" to ").append(point(d.b, scale))
        }
        append('.')
        if (d.number in fit?.doubtful.orEmpty()) append(" The measured value doesn't fit the other ones: check it.")
        if (d.note.isNotBlank()) append(" Note: ").append(d.note.trim().replace(Regex("\\s+"), " "))
    }

    private fun value(measured: Double?, scan: Double) = if (measured != null) "${mm(measured)} (measured; scan ${mm(scan)})" else "${mm(scan)} (scan)"

    /** Every pair of round features with parallel axes that don't share one axis, with the distance between the axes. */
    private fun parallelPairs(rounds: List<PartDimension>): List<Triple<Int, Int, Double>> {
        val out = ArrayList<Triple<Int, Int, Double>>()
        for (i in rounds.indices) for (j in i + 1 until rounds.size) {
            val a = rounds[i]; val b = rounds[j]
            if (abs(a.axis dot b.axis) < 0.98) continue
            val d = b.a - a.a
            val across = (d - a.axis * (d dot a.axis)).length
            if (across > 0.35 * max(a.radius, b.radius)) out += Triple(a.number, b.number, across)
        }
        return out
    }

    private fun mm(v: Double): String = String.format(Locale.ROOT, "%.2f", v).let { if (it == "-0.00") "0.00" else it }

    private fun point(p: Vec3, scale: ModelScale) = "(${mm(scale.toMm(p.x))}, ${mm(scale.toMm(p.y))}, ${mm(scale.toMm(p.z))})"

    private fun direction(v: Vec3) = "(${axis(v.x)}, ${axis(v.y)}, ${axis(v.z)})"

    private fun axis(v: Double): String = String.format(Locale.ROOT, "%.3f", v).let { if (it == "-0.000") "0.000" else it }
}

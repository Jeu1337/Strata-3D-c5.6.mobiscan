package app.strata3d.parts

import app.strata3d.capture.format.JsonOut
import app.strata3d.model.JsonParser
import app.strata3d.model.JsonValue
import app.strata3d.model.asBool
import app.strata3d.model.asDouble
import app.strata3d.model.asInt
import app.strata3d.model.asList
import app.strata3d.model.asString
import app.strata3d.model.at
import app.strata3d.model.get
import kotlin.math.abs
import kotlin.math.max

enum class DimensionKind(internal val id: String) {
    HOLE("hole"), SHAFT("shaft"),
    /** Three points tapped on a rim, for a round edge the search missed. */
    CIRCLE("circle"),
    /** The straight distance between two points, or between the centres of two round features. */
    DISTANCE("distance"),
}

/**
 * A place on the model that can carry a measured size. Positions are in model units, entered sizes in millimetres.
 */
data class PartDimension(
    /** Shown on the model and used in the exported list; stays the same for the life of the dimension. */
    val number: Int,
    val kind: DimensionKind,
    /** The two ends of the axis (a blind hole's [a] is its open end) or of the distance. A circle: its centre, and a point on its axis. */
    val a: Vec3,
    val b: Vec3,
    /** In model units; 0 for a distance. */
    val radius: Double = 0.0,
    val through: Boolean = false,
    /** Found by the search rather than tapped by the user. */
    val detected: Boolean = false,
    /** The diameter or distance the user measured on the real part. */
    val sizeMm: Double? = null,
    /** The measured depth of a hole or length of a shaft. */
    val depthMm: Double? = null,
    val note: String = "",
    /** Whether [sizeMm] helps to scale the model (off for a size the new part should have, but the scanned one hasn't). */
    val forScale: Boolean = true,
    /** The round features a distance joins, when it was measured between their centres. */
    val from: Int? = null,
    val to: Int? = null,
) {
    val isRound: Boolean get() = kind != DimensionKind.DISTANCE

    /** Diameter or distance in model units. */
    val modelSize: Double get() = if (isRound) radius * 2 else (b - a).length

    /** Depth or length in model units, where the kind has one. */
    val modelDepth: Double? get() = if (kind == DimensionKind.HOLE || kind == DimensionKind.SHAFT) (b - a).length else null

    val axis: Vec3 get() = (b - a).normalizedOrNull() ?: Vec3(0.0, 0.0, 1.0)

    /** Centres of the round openings or end faces. A blind hole has one opening. */
    val ends: List<Vec3> get() = if (kind == DimensionKind.CIRCLE || (kind == DimensionKind.HOLE && !through)) listOf(a) else listOf(a, b)
}

/** The scale that fits the entered sizes best. */
data class ScaleFit(
    val mmPerUnit: Double,
    /** Dimensions the scale was computed from. */
    val used: Set<Int>,
    /** Dimensions whose value doesn't fit the others: mistyped, or measured somewhere else on the part. */
    val doubtful: Set<Int>,
)

object PartScale {

    /** Off by more than this from the common scale is a typo or the wrong place, not scan noise. */
    private const val OUTLIER = 0.10

    /** Beyond both of these, a value is pointed out to the user. */
    private const val DOUBTFUL_SHARE = 0.03
    private const val DOUBTFUL_MM = 0.3

    /**
     * Millimetres per model unit from every dimension that has a size and [PartDimension.forScale], or null when none
     * has. Least squares on the millimetre errors, so long distances count more: a scan's error is about the same in
     * millimetres everywhere. From three values on, one that is far off the others is left out.
     */
    fun fit(dimensions: List<PartDimension>): ScaleFit? {
        val usable = dimensions.filter { it.forScale && (it.sizeMm ?: 0.0) > 0 && it.modelSize > 0 }
        if (usable.isEmpty()) return null
        val ratios = usable.map { it.sizeMm!! / it.modelSize }.sorted()
        val median = ratios[ratios.size / 2]
        val kept = if (usable.size < 3) usable else usable.filter { abs(it.sizeMm!! / it.modelSize / median - 1) <= OUTLIER }
        // The median itself always stays, so there is at least one.
        val scale = kept.sumOf { it.modelSize * it.sizeMm!! } / kept.sumOf { it.modelSize * it.modelSize }
        val doubtful = usable.filter { d ->
            abs(d.modelSize * scale - d.sizeMm!!) > max(DOUBTFUL_MM, DOUBTFUL_SHARE * d.sizeMm)
        }
        return ScaleFit(scale, kept.mapTo(HashSet()) { it.number }, doubtful.mapTo(HashSet()) { it.number })
    }
}

/** All dimensions of one model. Immutable: every change returns a new value. */
data class PartModel(
    val dimensions: List<PartDimension> = emptyList(),
    /** Whether the search for holes has run, so it isn't repeated when the model is opened again. */
    val searched: Boolean = false,
) {
    val scale: ScaleFit? by lazy(LazyThreadSafetyMode.NONE) { PartScale.fit(dimensions) }

    val entered: List<PartDimension> get() = dimensions.filter { it.sizeMm != null }

    val nextNumber: Int get() = (dimensions.maxOfOrNull { it.number } ?: 0) + 1

    operator fun get(number: Int): PartDimension? = dimensions.firstOrNull { it.number == number }

    /** Adds [dimension], or replaces the one with its number. */
    fun with(dimension: PartDimension): PartModel =
        if (this[dimension.number] == null) copy(dimensions = dimensions + dimension)
        else copy(dimensions = dimensions.map { if (it.number == dimension.number) dimension else it })

    /** Without that dimension. Distances to its centre stay, as plain distances. */
    fun without(number: Int): PartModel = copy(
        dimensions = dimensions.filter { it.number != number }.map {
            if (it.from == number || it.to == number) it.copy(from = null, to = null) else it
        },
    )

    /** Adds what the search found, skipping what is already there. */
    fun withFeatures(found: List<RoundFeature>, forScale: Boolean): PartModel {
        var next = nextNumber
        val new = found.filter { f -> dimensions.none { it.sameAs(f) } }.map { f ->
            PartDimension(
                number = next++,
                kind = if (f.kind == RoundKind.HOLE) DimensionKind.HOLE else DimensionKind.SHAFT,
                a = f.start, b = f.end, radius = f.radius, through = f.through, detected = true, forScale = forScale,
            )
        }
        return PartModel(dimensions + new, searched = true)
    }

    private fun PartDimension.sameAs(f: RoundFeature): Boolean {
        if (!isRound || abs(radius - f.radius) > 0.15 * f.radius || abs(axis dot f.axis) < 0.98) return false
        val d = a - f.start
        val along = d dot f.axis
        return (d - f.axis * along).length < 0.35 * f.radius && along > -f.radius && along < f.depth + f.radius
    }
}

/** Versioned JSON of a [PartModel], stored per model. */
object PartCodec {

    const val VERSION = 1

    fun encode(part: PartModel): String = JsonOut().obj {
        field("version", VERSION)
        field("searched", part.searched)
        key("dimensions").arr {
            for (d in part.dimensions) obj {
                field("number", d.number)
                field("kind", d.kind.id)
                key("a").point(d.a)
                key("b").point(d.b)
                if (d.isRound) field("radius", d.radius)
                if (d.through) field("through", true)
                if (d.detected) field("detected", true)
                d.sizeMm?.let { field("sizeMm", it) }
                d.depthMm?.let { field("depthMm", it) }
                if (d.note.isNotEmpty()) field("note", d.note)
                if (!d.forScale) field("forScale", false)
                d.from?.let { field("from", it) }
                d.to?.let { field("to", it) }
            }
        }
    }.toString()

    private fun JsonOut.point(p: Vec3) = arr { value(p.x); value(p.y); value(p.z) }

    /** The stored dimensions, or null when [text] is damaged or from a newer version of the app. */
    fun decode(text: String): PartModel? = try {
        val root = JsonParser.parse(text)
        if (root.get("version").asInt() != VERSION) null
        else PartModel(root.get("dimensions").asList().orEmpty().mapNotNull(::dimension), root.get("searched").asBool() == true)
    } catch (e: Exception) { // Any damage: start afresh rather than fail to open the model.
        null
    }

    private fun dimension(o: JsonValue): PartDimension? {
        return PartDimension(
            number = o.get("number").asInt() ?: return null,
            kind = DimensionKind.entries.firstOrNull { it.id == o.get("kind").asString() } ?: return null,
            a = point(o.get("a")) ?: return null,
            b = point(o.get("b")) ?: return null,
            radius = o.get("radius").asDouble() ?: 0.0,
            through = o.get("through").asBool() == true,
            detected = o.get("detected").asBool() == true,
            sizeMm = o.get("sizeMm").asDouble(),
            depthMm = o.get("depthMm").asDouble(),
            note = o.get("note").asString().orEmpty(),
            forScale = o.get("forScale").asBool() != false,
            from = o.get("from").asInt(),
            to = o.get("to").asInt(),
        )
    }

    private fun point(v: JsonValue?): Vec3? {
        return Vec3(v.at(0).asDouble() ?: return null, v.at(1).asDouble() ?: return null, v.at(2).asDouble() ?: return null)
    }
}

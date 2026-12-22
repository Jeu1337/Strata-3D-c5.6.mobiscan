package app.strata3d.parts

/** Reads sizes the user types (pure; unit-tested). */
object PartInput {

    private const val MAX_MM = 100_000.0

    /** The size in millimetres, with a decimal comma or point and an optional "mm", or null when it isn't one. */
    fun parseMm(text: String): Double? {
        val t = text.trim().removeSuffix("mm").trim().replace(',', '.')
        if (!Regex("""\d*\.?\d*""").matches(t)) return null
        return t.toDoubleOrNull()?.takeIf { it > 0 && it <= MAX_MM }
    }
}

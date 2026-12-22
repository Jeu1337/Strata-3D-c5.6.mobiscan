package app.strata3d.measure

import java.util.Locale

/** Sizes as text, with as many decimals as their uncertainty is worth. */
object SizeText {
    fun number(length: Length, locale: Locale = Locale.getDefault()): String = "%.${decimals(length)}f".format(locale, length.mm)

    fun plusMinus(length: Length, locale: Locale = Locale.getDefault()): String = "%.${decimals(length)}f".format(locale, length.plusMinus)

    private fun decimals(l: Length) = if (l.plusMinus < 0.1) 2 else 1

    /** A height that may be negative, with a decimal comma or point; null when it isn't one. */
    fun parseHeight(text: String): Double? {
        val t = text.trim().removeSuffix("mm").trim().replace(',', '.').replace('−', '-')
        if (!Regex("""-?(\d+\.?\d*|\.\d+)""").matches(t)) return null
        return t.toDoubleOrNull()?.takeIf { it >= -HIGHEST && it <= HIGHEST }
    }

    fun height(mm: Double, locale: Locale = Locale.getDefault()): String =
        "%.2f".format(locale, mm).trimEnd('0').trimEnd('.', ',').let { if (it == "-0") "0" else it }

    private const val HIGHEST = 500.0
}

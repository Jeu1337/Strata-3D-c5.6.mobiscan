package app.strata3d.measure

import android.content.Context
import android.content.Intent

/** Measuring without a card, which only builds with the `ar` module have (see ar/README.md). */
object FreeMeasuring {
    private const val SCREEN = "app.strata3d.ar.ArMeasureActivity"

    /** Opens it; null when this build doesn't have it. */
    fun intent(context: Context): Intent? =
        runCatching { Class.forName(SCREEN, false, context.classLoader) }.getOrNull()?.let { Intent(context, it) }
}

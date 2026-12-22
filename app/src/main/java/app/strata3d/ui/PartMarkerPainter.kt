package app.strata3d.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import app.strata3d.parts.PartMarker
import app.strata3d.parts.PartModel
import app.strata3d.parts.PartMarkers
import app.strata3d.parts.Vec3
import app.strata3d.parts.project
import app.strata3d.render.PickFrame
import java.util.Locale

/**
 * Draws the numbered places of a part on top of the 3D view, and in the same way on the exported picture. Amber places
 * still need a size, green ones have one, red ones have a size that doesn't fit the others.
 */
internal class PartMarkerPainter(/** Pixels per dp. */ private val density: Float) {

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF10141A.toInt()
        textSize = 12.5f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val path = Path()
    private val box = RectF()

    fun draw(canvas: Canvas, part: PartModel, frame: PickFrame, hidden: Set<Int> = emptySet(), points: List<Vec3> = emptyList()) {
        // Hidden places first, so they never cover visible ones.
        val markers = PartMarkers.layout(part.dimensions, frame).sortedBy { it.dimension.number !in hidden }
        for (m in markers) outline(canvas, m, color(part, m), if (m.dimension.number in hidden) 0.35f else 1f)
        for (m in markers) if (m.dimension.number !in hidden) label(canvas, m, color(part, m))
        for (p in points) frame.project(p)?.let { s ->
            fill.color = OUTLINE; canvas.drawCircle(s[0], s[1], 7f * density, fill)
            fill.color = PICKED; canvas.drawCircle(s[0], s[1], 5f * density, fill)
        }
    }

    private fun color(part: PartModel, m: PartMarker): Int = when {
        m.dimension.number in part.scale?.doubtful.orEmpty() -> DOUBTFUL
        m.dimension.sizeMm != null -> ENTERED
        else -> OPEN
    }

    private fun outline(canvas: Canvas, m: PartMarker, color: Int, alpha: Float) {
        path.rewind()
        path.moveTo(m.line[0], m.line[1])
        for (i in 2 until m.line.size step 2) path.lineTo(m.line[i], m.line[i + 1])
        if (m.closed) path.close()
        // A dark edge keeps the line readable on a model of any colour.
        line.color = OUTLINE; line.alpha = (0xB0 * alpha).toInt(); line.strokeWidth = 5f * density
        canvas.drawPath(path, line)
        line.color = color; line.alpha = (0xFF * alpha).toInt(); line.strokeWidth = 2.5f * density
        canvas.drawPath(path, line)
    }

    private fun label(canvas: Canvas, m: PartMarker, color: Int) {
        val d = m.dimension
        val content = d.sizeMm?.let { "${d.number}  ${if (d.isRound) "Ø " else ""}${sizeText(it)}" } ?: d.number.toString()
        val height = 20f * density
        val width = maxOf(height, text.measureText(content) + 12f * density)
        // Kept on the canvas: a wide hole near the edge would push its number out.
        val x = m.labelX.coerceIn(width / 2, maxOf(width / 2, canvas.width - width / 2))
        val y = m.labelY.coerceIn(height / 2, maxOf(height / 2, canvas.height - height / 2))
        box.set(x - width / 2, y - height / 2, x + width / 2, y + height / 2)
        fill.color = color
        canvas.drawRoundRect(box, height / 2, height / 2, fill)
        canvas.drawText(content, x, y - (text.ascent() + text.descent()) / 2, text)
    }

    companion object {
        private const val OUTLINE = 0xFF10141A.toInt()
        const val OPEN = 0xFFFFB74D.toInt()
        const val ENTERED = 0xFF66D17A.toInt()
        const val DOUBTFUL = 0xFFFF7A70.toInt()
        private const val PICKED = 0xFF01B2C6.toInt()

        /** "8", "8.05": up to two decimals, in the user's number format. */
        fun sizeText(mm: Double): String {
            val s = String.format(Locale.getDefault(), "%.2f", mm)
            return if (s.length > 3 && !s[s.length - 3].isDigit()) s.trimEnd('0').trimEnd { !it.isDigit() } else s
        }
    }
}

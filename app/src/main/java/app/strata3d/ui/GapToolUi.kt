package app.strata3d.ui

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddAPhoto
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.strata3d.R
import app.strata3d.diagnostics.DiagnosticOverlay
import app.strata3d.model.ModelScale
import app.strata3d.render.ModelSurfaceView
import app.strata3d.render.SnapshotException
import app.strata3d.render.SnapshotRequest
import app.strata3d.snapshot.SnapshotExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * The current view as a picture for the capture screen, which shows it as the side to photograph. Null when it can't be
 * rendered or stored: the photos can be taken without it.
 */
internal suspend fun saveView(context: Context, view: ModelSurfaceView?): File? {
    if (view == null) return null
    return try {
        val base = view.visibleSizePx()
        val factor = SIDE_LONG_EDGE.toFloat() / max(1, max(base[0], base[1]))
        val request = SnapshotRequest(
            max(1, (base[0] * factor).toInt()), max(1, (base[1] * factor).toInt()),
            transparent = false, background = floatArrayOf(0.925f, 0.937f, 0.953f), showGrid = false, edgeScale = 1f,
        )
        val whole = SnapshotExporter.toBitmap(view.capture(request))
        // The gap is in the middle; a square keeps it large in the corner of the capture screen.
        val edge = min(whole.width, whole.height)
        val bitmap = Bitmap.createBitmap(whole, (whole.width - edge) / 2, (whole.height - edge) / 2, edge, edge)
        withContext(Dispatchers.IO) {
            File(context.cacheDir, SIDE_FILE).also { f -> f.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        }
    } catch (e: SnapshotException) {
        Log.w(TAG, "no picture of the side", e)
        null
    } catch (e: IOException) {
        Log.w(TAG, "no picture of the side", e)
        null
    }
}

private const val TAG = "GapTool"
private const val SIDE_FILE = "side.png"
private const val SIDE_LONG_EDGE = 640

/** The rims of all gaps for the 3D view, the one on show in its own colour; null while the tool is closed. */
@Composable
internal fun gapOverlay(tool: GapToolState): DiagnosticOverlay? {
    val report = tool.report?.takeIf { tool.active } ?: return null
    return remember(report, tool.index) {
        val others = report.gaps.filterIndexed { i, _ -> i != tool.index }.map { it.lines() }
        val all = FloatArray(others.sumOf { it.size })
        var at = 0
        for (lines in others) { lines.copyInto(all, at); at += lines.size }
        DiagnosticOverlay(boundaryLines = all, nonManifoldLines = tool.gap?.lines() ?: FloatArray(0), flippedTriangles = FloatArray(0), truncated = false)
    }
}

/**
 * The bar above the toolbar while the gaps are on show. [onAddPhotos] is null when the model wasn't built in this app:
 * there are no photos to add to then.
 */
@Composable
internal fun GapBar(
    tool: GapToolState,
    scale: ModelScale,
    onStep: (Int) -> Unit,
    onAddPhotos: (() -> Unit)?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.95f),
        tonalElevation = 4.dp,
        shadowElevation = 6.dp,
        modifier = modifier.widthIn(max = 480.dp),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 10.dp)) {
            val gaps = tool.report?.gaps.orEmpty()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (gaps.isEmpty()) stringResource(R.string.gap_title) else stringResource(R.string.gap_number, tool.index + 1, gaps.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (gaps.size > 1) {
                    IconButton(onClick = { onStep(-1) }) { Icon(Icons.Outlined.ChevronLeft, contentDescription = stringResource(R.string.gap_previous)) }
                    IconButton(onClick = { onStep(1) }) { Icon(Icons.Outlined.ChevronRight, contentDescription = stringResource(R.string.gap_next)) }
                }
                IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.gap_close)) }
            }
            Column(Modifier.padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GapText(tool, scale, onAddPhotos != null)
                if (onAddPhotos != null && tool.gap?.underneath == false) {
                    FilledTonalButton(onClick = onAddPhotos) {
                        Icon(Icons.Outlined.AddAPhoto, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text(stringResource(R.string.gap_add_photos), modifier = Modifier.padding(start = 8.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun GapText(tool: GapToolState, scale: ModelScale, canAddPhotos: Boolean) {
    val body = MaterialTheme.typography.bodyMedium
    val note = MaterialTheme.typography.bodySmall
    val faint = MaterialTheme.colorScheme.onSurfaceVariant
    val report = tool.report
    if (tool.failed) return Text(stringResource(R.string.gap_failed), style = body)
    if (report == null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.gap_searching), style = body)
        }
        return
    }
    val gap = tool.gap
    if (gap == null) {
        Text(stringResource(R.string.gap_none), style = body)
    } else {
        Text(
            if (scale.isKnown) stringResource(R.string.gap_width, String.format(Locale.getDefault(), "%.1f", scale.toMm(gap.width))) else stringResource(R.string.gap_here),
            style = body,
        )
        Text(
            stringResource(
                when {
                    gap.underneath -> R.string.gap_underneath
                    canAddPhotos -> R.string.gap_photo_hint
                    else -> R.string.gap_not_ours
                },
            ),
            style = note, color = faint,
        )
    }
    if (report.small > 0) Text(pluralStringResource(R.plurals.gap_small, report.small, report.small), style = note, color = faint)
}

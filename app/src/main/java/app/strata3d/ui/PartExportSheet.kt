package app.strata3d.ui

import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.format.Formatter
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.strata3d.R
import app.strata3d.capture.export.DocumentDestination
import app.strata3d.capture.export.ExportJobs
import app.strata3d.capture.export.PartExport
import app.strata3d.capture.export.SafeExport
import app.strata3d.parts.PartMarkers
import app.strata3d.parts.PartModel
import app.strata3d.parts.StlWriter
import app.strata3d.render.ModelSurfaceView
import app.strata3d.render.SnapshotException
import app.strata3d.render.SnapshotRequest
import app.strata3d.snapshot.SnapshotExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

private const val TAG = "PartExportSheet"

/** Long edge of the exported picture with the numbers. */
private const val VIEW_LONG_EDGE = 2000

private val VIEW_BACKGROUND = floatArrayOf(0.95f, 0.955f, 0.965f)

private enum class PartFormat { PACKAGE, STL }

/** Exports the part: everything Claude 3D Builds needs, or only the STL; saved to a file or shared. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PartExportSheet(
    model: LoadedModel,
    part: PartModel,
    controller: ViewportController,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var format by rememberSaveable { mutableStateOf(PartFormat.PACKAGE) }
    var working by remember { mutableStateOf(false) }
    val export = remember(model, part) {
        // Only models this app built are plain files; anything else has a content URI.
        val file = if (model.rawUri == null) File(model.fileLocation) else null
        PartExport.Part(PartExport.nameFor(model.fileName), model.mesh, model.scale, part, file)
    }

    /** Runs [write] so that it finishes even if this sheet closes, then says how it went. */
    fun run(write: suspend () -> Unit, done: () -> Unit) {
        working = true
        scope.launch {
            val ok = ExportJobs.start(context) {
                try {
                    write()
                    true
                } catch (t: Throwable) {
                    Log.e(TAG, "the export failed", t)
                    false
                }
            }.await()
            working = false
            if (ok) done() else onMessage(resources.getString(R.string.export_failed))
        }
    }

    suspend fun packageFiles(): List<File> = PartExport.packageForSharing(context, export, numberedView(controller.view, export))

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val destination = DocumentDestination(context.applicationContext, uri)
        run(
            write = {
                if (format == PartFormat.STL) {
                    SafeExport.write(destination) { PartExport.writeStl(export, it) }
                } else {
                    val files = packageFiles()
                    SafeExport.write(destination) { PartExport.writeZip(files, it) }
                }
            },
            done = { onMessage(resources.getString(R.string.export_saved)); onDismiss() },
        )
    }

    ModalBottomSheet(
        onDismissRequest = { if (!working) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 16.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(stringResource(R.string.part_export), style = MaterialTheme.typography.titleLarge)
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                FormatOption(format == PartFormat.PACKAGE, R.string.part_export_package, R.string.part_export_package_body, null) { format = PartFormat.PACKAGE }
                FormatOption(
                    format == PartFormat.STL, R.string.part_export_stl, R.string.part_export_stl_body,
                    Formatter.formatShortFileSize(context, StlWriter.size(model.mesh)),
                ) { format = PartFormat.STL }
            }
            if (model.scale.isKnown) {
                Text(stringResource(R.string.part_export_scaled), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(stringResource(R.string.part_export_no_scale), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            if (format == PartFormat.PACKAGE) {
                Text(stringResource(R.string.part_export_package_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (working) {
                Text(stringResource(R.string.part_export_working), style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                Button(
                    onClick = {
                        var files = emptyList<File>()
                        run(
                            write = { files = if (format == PartFormat.STL) PartExport.stlForSharing(context, export) else packageFiles() },
                            done = {
                                try {
                                    context.startActivity(PartExport.shareIntent(context, files))
                                } catch (e: ActivityNotFoundException) {
                                    onMessage(resources.getString(R.string.part_export_no_target))
                                }
                            },
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.export_share)) }
                OutlinedButton(
                    onClick = { save.launch(export.name + if (format == PartFormat.STL) ".stl" else ".zip") },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.export_save)) }
            }
        }
    }
}

/** The current view with the numbered places on it, or null when it can't be rendered: the export goes on without it. */
private suspend fun numberedView(view: ModelSurfaceView?, export: PartExport.Part): Bitmap? {
    if (view == null) return null
    return try {
        val base = view.visibleSizePx()
        val factor = VIEW_LONG_EDGE.toFloat() / max(1, max(base[0], base[1]))
        val width = max(1, (base[0] * factor).toInt())
        val height = max(1, (base[1] * factor).toInt())
        val request = SnapshotRequest(width, height, transparent = false, background = VIEW_BACKGROUND, showGrid = false, edgeScale = 1f)
        val (frame, pixels) = withContext(Dispatchers.Main) { view.snapshotFrame(width, height) to view.capture(request) }
        val bitmap = SnapshotExporter.toBitmap(pixels)
        val hidden = PartMarkers.hidden(export.mesh, export.dimensions.dimensions, frame)
        // Labels as large on the picture as they are on the screen.
        PartMarkerPainter(view.resources.displayMetrics.density * factor).draw(Canvas(bitmap), export.dimensions, frame, hidden)
        bitmap
    } catch (e: SnapshotException) {
        Log.w(TAG, "no picture of the model", e)
        null
    }
}

@Composable
private fun FormatOption(selected: Boolean, title: Int, body: Int, size: String?, onSelect: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row {
                Text(stringResource(title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (size != null) Text(size, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(stringResource(body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

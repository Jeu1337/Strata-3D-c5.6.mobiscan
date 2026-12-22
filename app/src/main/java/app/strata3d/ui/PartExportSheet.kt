package app.strata3d.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.text.format.Formatter
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import app.strata3d.parts.cad.CadFormat
import app.strata3d.render.ModelSurfaceView
import app.strata3d.render.SnapshotException
import app.strata3d.render.SnapshotRequest
import app.strata3d.snapshot.SnapshotExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

private const val TAG = "PartExportSheet"

/** Long edge of the exported picture with the numbers. */
private const val VIEW_LONG_EDGE = 2000

private val VIEW_BACKGROUND = floatArrayOf(0.95f, 0.955f, 0.965f)

/** Most mailboxes take attachments up to about 25 MB, and sending makes them a third larger. */
private const val MAIL_WARNING_BYTES = 18L * 1000 * 1000

/** Triangle counts offered besides all of them. */
private val DETAILS = listOf(100_000, 50_000, 20_000, 5_000)

/**
 * Exports the part for Claude 3D Builds (everything it needs) or as a file for CAD programs and slicers: by e-mail, to
 * any other app, or saved as a file.
 */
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
    var forCad by rememberSaveable { mutableStateOf(false) }
    var format by rememberSaveable { mutableStateOf(CadFormat.STEP) }
    // Null: as many as suit the format.
    var chosenFaces by rememberSaveable { mutableStateOf<Int?>(null) }
    var zip by rememberSaveable { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }
    // Shown here, because the sheet covers the messages of the screen below.
    var note by remember { mutableStateOf<String?>(null) }
    val all = model.mesh.triangleCount
    val details = remember(all, format) { listOf(Int.MAX_VALUE).filter { all <= format.maxFaces } + DETAILS.filter { it < all && it <= format.maxFaces } }
    val faces = chosenFaces?.takeIf { it in details } ?: details.firstOrNull { it <= format.suggestedFaces || all <= format.suggestedFaces } ?: details.last()
    val options = PartExport.CadOptions(format, faces, zip)
    val export = remember(model, part) {
        // Only models this app built are plain files; anything else has a content URI.
        val file = if (model.rawUri == null) File(model.fileLocation) else null
        PartExport.Part(PartExport.nameFor(model.fileName), model.mesh, model.scale, part, file)
    }

    /** Runs [write] so that it finishes even if this sheet closes, then goes on with its result. */
    fun <T : Any> run(write: suspend () -> T, done: (T) -> Unit) {
        working = true
        note = null
        scope.launch {
            val result = ExportJobs.start(context) {
                try {
                    write()
                } catch (t: Throwable) {
                    Log.e(TAG, "the export failed", t)
                    null
                }
            }.await()
            working = false
            if (result != null) done(result) else note = resources.getString(R.string.export_failed)
        }
    }

    suspend fun packageFiles(zipped: Boolean): List<File> {
        val view = numberedView(controller.view, export)
        return if (zipped) PartExport.zippedPackageForSharing(context, export, view) else PartExport.packageForSharing(context, export, view)
    }

    fun summary(bytes: Long, result: PartExport.CadResult?): String {
        val size = Formatter.formatShortFileSize(context, bytes)
        val deviation = result?.deviation ?: return resources.getString(R.string.part_export_done, size)
        return resources.getString(R.string.part_export_done_reduced, size, NumberFormat.getIntegerInstance().format(result.faces), millimetres(deviation.typical), millimetres(deviation.largest))
    }

    /** Writes the files and hands them to another app. */
    fun send(intent: (List<File>) -> Intent) = run(
        write = {
            if (forCad) PartExport.cadForSharing(context, export, options).let { (file, result) -> listOf(file) to result } else packageFiles(zip) to null
        },
        done = { (files, result) ->
            try {
                context.startActivity(intent(files))
                note = result?.takeIf { it.deviation != null }?.let { summary(files.sumOf { f -> f.length() }, it) }
            } catch (e: ActivityNotFoundException) {
                note = resources.getString(R.string.part_export_no_target)
            }
        },
    )

    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val destination = DocumentDestination(context.applicationContext, uri)
        run(
            write = {
                var result: PartExport.CadResult? = null
                val bytes = if (forCad) {
                    SafeExport.write(destination) { result = PartExport.writeCad(export, options, it) }
                } else {
                    val files = packageFiles(zipped = false)
                    SafeExport.write(destination) { PartExport.writeZip(files, it) }
                }
                summary(bytes, result)
            },
            done = { onMessage(it); onDismiss() },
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
                FormatOption(!forCad, R.string.part_export_package, R.string.part_export_package_body) { forCad = false }
                FormatOption(forCad, R.string.part_export_cad, R.string.part_export_cad_body) { forCad = true }
            }
            if (forCad) {
                CadChoices(format, { format = it; chosenFaces = null }, details, faces, all) { chosenFaces = it }
            }
            if (!forCad || format.canBeZipped) {
                Row(
                    Modifier.fillMaxWidth().toggleable(value = zip, role = Role.Switch, onValueChange = { zip = it }),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(if (forCad) R.string.part_export_zip else R.string.part_export_zip_package), style = MaterialTheme.typography.bodyMedium)
                        if (!forCad) Text(stringResource(R.string.part_export_package_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = zip, onCheckedChange = null)
                }
            }
            if (forCad) {
                val bytes = format.estimateBytes(min(faces, all), options.zip)
                Text(stringResource(R.string.export_about_size, Formatter.formatShortFileSize(context, bytes)).replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.bodyMedium)
                if (bytes > MAIL_WARNING_BYTES) Hint(R.string.part_export_large)
            }
            if (model.scale.isKnown) Hint(R.string.part_export_scaled)
            else Text(stringResource(R.string.part_export_no_scale), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
            if (working) {
                Text(stringResource(R.string.part_export_working), style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                Button(
                    onClick = {
                        send { files ->
                            val size = model.mesh.bounds.let { b -> listOf(b.sizeX, b.sizeY, b.sizeZ).joinToString(" × ") { millimetres(model.scale.toMm(it.toDouble())) } }
                            val text = if (model.scale.isKnown) resources.getString(R.string.part_mail_text, export.name, size) else resources.getString(R.string.part_mail_text_no_scale, export.name)
                            PartExport.mailIntent(context, files, resources.getString(R.string.part_mail_subject, export.name), text)
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.part_export_mail)) }
                OutlinedButton(onClick = { send { PartExport.shareIntent(context, it) } }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.part_export_share))
                }
                OutlinedButton(
                    onClick = { save.launch(if (forCad) options.fileName(export.name) else "${export.name}.zip") },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.part_export_save)) }
            }
        }
    }
}

/** The file type and, for large models, the number of triangles. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CadChoices(format: CadFormat, onFormat: (CadFormat) -> Unit, details: List<Int>, faces: Int, all: Int, onFaces: (Int) -> Unit) {
    FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (f in CadFormat.entries) {
            FilterChip(selected = f == format, onClick = { onFormat(f) }, label = { Text(f.extension.uppercase(Locale.ROOT)) })
        }
    }
    Hint(
        when (format) {
            CadFormat.STEP -> R.string.part_export_step_body
            CadFormat.THREE_MF -> R.string.part_export_3mf_body
            CadFormat.STL -> R.string.part_export_stl_body
            CadFormat.OBJ -> R.string.part_export_obj_body
            CadFormat.PLY -> R.string.part_export_ply_body
            CadFormat.DXF -> R.string.part_export_dxf_body
        },
    )
    if (details.size < 2) return
    Text(stringResource(R.string.part_export_detail), style = MaterialTheme.typography.titleSmall)
    FlowRow(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (d in details) {
            val count = NumberFormat.getIntegerInstance().format(min(d, all))
            FilterChip(
                selected = d == faces,
                onClick = { onFaces(d) },
                label = { Text(if (d >= all) stringResource(R.string.part_export_all_faces, count) else count) },
            )
        }
    }
}

@Composable
private fun Hint(text: Int) = Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

private fun millimetres(v: Double): String = String.format(Locale.getDefault(), if (v < 10) "%.2f" else "%.1f", v)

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
private fun FormatOption(selected: Boolean, title: Int, body: Int, onSelect: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onSelect),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
            Hint(body)
        }
    }
}

package app.strata3d.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.IosShare
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.strata3d.R
import app.strata3d.measure.ui.PhotoMeasureActivity
import app.strata3d.model.LengthFormat
import app.strata3d.model.Mesh
import app.strata3d.model.ModelScale
import app.strata3d.model.UnitSource
import app.strata3d.parts.DimensionKind
import app.strata3d.parts.PartDimension
import app.strata3d.parts.PartInput
import app.strata3d.parts.PartMarkers
import app.strata3d.render.SectionPlane
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import kotlin.math.abs

/** The numbered places on top of the 3D view; they follow the model as it turns. Never takes a touch. */
@Composable
internal fun PartMarkersOverlay(controller: ViewportController, mesh: Mesh, tool: PartToolState, section: SectionPlane?, modifier: Modifier = Modifier) {
    val density = LocalDensity.current.density
    val painter = remember(density) { PartMarkerPainter(density) }
    var hidden by remember(mesh) { mutableStateOf(emptySet<Int>()) }
    LaunchedEffect(mesh, controller, tool.part, section) {
        snapshotFlow { controller.frame }.collectLatest { frame ->
            if (frame == null) return@collectLatest
            delay(150) // Every new frame starts this again, so it only gets through once the view has come to rest.
            hidden = withContext(Dispatchers.Default) {
                val job = coroutineContext[Job]!!
                PartMarkers.hidden(mesh, tool.part.dimensions, frame, section) { !job.isActive }
            }
        }
    }
    Canvas(modifier.clipToBounds()) {
        val current = controller.frame ?: return@Canvas
        drawIntoCanvas { painter.draw(it.nativeCanvas, tool.part, current, hidden, tool.points.map { p -> p.position }) }
    }
}

/** The bar above the toolbar while the part tool is open: what to do next, and how good the scale is. */
@Composable
internal fun PartBar(
    tool: PartToolState,
    scale: ModelScale,
    onPick: (PartPick) -> Unit,
    onCancelPick: () -> Unit,
    onSearch: () -> Unit,
    onShowList: () -> Unit,
    onExport: () -> Unit,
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
        Column(Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.part_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onShowList) {
                    Icon(Icons.AutoMirrored.Outlined.FormatListBulleted, contentDescription = stringResource(R.string.part_list))
                }
                IconButton(onClick = onExport) {
                    Icon(Icons.Outlined.IosShare, contentDescription = stringResource(R.string.part_export))
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.part_close))
                }
            }
            Column(Modifier.padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val picking = tool.picking
                if (picking != null) {
                    PickInstruction(tool, picking, onCancelPick)
                } else {
                    PartStatus(tool, scale)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(onClick = { onPick(PartPick.DISTANCE) }, label = { Text(stringResource(R.string.part_add_distance)) })
                        AssistChip(onClick = { onPick(PartPick.CIRCLE) }, label = { Text(stringResource(R.string.part_add_circle)) })
                        AssistChip(onClick = onSearch, enabled = !tool.searching, label = { Text(stringResource(R.string.part_search_again)) })
                    }
                }
            }
        }
    }
}

@Composable
private fun PickInstruction(tool: PartToolState, picking: PartPick, onCancel: () -> Unit) {
    val text = when {
        picking == PartPick.DISTANCE && tool.points.isEmpty() -> stringResource(R.string.part_pick_distance_1)
        picking == PartPick.DISTANCE -> stringResource(R.string.part_pick_distance_2)
        tool.badCircle -> stringResource(R.string.part_pick_circle_bad)
        else -> stringResource(R.string.part_pick_circle, tool.points.size + 1, picking.points)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
    }
}

@Composable
private fun PartStatus(tool: PartToolState, scale: ModelScale) {
    val part = tool.part
    if (tool.searching) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.part_searching), style = MaterialTheme.typography.bodyMedium)
        }
        return
    }
    val holes = part.dimensions.count { it.detected && it.kind == DimensionKind.HOLE }
    Text(
        when {
            tool.searchFailed -> stringResource(R.string.part_search_failed)
            holes == 0 -> stringResource(R.string.part_no_holes)
            else -> pluralStringResource(R.plurals.part_holes_found, holes, holes)
        },
        style = MaterialTheme.typography.bodyMedium,
    )
    val fit = part.scale
    val doubtful = fit?.doubtful.orEmpty().sorted()
    val worst = part.dimensions.filter { it.number in fit?.used.orEmpty() }.maxOfOrNull { abs(scale.toMm(it.modelSize) - it.sizeMm!!) } ?: 0.0
    Text(
        when {
            doubtful.isNotEmpty() -> pluralStringResource(R.plurals.part_scale_doubtful, doubtful.size, doubtful.joinToString())
            fit != null && fit.used.size > 1 -> stringResource(R.string.part_scale_checked, fit.used.size, LengthFormat.length(worst))
            fit != null -> stringResource(R.string.part_scale_unchecked)
            scale.source == UnitSource.ASSUMED -> stringResource(R.string.part_scale_missing)
            else -> stringResource(R.string.part_scale_own)
        },
        style = MaterialTheme.typography.bodySmall,
        color = if (doubtful.isNotEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun kindLabel(d: PartDimension): String = when (d.kind) {
    DimensionKind.HOLE -> stringResource(if (d.through) R.string.part_kind_through_hole else R.string.part_kind_blind_hole)
    DimensionKind.SHAFT -> stringResource(R.string.part_kind_shaft)
    DimensionKind.CIRCLE -> stringResource(R.string.part_kind_circle)
    DimensionKind.DISTANCE ->
        if (d.from != null && d.to != null) stringResource(R.string.part_kind_distance_between, d.from, d.to)
        else stringResource(R.string.part_kind_distance)
}

/** Enters the measured size of one place. */
@Composable
internal fun PartDimensionDialog(
    dimension: PartDimension,
    /** Already saved, so it can be removed. */
    exists: Boolean,
    scale: ModelScale,
    onSave: (PartDimension) -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    var size by rememberSaveable(dimension.number) { mutableStateOf(dimension.sizeMm?.let(PartMarkerPainter::sizeText).orEmpty()) }
    var depth by rememberSaveable(dimension.number) { mutableStateOf(dimension.depthMm?.let(PartMarkerPainter::sizeText).orEmpty()) }
    var note by rememberSaveable(dimension.number) { mutableStateOf(dimension.note) }
    var forScale by rememberSaveable(dimension.number) { mutableStateOf(dimension.forScale) }
    val sizeMm = PartInput.parseMm(size)
    val depthMm = PartInput.parseMm(depth)
    val sizeWrong = size.isNotBlank() && sizeMm == null
    val depthWrong = depth.isNotBlank() && depthMm == null
    val valid = !sizeWrong && !depthWrong
    val save = {
        if (valid) onSave(dimension.copy(sizeMm = sizeMm, depthMm = depthMm, note = note.trim(), forScale = forScale))
    }
    val camera = rememberLauncherForActivityResult(PhotoMeasureActivity.ForSize()) { mm -> if (mm != null) size = PartMarkerPainter.sizeText(mm) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(dimension.number) { runCatching { focus.requestFocus() } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${dimension.number}. ${kindLabel(dimension)}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (scale.isKnown) stringResource(R.string.part_model_size, LengthFormat.length(scale.toMm(dimension.modelSize)))
                    else stringResource(R.string.part_model_size_unknown),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MmField(
                    size, { size = it }, stringResource(if (dimension.isRound) R.string.part_diameter else R.string.part_distance), sizeWrong,
                    onDone = save, modifier = Modifier.focusRequester(focus), onCamera = { camera.launch(dimension.isRound) },
                )
                dimension.modelDepth?.let { modelDepth ->
                    MmField(
                        depth, { depth = it },
                        stringResource(if (dimension.kind == DimensionKind.SHAFT) R.string.part_length else R.string.part_depth), depthWrong,
                        onDone = save,
                        hint = if (scale.isKnown) stringResource(R.string.part_model_size, LengthFormat.length(scale.toMm(modelDepth))) else null,
                    )
                }
                OutlinedTextField(
                    value = note, onValueChange = { note = it.take(200) },
                    label = { Text(stringResource(R.string.part_note)) },
                    placeholder = { Text(stringResource(R.string.part_note_hint)) },
                    maxLines = 3, modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.part_for_scale), style = MaterialTheme.typography.bodyMedium)
                        Text(
                            stringResource(R.string.part_for_scale_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = forScale, onCheckedChange = { forScale = it })
                }
            }
        },
        confirmButton = { TextButton(onClick = save, enabled = valid) { Text(stringResource(R.string.part_save)) } },
        dismissButton = {
            Row {
                if (exists) TextButton(onClick = onRemove) { Text(stringResource(R.string.part_remove), color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) }
            }
        },
    )
}

@Composable
private fun MmField(
    value: String, onValue: (String) -> Unit, label: String, wrong: Boolean, onDone: () -> Unit, modifier: Modifier = Modifier, hint: String? = null,
    /** Measures the size in a photo instead. */
    onCamera: (() -> Unit)? = null,
) {
    val support = if (wrong) stringResource(R.string.part_not_a_size) else hint
    OutlinedTextField(
        value = value, onValueChange = onValue,
        label = { Text(label) },
        suffix = { Text("mm") },
        trailingIcon = onCamera?.let {
            { IconButton(onClick = it) { Icon(Icons.Outlined.PhotoCamera, contentDescription = stringResource(R.string.photosize_photo_short)) } }
        },
        singleLine = true,
        isError = wrong,
        supportingText = support?.let { { Text(it) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = modifier.fillMaxWidth(),
    )
}

/** Every place with its number, entered size and size in the model. Also reaches places that are hard to tap. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PartListSheet(tool: PartToolState, scale: ModelScale, onEdit: (Int) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding()) {
            item {
                Text(
                    stringResource(R.string.part_list),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp),
                )
            }
            if (tool.part.dimensions.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.part_list_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                    )
                }
            }
            items(tool.part.dimensions, key = { it.number }) { d ->
                PartListRow(d, d.number in tool.part.scale?.doubtful.orEmpty(), scale) { onEdit(d.number) }
            }
        }
    }
}

@Composable
private fun PartListRow(d: PartDimension, doubtful: Boolean, scale: ModelScale, onClick: () -> Unit) {
    val color = Color(
        when {
            doubtful -> PartMarkerPainter.DOUBTFUL
            d.sizeMm != null -> PartMarkerPainter.ENTERED
            else -> PartMarkerPainter.OPEN
        },
    )
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(28.dp).background(color, CircleShape), contentAlignment = Alignment.Center) {
            Text(d.number.toString(), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = Color(0xFF10141A))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(kindLabel(d), style = MaterialTheme.typography.bodyLarge)
            val inModel = if (scale.isKnown) stringResource(R.string.part_model_size, LengthFormat.length(scale.toMm(d.modelSize))) else null
            val lines = listOfNotNull(if (doubtful) stringResource(R.string.part_doubtful) else null, inModel, d.note.takeIf { it.isNotBlank() })
            for (line in lines) Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Text(
            d.sizeMm?.let { (if (d.isRound) "Ø " else "") + PartMarkerPainter.sizeText(it) + " mm" } ?: stringResource(R.string.part_enter),
            style = MaterialTheme.typography.labelLarge,
            color = if (d.sizeMm != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary,
        )
    }
}

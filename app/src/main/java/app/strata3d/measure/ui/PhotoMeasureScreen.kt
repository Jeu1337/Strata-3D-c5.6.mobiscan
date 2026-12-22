package app.strata3d.measure.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.strata3d.R
import app.strata3d.measure.Pixel
import app.strata3d.measure.PlanePoint
import app.strata3d.measure.SizeText
import app.strata3d.measure.ui.PhotoMeasureState.Problem
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

private val Selected = Color(0xFFFFC145)
private val Ink = Color(0xFF10141A)

/** The photo with the card's outline and the sizes; taps and drags measure in it. [onUse] is set when one size is wanted. */
@Composable
internal fun PhotoMeasureScreen(viewModel: PhotoMeasureViewModel, state: PhotoMeasureState, onUse: ((Double) -> Unit)?, onClose: () -> Unit) {
    var heightOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.photosize_close), tint = OnMeasureScrim) }
            Text(stringResource(R.string.photosize_photo), color = OnMeasureScrim, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = 4.dp))
            IconButton(onClick = viewModel::retake) {
                Icon(Icons.Outlined.PhotoCamera, contentDescription = stringResource(R.string.photosize_retake), tint = OnMeasureScrim)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (state.photo != null) PhotoWithSizes(viewModel, state)
            if (state.loading || state.searching) CircularProgressIndicator(Modifier.align(Alignment.Center), color = MeasureCyan)
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    instruction(state), style = MaterialTheme.typography.bodyMedium,
                    color = if (state.problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.heightIn(min = 40.dp),
                )
                if (state.card != null) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(state.kind == SizeKind.DISTANCE && !state.adjusting, { viewModel.setKind(SizeKind.DISTANCE) }, { Text(stringResource(R.string.photosize_distance)) })
                        FilterChip(state.kind == SizeKind.ROUND && !state.adjusting, { viewModel.setKind(SizeKind.ROUND) }, { Text(stringResource(R.string.photosize_round)) })
                        FilterChip(state.adjusting, viewModel::toggleAdjusting, { Text(stringResource(R.string.photosize_card)) })
                        AssistChip({ heightOpen = true }, { Text(stringResource(R.string.photosize_height, SizeText.height(state.current?.height ?: state.height))) })
                    }
                    Sizes(viewModel, state)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CopyButton(state)
                        if (onUse != null) {
                            val length = state.current?.length
                            Spacer(Modifier.weight(1f))
                            Button(onClick = { length?.let { onUse(it.mm) } }, enabled = length != null) {
                                Text(if (length != null) stringResource(R.string.photosize_use, SizeText.number(length) + " mm") else stringResource(R.string.photosize_use_none))
                            }
                        }
                    }
                }
            }
        }
    }
    if (heightOpen) {
        HeightDialog(state.current?.height ?: state.height, onApply = { heightOpen = false; viewModel.setHeight(it) }, onDismiss = { heightOpen = false })
    }
}

@Composable
private fun instruction(s: PhotoMeasureState): String = stringResource(
    when {
        s.loading || s.searching -> R.string.photosize_searching
        s.problem == Problem.NO_CARD -> R.string.photosize_no_card
        s.problem == Problem.NO_CARD_HERE -> R.string.photosize_no_card_here
        s.problem == Problem.NO_ROUND -> R.string.photosize_no_round
        s.problem == Problem.BESIDE_PLANE -> R.string.photosize_beside
        s.problem == Problem.PHOTO -> R.string.photosize_photo_failed
        s.adjusting -> R.string.photosize_adjust_hint
        s.start != null -> R.string.photosize_tap_second
        s.current?.exact == false -> if (s.current?.kind == SizeKind.ROUND) R.string.photosize_not_exact_round else R.string.photosize_not_exact
        s.current != null -> if (s.current?.kind == SizeKind.ROUND) R.string.photosize_drag_round else R.string.photosize_drag
        // The outline was drawn by the app, so it has to be looked at before the first size.
        s.sizes.isEmpty() -> if (s.kind == SizeKind.ROUND) R.string.photosize_check_card_round else R.string.photosize_check_card
        s.kind == SizeKind.ROUND -> R.string.photosize_tap_round
        else -> R.string.photosize_tap_first
    },
)

@Composable
private fun sizeText(s: PhotoSize): String {
    val length = s.length ?: return "–"
    return (if (s.kind == SizeKind.ROUND) "Ø " else "") + stringResource(R.string.photosize_size, SizeText.number(length), SizeText.plusMinus(length))
}

@Composable
private fun Sizes(viewModel: PhotoMeasureViewModel, state: PhotoMeasureState) {
    // Always as high as with sizes in it, so that the photo doesn't move under the finger when the first one appears.
    Row(Modifier.heightIn(min = 48.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (s in state.sizes.asReversed()) {
            InputChip(
                selected = s.number == state.selected,
                onClick = { viewModel.select(if (s.number == state.selected) null else s.number) },
                label = { Text("${s.number}: ${sizeText(s)}") },
                trailingIcon = {
                    IconButton(onClick = { viewModel.remove(s.number) }, modifier = Modifier.size(24.dp)) {
                        Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.photosize_remove, s.number), modifier = Modifier.size(16.dp))
                    }
                },
            )
        }
    }
}

@Composable
private fun CopyButton(state: PhotoMeasureState) {
    val context = LocalContext.current
    val texts = state.sizes.map { "${it.number}: ${sizeText(it)}" }
    var copied by remember(texts) { mutableStateOf(false) }
    val title = stringResource(R.string.photosize_photo)
    OutlinedButton(
        onClick = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(title, texts.joinToString("\n")))
            copied = true
        },
        enabled = texts.isNotEmpty(),
    ) { Text(stringResource(if (copied) R.string.photosize_copied else R.string.photosize_copy)) }
}

@Composable
private fun HeightDialog(height: Double, onApply: (Double) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(if (height == 0.0) "" else SizeText.height(height)) }
    val value = if (text.isBlank()) 0.0 else SizeText.parseHeight(text)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.photosize_height_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.photosize_height_body))
                OutlinedTextField(
                    value = text, onValueChange = { text = it.take(12) }, singleLine = true, suffix = { Text("mm") },
                    placeholder = { Text("0") }, isError = value == null,
                    supportingText = if (value == null) { { Text(stringResource(R.string.photosize_height_wrong)) } } else null,
                    // Not a decimal keyboard: many of those have no minus sign.
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                    modifier = Modifier.width(200.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { value?.let(onApply) }, enabled = value != null) { Text(stringResource(R.string.photosize_apply)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Where the photo is on the screen. */
private class Placing(val scale: Float, val left: Float, val top: Float) {
    fun toScreen(p: Pixel) = Offset(left + (p.x.toFloat() + 0.5f) * scale, top + (p.y.toFloat() + 0.5f) * scale)
    fun toPhoto(o: Offset) = Pixel(((o.x - left) / scale - 0.5f).toDouble(), ((o.y - top) / scale - 0.5f).toDouble())
}

@Composable
private fun PhotoWithSizes(viewModel: PhotoMeasureViewModel, state: PhotoMeasureState) {
    val photo = state.photo ?: return
    val image = remember(photo) { photo.bitmap.asImageBitmap() }
    var zoom by remember(photo) { mutableFloatStateOf(1f) }
    var shift by remember(photo) { mutableStateOf(Offset.Zero) }
    var held by remember(photo) { mutableStateOf<Grip?>(null) }
    val density = LocalDensity.current.density
    val slop = LocalViewConfiguration.current.touchSlop
    val description = stringResource(R.string.photosize_card_desc)
    val label = remember(density) { Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14 * density; textAlign = Paint.Align.CENTER; isFakeBoldText = true } }
    val texts = state.sizes.associate { it.number to sizeText(it) }

    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val w = constraints.maxWidth.toFloat(); val h = constraints.maxHeight.toFloat()
        val fit = min(w / image.width, h / image.height)
        val scale = fit * zoom
        // The photo stays in the middle, or covers the view when it is larger.
        fun kept(o: Offset, s: Float) = Offset(
            max(0f, (image.width * s - w) / 2).let { o.x.coerceIn(-it, it) }, max(0f, (image.height * s - h) / 2).let { o.y.coerceIn(-it, it) },
        )
        val at = kept(shift, scale)
        val placing = Placing(scale, (w - image.width * scale) / 2 + at.x, (h - image.height * scale) / 2 + at.y)
        val latestPlacing by rememberUpdatedState(placing)
        val latest by rememberUpdatedState(state)
        // How close, in photo pixels, an edge has to be to be meant: closer the more the photo is enlarged.
        fun reach() = (SNAP_DP * density / latestPlacing.scale).toDouble().coerceIn(3.0, 60.0)

        Canvas(
            Modifier.fillMaxSize().semantics { contentDescription = description }.pointerInput(photo) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val grip = nearest(viewModel, latest, latestPlacing, down.position, GRIP_DP * density)
                    val offset = grip?.let { latestPlacing.toScreen(it.second) - down.position } ?: Offset.Zero
                    var moved = false
                    var fingers = 1
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        fingers = max(fingers, pressed.size)
                        if (pressed.isEmpty()) break
                        if (!moved && (fingers > 1 || (pressed[0].position - down.position).getDistance() > slop)) moved = true
                        if (!moved) continue
                        if (grip != null && fingers == 1) {
                            held = grip.first
                            viewModel.drag(grip.first, latestPlacing.toPhoto(pressed[0].position + offset))
                        } else if (held == null) {
                            val old = latestPlacing.scale
                            val next = (zoom * event.calculateZoom()).coerceIn(1f, MOST_ZOOM)
                            val c = event.calculateCentroid(useCurrent = false).takeIf { it != Offset.Unspecified } ?: pressed[0].position
                            val centre = Offset(w / 2, h / 2)
                            // The place under the fingers stays there.
                            shift = kept((shift - (c - centre)) * (next / zoom) + (c - centre) + event.calculatePan(), fit * next)
                            if (old > 0) zoom = next
                        }
                        event.changes.forEach { c: PointerInputChange -> if (c.positionChanged()) c.consume() }
                    }
                    val dropped = held
                    held = null
                    if (dropped != null) viewModel.drop(dropped, reach())
                    else if (!moved) viewModel.tap(latestPlacing.toPhoto(down.position), reach())
                }
            },
        ) {
            drawPhoto(image, placing)
            drawCard(state, placing)
            // Only the selected size is written out; the others would cover the part. Their numbers lead to the list.
            for (s in state.sizes.sortedBy { it.number == state.selected }) {
                drawSize(viewModel, state, s, placing, if (s.number == state.selected) texts.getValue(s.number) else s.number.toString(), label)
            }
            state.start?.let { drawEnd(placing.toScreen(it), Selected, true) }
            val grip = held
            if (grip != null) position(viewModel, state, grip)?.let { drawLoupe(image, it, placing) }
        }
    }
}

private fun position(viewModel: PhotoMeasureViewModel, s: PhotoMeasureState, grip: Grip): Pixel? = when (grip) {
    is Grip.Corner -> s.outline.getOrNull(grip.index)
    is Grip.End -> s.sizes.firstOrNull { it.number == grip.number }?.let { if (grip.second) it.b else it.a }
    is Grip.Rim -> s.sizes.firstOrNull { it.number == grip.number }?.let(viewModel::rim)
}

/** What can be dragged now: the card's corners, or the ends of the selected size. */
private fun nearest(viewModel: PhotoMeasureViewModel, s: PhotoMeasureState, placing: Placing, at: Offset, reach: Float): Pair<Grip, Pixel>? {
    val size = s.current
    val grips = when {
        s.adjusting -> s.outline.indices.map { Grip.Corner(it) }
        s.start != null || size == null -> emptyList()
        size.kind == SizeKind.ROUND -> listOf(Grip.Rim(size.number))
        else -> listOf(Grip.End(size.number, false), Grip.End(size.number, true))
    }
    return grips.mapNotNull { g -> position(viewModel, s, g)?.let { g to it } }
        .minByOrNull { (placing.toScreen(it.second) - at).getDistance() }?.takeIf { (placing.toScreen(it.second) - at).getDistance() <= reach }
}

private fun DrawScope.drawPhoto(image: ImageBitmap, p: Placing) = drawImage(
    image, dstOffset = IntOffset(p.left.toInt(), p.top.toInt()),
    dstSize = IntSize((image.width * p.scale).toInt(), (image.height * p.scale).toInt()),
    filterQuality = if (p.scale > 2) FilterQuality.None else FilterQuality.Medium,
)

private fun DrawScope.drawCard(s: PhotoMeasureState, p: Placing) {
    if (s.outline.size != 4 || s.searching) return
    val c = s.outline.map(p::toScreen)
    val color = if (s.card != null) MeasureCyan else Selected
    for (i in 0..3) drawLine(color, c[i], c[(i + 1) % 4], strokeWidth = 1.5.dp.toPx())
    if (s.adjusting) for (corner in c) drawEnd(corner, color, true)
}

private fun DrawScope.drawEnd(at: Offset, color: Color, large: Boolean) {
    val r = (if (large) 9 else 5).dp.toPx()
    drawCircle(Ink, r + 1.dp.toPx(), at, style = Stroke(3.5.dp.toPx()))
    drawCircle(color, r + 1.dp.toPx(), at, style = Stroke(2.dp.toPx()))
}

private fun DrawScope.drawSize(viewModel: PhotoMeasureViewModel, state: PhotoMeasureState, s: PhotoSize, p: Placing, text: String, label: Paint) {
    val selected = s.number == state.selected
    val color = if (selected) Selected else MeasureCyan
    val middle: Offset
    if (s.kind == SizeKind.ROUND) {
        val round = s.round ?: return
        val pose = state.card?.pose ?: return
        val path = Path()
        for (i in 0..CIRCLE_STEPS) {
            val a = 2 * PI * i / CIRCLE_STEPS
            val o = p.toScreen(pose.toPhoto(PlanePoint(round.centre.x + round.radius * cos(a), round.centre.y + round.radius * sin(a)), s.height) ?: return)
            if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y)
        }
        drawPath(path, Ink, style = Stroke(4.dp.toPx()))
        drawPath(path, color, style = Stroke(2.dp.toPx()))
        val c = p.toScreen(s.a)
        val t = 5.dp.toPx()
        drawLine(color, c - Offset(t, 0f), c + Offset(t, 0f), 1.5.dp.toPx()); drawLine(color, c - Offset(0f, t), c + Offset(0f, t), 1.5.dp.toPx())
        if (selected) viewModel.rim(s)?.let { drawEnd(p.toScreen(it), color, true) }
        middle = Offset(c.x, path.getBounds().bottom + 16.dp.toPx())
    } else {
        val a = p.toScreen(s.a); val b = p.toScreen(s.b)
        drawLine(Ink, a, b, 4.dp.toPx()); drawLine(color, a, b, 2.dp.toPx())
        drawEnd(a, color, selected); drawEnd(b, color, selected)
        middle = (a + b) / 2f
    }
    val width = label.measureText(text) + 12.dp.toPx(); val height = 22.dp.toPx()
    drawRoundRect(color, middle - Offset(width / 2, height / 2), Size(width, height), androidx.compose.ui.geometry.CornerRadius(6.dp.toPx()))
    label.color = android.graphics.Color.rgb(16, 20, 26)
    drawContext.canvas.nativeCanvas.drawText(text, middle.x, middle.y + 5.dp.toPx(), label)
}

/** The place under the finger, enlarged in the corner that is further away. */
private fun DrawScope.drawLoupe(image: ImageBitmap, at: Pixel, p: Placing) {
    val r = 62.dp.toPx()
    val gap = 12.dp.toPx()
    val on = p.toScreen(at)
    val c = Offset(if (on.x < size.width / 2) size.width - r - gap else r + gap, r + gap)
    val zoom = max(p.scale * 3, 2.dp.toPx())
    val circle = Path().apply { addOval(Rect(c, r)) }
    clipPath(circle) {
        drawRect(Color.Black, c - Offset(r, r), Size(2 * r, 2 * r))
        val left = c.x - (at.x.toFloat() + 0.5f) * zoom; val top = c.y - (at.y.toFloat() + 0.5f) * zoom
        // Only the visible part, so that the enlarged photo never gets too large to draw.
        val x0 = ((c.x - r - left) / zoom).toInt().coerceIn(0, image.width - 1); val y0 = ((c.y - r - top) / zoom).toInt().coerceIn(0, image.height - 1)
        val x1 = ((c.x + r - left) / zoom).toInt().plus(1).coerceIn(x0 + 1, image.width); val y1 = ((c.y + r - top) / zoom).toInt().plus(1).coerceIn(y0 + 1, image.height)
        drawImage(
            image, IntOffset(x0, y0), IntSize(x1 - x0, y1 - y0), IntOffset((left + x0 * zoom).toInt(), (top + y0 * zoom).toInt()),
            IntSize(((x1 - x0) * zoom).toInt(), ((y1 - y0) * zoom).toInt()), filterQuality = FilterQuality.Low,
        )
        drawLine(Selected, c - Offset(r, 0f), c + Offset(r, 0f), 1.dp.toPx())
        drawLine(Selected, c - Offset(0f, r), c + Offset(0f, r), 1.dp.toPx())
    }
    drawCircle(OnMeasureScrim, r, c, style = Stroke(2.dp.toPx()))
}

private const val SNAP_DP = 14f
private const val GRIP_DP = 28f
private const val MOST_ZOOM = 12f
private const val CIRCLE_STEPS = 60

package app.strata3d.measure.ui

import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.strata3d.R
import app.strata3d.capture.camera.LensData
import app.strata3d.measure.FreeMeasuring

internal val MeasureCyan = Color(0xFF01B2C6)
internal val MeasureScrim = Color(0x99000000)
internal val OnMeasureScrim = Color(0xFFF1EFE8)

/** Takes the photo to measure in, or picks one from the gallery. */
@Composable
internal fun PhotoCameraScreen(viewModel: PhotoMeasureViewModel, state: PhotoMeasureState, offerFree: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val free = remember { FreeMeasuring.intent(context) }
    val owner = LocalLifecycleOwner.current
    val capture = remember {
        val ratio = AspectRatioStrategy(AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO)
        ImageCapture.Builder()
            // The phone then also corrects what the lens bends, where it can.
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build())
            .setJpegQuality(97)
            .build()
    }
    var lens by remember { mutableStateOf<LensData?>(null) }
    var failed by remember { mutableStateOf(false) }
    var taking by remember { mutableStateOf(false) }
    val view = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    DisposableEffect(owner) {
        var provider: ProcessCameraProvider? = null
        var gone = false
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (gone) return@addListener
            try {
                val ratio = AspectRatioStrategy(AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO)
                val preview = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(ratio).build()).build()
                val p = future.get().also { provider = it }
                p.unbindAll()
                val camera = p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                preview.surfaceProvider = view.surfaceProvider
                lens = LensData.of(camera.cameraInfo)
            } catch (e: Exception) {
                Log.e("PhotoMeasure", "camera", e)
                failed = true
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose { gone = true; provider?.unbindAll() }
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri -> uri?.let(viewModel::import) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            IconButton(onClick = onClose, modifier = Modifier.padding(8.dp)) {
                Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.photosize_close), tint = OnMeasureScrim)
            }
            Column(Modifier.padding(horizontal = 16.dp).background(MeasureScrim, RoundedCornerShape(12.dp)).padding(12.dp)) {
                Text(
                    stringResource(
                        when {
                            failed -> R.string.photosize_camera_failed
                            state.problem == PhotoMeasureState.Problem.PHOTO -> R.string.photosize_photo_failed
                            else -> R.string.photosize_camera_hint
                        },
                    ),
                    color = OnMeasureScrim, fontSize = 15.sp,
                )
                Text(stringResource(R.string.photosize_camera_privacy), color = OnMeasureScrim, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            }
            Spacer(Modifier.weight(1f))
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    Column(
                        Modifier.clickable(enabled = !taking) { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }.padding(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(Icons.Outlined.PhotoLibrary, contentDescription = null, tint = OnMeasureScrim)
                        Text(stringResource(R.string.photosize_gallery), color = OnMeasureScrim, fontSize = 12.sp, textAlign = TextAlign.Center)
                    }
                }
                val ready = lens != null && !taking
                val description = stringResource(R.string.photosize_shoot)
                Box(
                    Modifier.size(76.dp).semantics { contentDescription = description }.clickable(enabled = ready) {
                        taking = true
                        val options = ImageCapture.OutputFileOptions.Builder(viewModel.file).build()
                        capture.takePicture(options, ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageSavedCallback {
                            override fun onImageSaved(output: ImageCapture.OutputFileResults) = viewModel.open(lens)
                            override fun onError(e: ImageCaptureException) {
                                Log.e("PhotoMeasure", "photo ${e.imageCaptureError}", e)
                                taking = false
                            }
                        })
                    },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val stroke = 3.dp.toPx()
                        val r = size.minDimension / 2 - stroke
                        drawCircle(OnMeasureScrim, r, style = Stroke(stroke))
                        drawCircle(if (ready) Color.White else Color(0xFF9AA0A6), r - 6.dp.toPx())
                    }
                    if (taking) CircularProgressIndicator(Modifier.size(28.dp), color = MeasureCyan)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    // Another screen that waits for one size gets an exact one.
                    if (offerFree) free?.let { TextButton(onClick = { context.startActivity(it) }) { Text(stringResource(R.string.photosize_free), color = OnMeasureScrim) } }
                }
            }
        }
    }
}

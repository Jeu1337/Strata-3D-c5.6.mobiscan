package app.strata3d.ar

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Paint
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException
import kotlin.math.roundToInt

private val Cyan = Color(0xFF01B2C6)
private val Yellow = Color(0xFFFFC145)
private val Ink = Color(0xFF10141A)
private val Scrim = Color(0x99000000)
private val OnScrim = Color(0xFFF1EFE8)

/** Measures distances by pointing the phone at things, without a card in the picture. */
class ArMeasureActivity : ComponentActivity() {
    private lateinit var measurer: ArMeasurer
    private var surface: GLSurfaceView? = null
    private var session: Session? = null
    private var installAsked = false
    private var problem by mutableStateOf<String?>(null)
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) problem = getString(R.string.ar_no_permission)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = dark, navigationBarStyle = dark)
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        installAsked = savedInstanceState?.getBoolean(ASKED) == true
        measurer = ArMeasurer(resources.displayMetrics.density)
        surface = GLSurfaceView(this).apply {
            preserveEGLContextOnPause = true
            setEGLContextClientVersion(2)
            setRenderer(measurer)
        }
        setContent { MaterialTheme(darkColorScheme(primary = Cyan)) { Screen() } }
        if (!cameraAllowed()) permission.launch(Manifest.permission.CAMERA)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(ASKED, installAsked)
    }

    private fun cameraAllowed() = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    override fun onResume() {
        super.onResume()
        surface?.onResume()
        // Comes back here once the permission dialog or the installation is done.
        if (!cameraAllowed()) return
        try {
            if (session == null) {
                if (ArCoreApk.getInstance().requestInstall(this, !installAsked) == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                    installAsked = true
                    return
                }
                session = Session(this).also(::configure)
            }
            session?.resume()
            @Suppress("DEPRECATION")
            measurer.rotation = windowManager.defaultDisplay.rotation
            measurer.session = session
            problem = null
        } catch (e: Exception) {
            Log.e("ArMeasure", "start", e)
            problem = when (e) {
                is UnavailableDeviceNotCompatibleException -> getString(R.string.ar_unsupported)
                is UnavailableUserDeclinedInstallationException, is UnavailableArcoreNotInstalledException, is UnavailableApkTooOldException ->
                    getString(R.string.ar_not_installed)
                // ARCore wanted to open its page in the store, and this phone has no store.
                else -> if (e.cause is ActivityNotFoundException) getString(R.string.ar_not_installed) else getString(R.string.ar_failed, e.javaClass.simpleName)
            }
        }
    }

    private fun configure(s: Session) {
        s.configure(
            Config(s).apply {
                planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
                focusMode = Config.FocusMode.AUTO
                updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
                lightEstimationMode = Config.LightEstimationMode.DISABLED
                if (s.isDepthModeSupported(Config.DepthMode.AUTOMATIC)) depthMode = Config.DepthMode.AUTOMATIC
            },
        )
    }

    override fun onPause() {
        super.onPause()
        // The GL thread first: it must not ask a paused session for a picture.
        measurer.session = null
        surface?.onPause()
        session?.pause()
    }

    override fun onDestroy() {
        session?.close()
        session = null
        super.onDestroy()
    }

    @Composable
    private fun Screen() {
        val view by measurer.view.collectAsStateWithLifecycle()
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(factory = { surface!! }, modifier = Modifier.fillMaxSize())
            if (problem == null) Distances(view)
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = ::finish) { Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.ar_close), tint = OnScrim) }
                    Spacer(Modifier.weight(1f))
                    if (view.lines.isNotEmpty()) {
                        TextButton(onClick = measurer::undo) { Text(stringResource(R.string.ar_undo)) }
                        TextButton(onClick = measurer::clear) { Text(stringResource(R.string.ar_clear)) }
                    }
                }
                Text(
                    stringResource(R.string.ar_rough), color = OnScrim, fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 16.dp).background(Scrim, RoundedCornerShape(12.dp)).padding(10.dp),
                )
                Spacer(Modifier.weight(1f))
                Text(
                    problem ?: hint(view.hint), color = OnScrim, fontSize = 15.sp,
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 16.dp).background(Scrim, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
                )
                Row(Modifier.fillMaxWidth().padding(24.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    val ready = problem == null && view.aiming && view.hint != ArView.Hint.HOLD
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier.size(76.dp).clip(CircleShape).background(if (ready) Color.White else Color(0xFF9AA0A6)).clickable(enabled = ready, onClick = measurer::place),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Outlined.Add, contentDescription = stringResource(R.string.ar_place), tint = Ink, modifier = Modifier.size(36.dp)) }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        val done = view.lines.filter { !it.open }.map { stringResource(R.string.ar_size, it.mm.roundToInt()) }
                        if (done.isNotEmpty()) TextButton(onClick = { copy(done) }) { Text(stringResource(R.string.ar_copy)) }
                    }
                }
            }
        }
    }

    private fun copy(sizes: List<String>) {
        getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(getString(R.string.ar_title), sizes.joinToString("\n")))
    }

    @Composable
    private fun hint(h: ArView.Hint) = stringResource(
        when (h) {
            ArView.Hint.STARTING -> R.string.ar_starting
            ArView.Hint.LOOK_AROUND -> R.string.ar_look_around
            ArView.Hint.FIRST -> R.string.ar_first
            ArView.Hint.SECOND -> R.string.ar_second
            ArView.Hint.HOLD -> R.string.ar_hold
            ArView.Hint.DARK -> R.string.ar_dark
            ArView.Hint.FAST -> R.string.ar_fast
            ArView.Hint.PLAIN -> R.string.ar_plain
        },
    )

    private companion object { const val ASKED = "installAsked" }
}

/** The measured distances and the circle in the middle that shows where the next point goes. */
@Composable
private fun Distances(view: ArView) {
    val density = LocalDensity.current.density
    val label = remember(density) { Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15 * density; textAlign = Paint.Align.CENTER; isFakeBoldText = true; color = android.graphics.Color.rgb(16, 20, 26) } }
    val texts = view.lines.map { stringResource(R.string.ar_size, it.mm.roundToInt()) }
    Canvas(Modifier.fillMaxSize()) {
        for ((line, text) in view.lines.zip(texts)) drawDistance(line, text, label)
        // Closed on a surface, broken while there is nothing to measure.
        val r = 14.dp.toPx()
        val color = if (view.aiming) Color.White else OnScrim.copy(alpha = 0.6f)
        if (view.aiming) drawCircle(color, r, style = Stroke(2.dp.toPx()))
        else for (i in 0..3) drawArc(color, i * 90f + 15f, 60f, false, center - Offset(r, r), Size(2 * r, 2 * r), style = Stroke(2.dp.toPx()))
        drawCircle(color, 2.dp.toPx())
    }
}

private fun DrawScope.drawDistance(line: ArView.Line, text: String, label: Paint) {
    val color = if (line.open) Yellow else Cyan
    val a = line.from?.let { Offset(it.first, it.second) }; val b = line.to?.let { Offset(it.first, it.second) }
    for (end in listOfNotNull(a, if (line.open) null else b)) { drawCircle(Ink, 6.dp.toPx(), end); drawCircle(color, 4.5.dp.toPx(), end) }
    if (a == null || b == null) return
    drawLine(Ink, a, b, 5.dp.toPx()); drawLine(color, a, b, 2.5.dp.toPx())
    val middle = (a + b) / 2f - Offset(0f, 22.dp.toPx())
    val width = label.measureText(text) + 14.dp.toPx(); val height = 24.dp.toPx()
    drawRoundRect(color, middle - Offset(width / 2, height / 2), Size(width, height), CornerRadius(6.dp.toPx()))
    drawContext.canvas.nativeCanvas.drawText(text, middle.x, middle.y + 5.dp.toPx(), label)
}

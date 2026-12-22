package app.strata3d.measure.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.strata3d.capture.ui.Preflight
import app.strata3d.ui.theme.StrataTheme

/**
 * Measures in a photo: a bank card in it gives the scale. Opened on its own, or by [ForSize] to measure one size that
 * another screen asks for.
 */
class PhotoMeasureActivity : ComponentActivity() {

    private val measuring: PhotoMeasureViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val dark = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = dark, navigationBarStyle = dark)
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_ROUND, false)) measuring.setKind(SizeKind.ROUND)
        val onUse: ((Double) -> Unit)? = if (!intent.getBooleanExtra(EXTRA_FOR_SIZE, false)) null else { mm ->
            setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_SIZE_MM, mm))
            finish()
        }
        setContent {
            val state by measuring.state.collectAsStateWithLifecycle()
            var allowed by remember { mutableStateOf(false) }
            // Always dark, so that nothing around the photo dazzles.
            StrataTheme(darkTheme = true) {
                when {
                    state.photo != null || state.loading -> {
                        BackHandler { measuring.retake() }
                        PhotoMeasureScreen(measuring, state, onUse, onClose = ::finish)
                    }
                    !allowed -> Preflight(onReady = { allowed = true }, onBack = ::finish)
                    else -> PhotoCameraScreen(measuring, state, offerFree = onUse == null, onClose = ::finish)
                }
            }
        }
    }

    /** Measures one size in mm; true when it is a diameter. Null when none was chosen. */
    class ForSize : ActivityResultContract<Boolean, Double?>() {
        override fun createIntent(context: Context, input: Boolean): Intent =
            Intent(context, PhotoMeasureActivity::class.java).putExtra(EXTRA_FOR_SIZE, true).putExtra(EXTRA_ROUND, input)

        override fun parseResult(resultCode: Int, intent: Intent?): Double? =
            if (resultCode == Activity.RESULT_OK) intent?.getDoubleExtra(EXTRA_SIZE_MM, 0.0)?.takeIf { it > 0 } else null
    }

    private companion object {
        const val EXTRA_FOR_SIZE = "app.strata3d.measure.FOR_SIZE"
        const val EXTRA_ROUND = "app.strata3d.measure.ROUND"
        const val EXTRA_SIZE_MM = "app.strata3d.measure.SIZE_MM"
    }
}

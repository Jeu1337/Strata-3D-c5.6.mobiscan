package app.strata3d.ar

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.Log
import com.google.ar.core.Anchor
import com.google.ar.core.DepthPoint
import com.google.ar.core.Frame
import com.google.ar.core.HitResult
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.hypot

/** What the screen shows over the camera picture. */
internal data class ArView(
    val hint: Hint = Hint.STARTING,
    /** The circle in the middle lies on something. */
    val aiming: Boolean = false,
    val lines: List<Line> = emptyList(),
) {
    enum class Hint { STARTING, LOOK_AROUND, FIRST, SECOND, HOLD, DARK, FAST, PLAIN }

    /** A distance on the screen in pixels. The ends are null while they are behind the camera; [open]: not finished yet. */
    data class Line(val from: Pair<Float, Float>?, val to: Pair<Float, Float>?, val mm: Double, val open: Boolean)
}

/**
 * Runs ARCore and keeps the measured points. Everything that touches the [session] happens on the GL thread; the screen
 * calls [place], [undo] and [clear], which wait in a queue until the next picture.
 */
internal class ArMeasurer(private val density: Float) : GLSurfaceView.Renderer {
    /** Set while the session runs. */
    @Volatile var session: Session? = null
    @Volatile var rotation = 0

    private val _view = MutableStateFlow(ArView())
    val view: StateFlow<ArView> = _view.asStateFlow()

    private class Distance(val from: Anchor, var to: Anchor? = null)

    private val distances = ArrayList<Distance>()
    private var collecting: SteadyPoint? = null
    private val todo = ConcurrentLinkedQueue<() -> Unit>()
    private var picture: CameraPicture? = null
    private var width = 0
    private var height = 0
    private val matrices = FloatArray(48)

    fun place() { todo += { if (collecting == null) collecting = SteadyPoint() } }

    fun undo() {
        todo += {
            collecting = null
            val last = distances.lastOrNull()
            if (last != null) {
                val to = last.to
                if (to != null) { to.detach(); last.to = null } else { last.from.detach(); distances.removeAt(distances.lastIndex) }
            }
        }
    }

    fun clear() {
        todo += {
            collecting = null
            for (d in distances) { d.from.detach(); d.to?.detach() }
            distances.clear()
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) { picture = CameraPicture() }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        this.width = width; this.height = height
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val session = session ?: return
        val picture = picture ?: return
        try {
            session.setCameraTextureName(picture.texture)
            session.setDisplayGeometry(rotation, width, height)
            val frame = session.update()
            picture.draw(frame)
            measure(session, frame)
        } catch (e: Exception) {
            // One lost picture is no reason to stop.
            Log.w("ArMeasurer", "frame", e)
        }
    }

    private fun measure(session: Session, frame: Frame) {
        while (true) (todo.poll() ?: break)()
        val camera = frame.camera
        if (camera.trackingState != TrackingState.TRACKING) {
            _view.value = _view.value.copy(aiming = false, hint = when (camera.trackingFailureReason) {
                TrackingFailureReason.INSUFFICIENT_LIGHT -> ArView.Hint.DARK
                TrackingFailureReason.EXCESSIVE_MOTION -> ArView.Hint.FAST
                TrackingFailureReason.INSUFFICIENT_FEATURES -> ArView.Hint.PLAIN
                else -> ArView.Hint.LOOK_AROUND
            })
            return
        }
        camera.getProjectionMatrix(matrices, 0, 0.05f, 50f)
        camera.getViewMatrix(matrices, 16)
        Matrix.multiplyMM(matrices, 32, matrices, 0, matrices, 16)
        val screen = ScreenView(matrices.copyOfRange(32, 48), width.toFloat(), height.toFloat())

        val hit = aimedAt(frame)
        val snapped = nearEnd(screen)
        val aim = snapped ?: hit?.hitPose?.point()
        collecting?.let { steady ->
            // An end that is there already is taken as it is.
            val place = snapped ?: steady.add(aim)
            if (place != null) { add(session, place); collecting = null } else if (steady.lost) collecting = null
        }
        val lines = distances.map { d ->
            val from = d.from.pose.point()
            val to = d.to?.pose?.point() ?: aim
            ArView.Line(screen.place(from), to?.let(screen::place), (to?.distanceTo(from) ?: 0f) * 1000.0, open = d.to == null)
        }
        val open = distances.lastOrNull()?.to == null && distances.isNotEmpty()
        val hint = when {
            collecting != null -> ArView.Hint.HOLD
            aim == null -> ArView.Hint.LOOK_AROUND
            open -> ArView.Hint.SECOND
            else -> ArView.Hint.FIRST
        }
        _view.value = ArView(hint, aim != null, lines)
    }

    private fun add(session: Session, p: RoomPoint) {
        val anchor = session.createAnchor(Pose.makeTranslation(p.x, p.y, p.z))
        val last = distances.lastOrNull()
        if (last != null && last.to == null) last.to = anchor else distances += Distance(anchor)
    }

    /** What lies under the middle of the screen: a flat surface, else what the depth picture or a seen point says. */
    private fun aimedAt(frame: Frame): HitResult? = frame.hitTest(width / 2f, height / 2f).firstOrNull { hit ->
        when (val t = hit.trackable) {
            is Plane -> t.isPoseInPolygon(hit.hitPose)
            is DepthPoint -> true
            is Point -> t.orientationMode == Point.OrientationMode.ESTIMATED_SURFACE_NORMAL
            else -> false
        }
    }

    /** A finished end close to the middle of the screen, so that distances can start where another one ended. */
    private fun nearEnd(screen: ScreenView): RoomPoint? {
        val open = distances.lastOrNull()?.takeIf { it.to == null }
        val ends = distances.filter { it !== open }.flatMap { listOfNotNull(it.from, it.to) }.map { it.pose.point() }
        return ends.mapNotNull { p -> screen.place(p)?.let { p to hypot(it.first - width / 2f, it.second - height / 2f) } }
            .filter { it.second < SNAP_DP * density }.minByOrNull { it.second }?.first
    }

    private fun Pose.point() = RoomPoint(tx(), ty(), tz())

    private companion object { const val SNAP_DP = 20f }
}

package app.strata3d.ui

import android.util.Log
import app.strata3d.diagnostics.MeshFingerprint
import app.strata3d.model.Mesh
import app.strata3d.parts.Circle3
import app.strata3d.parts.DimensionKind
import app.strata3d.parts.HoleDetector
import app.strata3d.parts.PartDimension
import app.strata3d.parts.PartModel
import app.strata3d.parts.PartStore
import app.strata3d.parts.Vec3
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A new dimension that is being tapped on the model. */
enum class PartPick(val points: Int) {
    DISTANCE(2),
    /** Three points on a rim. */
    CIRCLE(3),
}

/** A tapped point; [centreOf] is the round feature it is the centre of, if any. */
data class PartPoint(val position: Vec3, val centreOf: Int?)

data class PartToolState(
    val active: Boolean = false,
    val part: PartModel = PartModel(),
    val searching: Boolean = false,
    val searchFailed: Boolean = false,
    val picking: PartPick? = null,
    val points: List<PartPoint> = emptyList(),
    /** The tapped points don't make a circle: the user is asked to tap again. */
    val badCircle: Boolean = false,
    /** Shown in the dialog. A new dimension is only added to [part] when it is saved there. */
    val editing: PartDimension? = null,
)

/**
 * The part tool: finds holes, takes the sizes the user measured on the real part, and computes the model's scale from
 * them. Everything runs on [scope] (the main thread) except the search and the storage.
 */
class PartTool(
    private val scope: CoroutineScope,
    private val store: PartStore,
    /** Whether the model has a real scale without the sizes entered here. */
    private val hasOwnScale: () -> Boolean,
    /** Told the millimetres per model unit whenever the entered sizes change them; null when they give no scale. */
    private val onScale: (Mesh, Double?) -> Unit,
) {
    private val _state = MutableStateFlow(PartToolState())
    val state: StateFlow<PartToolState> = _state.asStateFlow()

    private var mesh: Mesh? = null
    private var fingerprint: MeshFingerprint? = null
    private var loadJob: Job? = null
    private var searchJob: Job? = null

    /** Switches to another model (or none) and brings back the sizes entered for it earlier. */
    fun open(newMesh: Mesh?) {
        loadJob?.cancel()
        searchJob?.cancel()
        mesh = newMesh
        fingerprint = null
        _state.value = PartToolState()
        if (newMesh == null) return
        loadJob = scope.launch {
            val key = withContext(Dispatchers.Default) { MeshFingerprint.of(newMesh) }
            val stored = store.load(key)
            fingerprint = key
            if (stored != null) {
                _state.update { it.copy(part = stored) }
                stored.scale?.let { onScale(newMesh, it.mmPerUnit) }
            }
        }
    }

    fun toggle() = if (_state.value.active) close() else show()

    /** The first time a model is shown here, its holes are searched. */
    private fun show() {
        _state.update { it.copy(active = true) }
        startSearch(onlyIfNew = true)
    }

    fun close() {
        searchJob?.cancel()
        _state.update { it.copy(active = false, searching = false, picking = null, points = emptyList(), badCircle = false, editing = null) }
    }

    /** Searches again, for example after a found hole was removed by mistake. */
    fun search() = startSearch(onlyIfNew = false)

    private fun startSearch(onlyIfNew: Boolean) {
        val previous = searchJob
        searchJob = scope.launch {
            previous?.cancelAndJoin()
            loadJob?.join()
            if (!onlyIfNew || !_state.value.part.searched) runSearch()
        }
    }

    private suspend fun runSearch() {
        val m = mesh ?: return
        _state.update { it.copy(searching = true, searchFailed = false) }
        try {
            val start = System.nanoTime()
            val found = withContext(Dispatchers.Default) {
                val job = coroutineContext[Job]!!
                HoleDetector.detect(m) { !job.isActive }
            }
            Log.i(TAG, "${found.size} round features in ${m.triangleCount} triangles, ${(System.nanoTime() - start) / 1_000_000} ms")
            change { it.withFeatures(found, forScale = !hasOwnScale()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "the search failed", e)
            _state.update { it.copy(searchFailed = true) }
        } catch (e: OutOfMemoryError) {
            Log.e(TAG, "the search ran out of memory", e)
            _state.update { it.copy(searchFailed = true) }
        } finally {
            _state.update { it.copy(searching = false) }
        }
    }

    fun startPicking(pick: PartPick) = _state.update { it.copy(picking = pick, points = emptyList(), badCircle = false) }

    fun cancelPicking() = _state.update { it.copy(picking = null, points = emptyList(), badCircle = false) }

    /** A point was tapped; the last one opens the dialog for the new dimension. */
    fun addPoint(position: FloatArray, centreOf: Int?) {
        val s = _state.value
        val pick = s.picking ?: return
        val points = s.points + PartPoint(Vec3.of(position), centreOf)
        if (points.size < pick.points) {
            _state.update { it.copy(points = points, badCircle = false) }
            return
        }
        val number = s.part.nextNumber
        val new = when (pick) {
            PartPick.DISTANCE -> {
                val (a, b) = points
                if (a.position == b.position) return // The same point twice: wait for another one.
                PartDimension(
                    number, DimensionKind.DISTANCE, a.position, b.position, forScale = !hasOwnScale(),
                    from = a.centreOf.takeIf { b.centreOf != null }, to = b.centreOf.takeIf { a.centreOf != null },
                )
            }
            PartPick.CIRCLE -> Circle3.through(points[0].position, points[1].position, points[2].position)?.let {
                PartDimension(number, DimensionKind.CIRCLE, it.center, it.center + it.normal * it.radius, it.radius, forScale = !hasOwnScale())
            }
        }
        if (new == null) {
            _state.update { it.copy(points = emptyList(), badCircle = true) }
        } else {
            _state.update { it.copy(picking = null, points = emptyList(), editing = new) }
        }
    }

    fun edit(number: Int) = _state.update { s -> s.part[number]?.let { s.copy(editing = it) } ?: s }

    fun cancelEditing() = _state.update { it.copy(editing = null) }

    fun save(dimension: PartDimension) {
        _state.update { it.copy(editing = null) }
        change { it.with(dimension) }
    }

    fun remove(number: Int) {
        _state.update { it.copy(editing = null) }
        change { it.without(number) }
    }

    private fun change(edit: (PartModel) -> PartModel) {
        val m = mesh ?: return
        val before = _state.value.part
        val after = edit(before)
        _state.update { it.copy(part = after) }
        if (before.scale?.mmPerUnit != after.scale?.mmPerUnit) onScale(m, after.scale?.mmPerUnit)
        val key = fingerprint ?: return
        scope.launch { store.save(key, after) }
    }

    private companion object {
        const val TAG = "PartTool"
    }
}

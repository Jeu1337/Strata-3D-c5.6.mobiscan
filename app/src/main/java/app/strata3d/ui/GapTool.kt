package app.strata3d.ui

import android.util.Log
import app.strata3d.model.Mesh
import app.strata3d.parts.Gap
import app.strata3d.parts.GapFinder
import app.strata3d.parts.GapReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class GapToolState(
    val active: Boolean = false,
    /** Null while the search runs. */
    val report: GapReport? = null,
    val failed: Boolean = false,
    /** The gap on show, in the order of the report. */
    val index: Int = 0,
) {
    val gap: Gap? get() = report?.gaps?.getOrNull(index)
}

/** Goes through the places a scan is missing, one after the other. Runs on [scope] (the main thread) except the search. */
class GapTool(private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(GapToolState())
    val state: StateFlow<GapToolState> = _state.asStateFlow()

    private var mesh: Mesh? = null
    private var job: Job? = null

    /** Switches to another model (or none). */
    fun open(newMesh: Mesh?) {
        job?.cancel()
        mesh = newMesh
        _state.value = GapToolState()
    }

    fun toggle() {
        if (_state.value.active) return close()
        _state.update { it.copy(active = true, index = 0) }
        if (_state.value.report == null) search()
    }

    fun close() {
        job?.cancel()
        _state.update { it.copy(active = false, failed = false) }
    }

    /** Shows the next gap, or the one before with -1; after the last comes the first. */
    fun step(by: Int) = _state.update { s ->
        val n = s.report?.gaps?.size ?: 0
        if (n == 0) s else s.copy(index = Math.floorMod(s.index + by, n))
    }

    private fun search() {
        val m = mesh ?: return
        job = scope.launch {
            try {
                val start = System.nanoTime()
                val report = withContext(Dispatchers.Default) {
                    val job = coroutineContext[Job]!!
                    GapFinder.find(m) { if (!job.isActive) throw CancellationException() }
                }
                Log.i(TAG, "${report.gaps.size} gaps, ${report.small} small ones in ${m.triangleCount} triangles, ${(System.nanoTime() - start) / 1_000_000} ms")
                _state.update { it.copy(report = report, index = 0) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "the search failed", e)
                _state.update { it.copy(failed = true) }
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "the search ran out of memory", e)
                _state.update { it.copy(failed = true) }
            }
        }
    }

    private companion object {
        const val TAG = "GapTool"
    }
}

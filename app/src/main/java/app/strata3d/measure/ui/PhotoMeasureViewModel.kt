package app.strata3d.measure.ui

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.strata3d.capture.camera.LensData
import app.strata3d.measure.Card
import app.strata3d.measure.CardFinder
import app.strata3d.measure.CardFit
import app.strata3d.measure.FoundCard
import app.strata3d.measure.Length
import app.strata3d.measure.MeasurePhoto
import app.strata3d.measure.Pixel
import app.strata3d.measure.PlaceFinder
import app.strata3d.measure.PlanePoint
import app.strata3d.measure.RoundEdge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class SizeKind { DISTANCE, ROUND }

/** One size in the photo: from [a] to [b], or the round edge [round] with its middle at [a]. */
data class PhotoSize(
    /** 0 until it is added to the others. */
    val number: Int, val kind: SizeKind, val a: Pixel, val b: Pixel,
    /** How far above the card's surface it lies, in mm. */
    val height: Double,
    val length: Length?, val round: RoundEdge? = null,
    /** The end lies on an edge in the photo, not just where the finger was. */
    val exactA: Boolean = true, val exactB: Boolean = true,
) {
    val exact: Boolean get() = exactA && exactB
}

/** Something in the photo that can be dragged. */
sealed interface Grip {
    data class Corner(val index: Int) : Grip
    data class End(val number: Int, val second: Boolean) : Grip
    data class Rim(val number: Int) : Grip
}

data class PhotoMeasureState(
    val photo: MeasurePhoto? = null,
    val loading: Boolean = false,
    /** Looking for the card. */
    val searching: Boolean = false,
    val card: FoundCard? = null,
    /** The card's corners as shown; while a corner is dragged, not yet those of [card]. */
    val outline: List<Pixel> = emptyList(),
    val adjusting: Boolean = false,
    val kind: SizeKind = SizeKind.DISTANCE,
    val height: Double = 0.0,
    /** The first end of a distance, while the second one is missing. */
    val start: Pixel? = null,
    val sizes: List<PhotoSize> = emptyList(),
    val selected: Int? = null,
    val problem: Problem? = null,
) {
    enum class Problem { PHOTO, NO_CARD, NO_CARD_HERE, NO_ROUND, BESIDE_PLANE }

    val current: PhotoSize? get() = sizes.firstOrNull { it.number == selected }
}

/** The photo being measured in, its card and the sizes. The photo is only kept until the screen is closed. */
class PhotoMeasureViewModel(app: Application) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(PhotoMeasureState())
    val state: StateFlow<PhotoMeasureState> = _state.asStateFlow()

    private var work: Job? = null
    private val oneByOne = Dispatchers.Default.limitedParallelism(1)
    val file = File(app.cacheDir, FILE)

    fun setKind(kind: SizeKind) = _state.update { it.copy(kind = kind, start = null, problem = null, adjusting = false) }

    /** Shows the photo that was just taken into [file] with [lens]. */
    fun open(lens: LensData?) = start { MeasurePhoto.load(file, lens) }

    fun import(uri: Uri) = start {
        val input = getApplication<Application>().contentResolver.openInputStream(uri) ?: throw java.io.IOException("no data")
        input.use { from -> file.outputStream().use { from.copyTo(it) } }
        MeasurePhoto.load(file, null)
    }

    private fun start(load: () -> MeasurePhoto) {
        work?.cancel()
        _state.update { PhotoMeasureState(loading = true, kind = it.kind) }
        work = viewModelScope.launch {
            val photo = try {
                withContext(Dispatchers.IO) { load() }
            } catch (e: Exception) {
                Log.e(TAG, "photo", e); null
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "photo", e); null
            } finally {
                file.delete()
            }
            if (photo == null) {
                _state.update { it.copy(loading = false, problem = PhotoMeasureState.Problem.PHOTO) }
                return@launch
            }
            _state.update { it.copy(photo = photo, loading = false, searching = true) }
            val card = withContext(Dispatchers.Default) { CardFinder.find(photo.gray, photo.guess) { !isActive } }
            _state.update {
                it.copy(
                    searching = false, card = card, outline = card?.corners ?: middle(photo), adjusting = card == null,
                    problem = if (card == null) PhotoMeasureState.Problem.NO_CARD else null,
                )
            }
        }
    }

    /** An outline in the middle of the photo to drag onto the card. */
    private fun middle(photo: MeasurePhoto): List<Pixel> {
        val w = photo.gray.width; val h = photo.gray.height
        val half = minOf(w, h) * 0.22
        val up = half * Card.HEIGHT / Card.WIDTH
        val c = Pixel(w / 2.0, h / 2.0)
        return listOf(c + Pixel(-half, -up), c + Pixel(half, -up), c + Pixel(half, up), c + Pixel(-half, up))
    }

    /** Back to the camera. */
    fun retake() {
        work?.cancel()
        _state.update { PhotoMeasureState(kind = it.kind) }
    }

    fun toggleAdjusting() = _state.update {
        if (it.card == null) it else it.copy(adjusting = !it.adjusting, outline = it.card.corners, start = null, problem = null)
    }

    fun select(number: Int?) = _state.update { it.copy(selected = number, problem = null) }

    fun remove(number: Int) = _state.update { s -> s.copy(sizes = s.sizes.filter { it.number != number }, selected = s.selected.takeIf { it != number }) }

    /** The height of the selected size, and of the next ones. */
    fun setHeight(mm: Double) {
        _state.update { it.copy(height = mm) }
        val s = _state.value
        val current = s.current ?: return
        if (current.kind == SizeKind.ROUND && !current.exact) {
            // There is no edge to look for again: the centre and the rim stay where they are in the photo.
            val card = s.card ?: return
            val centre = card.pose.toPlane(current.a, mm); val rim = rim(current)?.let { card.pose.toPlane(it, mm) }
            if (centre != null && rim != null) {
                _state.update { it.change(current.number) { size -> size.copy(height = mm).dragged(card, RoundEdge(centre, rim.distanceTo(centre), 0.0)) } }
            }
            return
        }
        measure(current.copy(height = mm), snap = 0.0)
    }

    /** A tap on the photo. Edges within [reach] pixels count as meant. */
    fun tap(at: Pixel, reach: Double) {
        val s = _state.value
        val card = s.card ?: return
        if (s.adjusting || s.photo?.gray?.contains(at) != true) return
        if (s.kind == SizeKind.ROUND) {
            measure(PhotoSize(0, SizeKind.ROUND, at, at, s.height, null), reach)
            return
        }
        // A tap into a measured hole means its centre.
        val hole = s.sizes.firstOrNull { it.round != null && card.pose.toPlane(at, it.height)?.let { p -> p.distanceTo(it.round.centre) < it.round.radius } == true }
        val place = hole?.a ?: at
        val from = s.start
        if (from == null) _state.update { it.copy(start = place, selected = null, problem = null) }
        else measure(PhotoSize(0, SizeKind.DISTANCE, from, place, s.height, null), reach)
    }

    /** [grip] is being dragged to [to]. */
    fun drag(grip: Grip, to: Pixel) = _state.update { s ->
        val card = s.card
        when (grip) {
            is Grip.Corner -> s.copy(outline = s.outline.mapIndexed { i, p -> if (i == grip.index) to else p })
            is Grip.End -> s.change(grip.number) { size ->
                val moved = if (grip.second) size.copy(b = to, exactB = false) else size.copy(a = to, exactA = false)
                moved.copy(length = card?.distance(moved.a, moved.b, moved.height, FoundCard.TAPPED))
            }
            is Grip.Rim -> s.change(grip.number) { size ->
                val round = size.round; val p = card?.pose?.toPlane(to, size.height)
                if (round == null || p == null) size
                else size.dragged(card, RoundEdge(round.centre, p.distanceTo(round.centre), 0.0))
            }
        }
    }

    /** The same round edge with a rim that was set by hand. */
    private fun PhotoSize.dragged(card: FoundCard, round: RoundEdge) =
        copy(round = round, length = card.diameter(round.centre, round.radius, height, FoundCard.TAPPED), exactA = false)

    private fun PhotoMeasureState.change(number: Int, how: (PhotoSize) -> PhotoSize) =
        copy(sizes = sizes.map { if (it.number == number) how(it) else it }, selected = number, problem = null)

    /** The finger let go of [grip]. */
    fun drop(grip: Grip, reach: Double) {
        val s = _state.value
        when (grip) {
            is Grip.Corner -> fitCard(s.outline)
            is Grip.End -> s.sizes.firstOrNull { it.number == grip.number }?.let { measure(it, reach, onlyEnd = if (grip.second) 1 else 0) }
            is Grip.Rim -> s.sizes.firstOrNull { it.number == grip.number }?.let { measure(it, reach, near = it.round?.radius) }
        }
    }

    private fun fitCard(outline: List<Pixel>) {
        val photo = _state.value.photo ?: return
        work?.cancel()
        work = viewModelScope.launch {
            val card = withContext(Dispatchers.Default) { CardFit.fit(photo.gray, outline, photo.guess) }
            if (card == null) {
                _state.update { it.copy(problem = PhotoMeasureState.Problem.NO_CARD_HERE) }
                return@launch
            }
            _state.update { it.copy(card = card, outline = card.corners, problem = null) }
            for (size in _state.value.sizes) withContext(oneByOne) { measured(photo, card, size, 0.0, null, size.round?.radius) }?.let { m -> _state.update { s -> s.change(m.number) { m }.copy(selected = s.selected) } }
        }
    }

    /** Moves the ends (or only one of them) onto edges within [snap] pixels and computes the size. */
    private fun measure(size: PhotoSize, snap: Double, onlyEnd: Int? = null, near: Double? = null) {
        viewModelScope.launch {
            val s = _state.value
            val photo = s.photo ?: return@launch
            val card = s.card ?: return@launch
            val result = withContext(oneByOne) { measured(photo, card, size, snap, onlyEnd, near ?: size.round?.radius) }
            _state.update { now ->
                when {
                    // The photo or the card is another one by now.
                    now.card !== card -> now
                    // A rim that was dragged to where the photo has no edge stays there.
                    result == null && near != null -> now.change(size.number) { it.copy(exactA = false) }
                    result == null -> now.copy(
                        start = null, problem = if (size.kind == SizeKind.ROUND) PhotoMeasureState.Problem.NO_ROUND else PhotoMeasureState.Problem.BESIDE_PLANE,
                    )
                    result.number > 0 -> now.change(result.number) { result }
                    else -> {
                        val number = (now.sizes.maxOfOrNull { it.number } ?: 0) + 1
                        now.copy(sizes = now.sizes + result.copy(number = number), selected = number, start = null, problem = null)
                    }
                }
            }
        }
    }

    private fun measured(photo: MeasurePhoto, card: FoundCard, size: PhotoSize, snap: Double, onlyEnd: Int?, near: Double?): PhotoSize? {
        if (size.kind == SizeKind.ROUND) {
            val round = PlaceFinder.round(photo.gray, card, size.a, size.height, near) ?: return null
            val centre = card.pose.toPhoto(round.centre, size.height) ?: return null
            return size.copy(a = centre, b = centre, round = round, length = card.diameter(round.centre, round.radius, size.height), exactA = true)
        }
        // Centres of measured holes are exact already and have no edge.
        fun isCentre(p: Pixel) = _state.value.sizes.any { it.kind == SizeKind.ROUND && it.a == p }
        var a = size.a; var b = size.b
        var exactA = size.exactA; var exactB = size.exactB
        if (snap > 0 && onlyEnd != 1) {
            val edge = if (isCentre(a)) a else PlaceFinder.edge(photo.gray, a, b, snap)
            exactA = edge != null
            a = edge ?: a
        }
        if (snap > 0 && onlyEnd != 0) {
            val edge = if (isCentre(b)) b else PlaceFinder.edge(photo.gray, b, a, snap)
            exactB = edge != null
            b = edge ?: b
        }
        val length = card.distance(a, b, size.height, if (exactA && exactB) FoundCard.SNAPPED else FoundCard.TAPPED) ?: return null
        return size.copy(a = a, b = b, length = length, exactA = exactA, exactB = exactB)
    }

    /** The place on the rim of [size] where it can be dragged. */
    fun rim(size: PhotoSize): Pixel? {
        val r = size.round ?: return null
        return _state.value.card?.pose?.toPhoto(PlanePoint(r.centre.x + r.radius, r.centre.y), size.height)
    }

    override fun onCleared() { file.delete() }

    private companion object {
        const val TAG = "PhotoMeasure"
        const val FILE = "measure-photo.jpg"
    }
}

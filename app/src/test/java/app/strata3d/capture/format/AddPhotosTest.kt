package app.strata3d.capture.format

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Photos added to a finished capture: they go after the old ones, and can be taken back without a trace. */
class AddPhotosTest {

    @get:Rule val folder = TemporaryFolder()

    private val template = CaptureManifest(
        id = "", name = "Bracket", createdAt = 1_762_800_000_000L, updatedAt = 1_762_800_000_000L, appVersion = "0.9.1",
        device = DeviceInfo("google", "Pixel 10 Pro", null, 36),
        camera = CameraInfo("0", 4080, 3072, 6.9, 9.8, 7.4, IntrinsicsSource.FOCAL_LENGTH),
        arcoreVersion = null, target = null, frameCount = 3, coverage = 0.6, state = CaptureState.COMPLETE,
        objectTap = ObjectTap(0.5, 0.5, 1L, null),
    )

    private fun frame(i: Int, session: Int = 0) = FrameRecord(
        index = i, image = CaptureStore.imageName(i), timestampNs = i * 1000L, pose = null,
        intrinsics = Intrinsics(2900.0, 2900.0, 2040.0, 1536.0, 4080, 3072), tracking = null, session = session,
    )

    private fun add(store: CaptureStore, dir: File, i: Int, session: Int = 0) {
        File(dir, CaptureStore.imageName(i)).writeText("photo $i")
        store.appendFrame(dir, frame(i, session))
    }

    private fun contents(dir: File) = dir.walkTopDown().filter { it.isFile }.associate { it.relativeTo(dir).path to it.readText() }

    private fun capture(): Pair<CaptureStore, File> {
        val store = CaptureStore(File(folder.root, CaptureStore.DIR))
        val dir = store.create(template).dir
        for (i in 1..3) add(store, dir, i)
        return store to dir
    }

    @Test fun newPhotosFollowTheOldOnesInASessionOfTheirOwn() {
        val (store, dir) = capture()
        val first = store.end(dir)
        assertEquals(3, first.lastIndex)
        assertEquals(1, first.session)
        add(store, dir, 4, first.session)
        assertEquals(2, store.end(dir).session)
        assertEquals(listOf(0, 0, 0, 1), store.readFrames(dir).map { it.session })
    }

    @Test fun discardingLeavesTheCaptureExactlyAsItWas() {
        val (store, dir) = capture()
        val before = contents(dir)
        val end = store.end(dir)
        add(store, dir, 4, end.session)
        add(store, dir, 5, end.session)
        store.writeManifest(dir, end.manifest.copy(frameCount = 5, updatedAt = 9L))
        store.restore(dir, end)
        assertEquals(before, contents(dir))
    }

    @Test fun aPhotoWithoutALineIsNeverOverwritten() {
        val (store, dir) = capture()
        File(dir, CaptureStore.imageName(7)).writeText("landed just before the app was killed")
        val end = store.end(dir)
        assertEquals(7, end.lastIndex)
        store.restore(dir, end)
        assertTrue(File(dir, CaptureStore.imageName(7)).isFile)
    }

    @Test fun aLineThatWasCutShortDoesNotSwallowTheNextOne() {
        val (store, dir) = capture()
        File(dir, CaptureStore.FRAMES).appendText("{\"index\":4,\"ima")
        val end = store.end(dir)
        add(store, dir, 4, end.session)
        assertEquals(listOf(1, 2, 3, 4), store.readFrames(dir).map { it.index })
    }

    @Test fun theSessionIsStoredOnlyForAddedPhotos() {
        assertFalse(CaptureJson.encodeFrame(frame(1)).contains("session"))
        assertEquals(frame(4, session = 2), CaptureJson.decodeFrame(CaptureJson.encodeFrame(frame(4, session = 2))))
    }

    @Test fun aModelLeadsToTheCaptureItWasBuiltFrom() {
        val (_, dir) = capture()
        assertEquals(dir, CaptureStore.captureOf(File(dir, "model/model.obj")))
        assertNull(CaptureStore.captureOf(File(folder.root, "Download/part/model.obj")))
        assertNull(CaptureStore.captureOf(File("model.obj")))
    }
}

package app.strata3d.parts

import app.strata3d.model.Mesh
import app.strata3d.render.OrbitCamera
import app.strata3d.render.PickFrame
import app.strata3d.render.Projection
import app.strata3d.render.Raycaster
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartMarkersTest {

    private val plate = TestParts.scannedPlate(
        60.0, 40.0, 8.0, listOf(TestParts.Hole(-20.0, 8.0, 4.0), TestParts.Hole(12.0, 9.0, 5.0, depth = 5.0)), step = 1.0, rounding = 0.4, noise = 0.0,
    )
    private val through = PartDimension(1, DimensionKind.HOLE, Vec3(-20.0, 8.0, 0.0), Vec3(-20.0, 8.0, 8.0), 4.0, through = true)
    private val blind = PartDimension(2, DimensionKind.HOLE, Vec3(12.0, 9.0, 8.0), Vec3(12.0, 9.0, 3.0), 5.0)
    private val spacing = PartDimension(3, DimensionKind.DISTANCE, Vec3(-25.0, -15.0, 8.0), Vec3(25.0, -15.0, 8.0))
    private val all = listOf(through, blind, spacing)

    private fun camera(mesh: Mesh, projection: Projection) = OrbitCamera().apply {
        this.projection = projection
        setViewport(1080, 2000)
        frame(mesh.bounds)
    }

    private fun tap(camera: OrbitCamera, dimensions: List<PartDimension>, mesh: Mesh, at: Vec3, offsetPx: Float = 0f): FeaturePicker.Hit? {
        val s = camera.projectToScreen(at.x.toFloat(), at.y.toFloat(), at.z.toFloat())!!
        val ray = camera.unprojectRay(s[0] + offsetPx, s[1])
        return FeaturePicker.pick(dimensions, camera.pickFrame(), ray, s[0] + offsetPx, s[1], 30f, Raycaster.intersect(mesh, ray)?.distance?.toDouble())
    }

    @Test
    fun `projection agrees with the camera`() {
        for (projection in Projection.entries) {
            val camera = camera(plate, projection)
            camera.setObstructedInsets(0f, 0f, 160f, 300f)
            camera.setViewport(1080, 2000)
            val frame = camera.pickFrame()
            val p = Vec3(12.0, -9.0, 8.0)
            val expected = camera.projectToScreen(12f, -9f, 8f)!!
            val actual = frame.project(p)!!
            assertEquals(expected[0], actual[0], 0.05f); assertEquals(expected[1], actual[1], 0.05f)

            // One pixel's worth of model units, moved up the screen, moves the point by one pixel.
            val up = Vec3(frame.viewProjection[1].toDouble(), frame.viewProjection[5].toDouble(), frame.viewProjection[9].toDouble())
                .let { it - Vec3.of(frame.forward) * (it dot Vec3.of(frame.forward)) }.normalizedOrNull()!!
            val moved = frame.project(p + up * (100 * frame.unitsPerPixel(p)))!!
            assertEquals(100f, actual[1] - moved[1], 1.5f)
        }
    }

    @Test
    fun `tapping a hole finds it`() {
        for (projection in Projection.entries) {
            val camera = camera(plate, projection)
            // Through the open middle of a through hole, where the ray may miss the model altogether.
            val hit = tap(camera, all, plate, Vec3(-20.0, 8.0, 8.0))!!
            assertEquals(1, hit.number); assertTrue(hit.inside)
            assertEquals(8.0, hit.centre!!.z, 1e-9)
            assertEquals(2, tap(camera, all, plate, Vec3(12.0, 9.0, 8.0))!!.number)
            assertEquals(3, tap(camera, all, plate, Vec3(0.0, -15.0, 8.0))!!.number)
            assertNull(tap(camera, all, plate, Vec3(0.0, 0.0, 8.0)))
            camera.rotate(0f, 200f, 1f) // From the top: on the bottom of the blind hole.
            assertEquals(2, tap(camera, all, plate, Vec3(10.0, 9.0, 3.0))!!.number)
        }
    }

    @Test
    fun `a hole on the far side is not tapped through the model`() {
        val camera = camera(plate, Projection.PERSPECTIVE)
        camera.rotate(0f, -200f, 1f) // From below.
        assertTrue(camera.pickFrame().eye[2] < 0)
        assertNull(tap(camera, listOf(blind), plate, blind.a))
        assertEquals(setOf(2, 3), PartMarkers.hidden(plate, all, camera.pickFrame()))
        assertEquals(1, tap(camera, all, plate, through.a)!!.number)
    }

    @Test
    fun `from above everything on top is visible`() {
        assertEquals(emptySet<Int>(), PartMarkers.hidden(plate, all, camera(plate, Projection.PERSPECTIVE).pickFrame()))
    }

    @Test
    fun `the bore wins over the ring around it`() {
        val ring = TestParts.ring(5.0, 10.0, 8.0, 48)
        val bore = PartDimension(1, DimensionKind.HOLE, Vec3(0.0, 0.0, 0.0), Vec3(0.0, 0.0, 8.0), 5.0, through = true)
        val outside = PartDimension(2, DimensionKind.SHAFT, Vec3(0.0, 0.0, 0.0), Vec3(0.0, 0.0, 8.0), 10.0)
        val camera = camera(ring, Projection.PERSPECTIVE)
        for (order in listOf(listOf(bore, outside), listOf(outside, bore))) {
            assertEquals(1, tap(camera, order, ring, Vec3(0.0, 0.0, 8.0))!!.number)
            assertEquals(2, tap(camera, order, ring, Vec3(7.5, 0.0, 8.0), offsetPx = 0f)!!.number)
            // The side of the ring that faces the camera (it looks from +x, -y).
            assertEquals(2, tap(camera, order, ring, Vec3(5.0, -8.66, 4.0))!!.number)
        }
    }

    @Test
    fun `markers are drawn at the end that faces the camera`() {
        val camera = camera(plate, Projection.PERSPECTIVE)
        val frame: PickFrame = camera.pickFrame()
        val markers = PartMarkers.layout(all, frame).associateBy { it.dimension.number }
        assertEquals(setOf(1, 2, 3), markers.keys)
        val centre = frame.project(Vec3(-20.0, 8.0, 8.0))!!
        val ring = markers.getValue(1)
        assertTrue(ring.closed)
        assertEquals(centre[0], (0 until ring.line.size step 2).map { ring.line[it] }.average().toFloat(), 1f)
        assertTrue(ring.labelX > centre[0] && ring.labelY < centre[1])
        assertEquals(4, markers.getValue(3).line.size)
    }
}

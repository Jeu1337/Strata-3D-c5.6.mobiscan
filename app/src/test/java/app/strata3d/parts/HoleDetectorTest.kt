package app.strata3d.parts

import app.strata3d.parts.TestParts.Hole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

class HoleDetectorTest {

    private fun RoundFeature.at(x: Double, y: Double, tolerance: Double): Boolean {
        // Where the axis crosses the middle height of the feature.
        val m = (start + end) * 0.5
        return abs(m.x - x) < tolerance && abs(m.y - y) < tolerance
    }

    @Test
    fun `an exact ring has one hole and one shaft with exact sizes`() {
        for (segments in intArrayOf(12, 32, 96)) {
            val found = HoleDetector.detect(TestParts.ring(5.0, 10.0, 8.0, segments))
            assertEquals("$segments sides: $found", listOf(RoundKind.HOLE, RoundKind.SHAFT), found.map { it.kind })
            val (hole, shaft) = found
            assertEquals(10.0, hole.diameter, 1e-3)
            assertEquals(20.0, shaft.diameter, 1e-3)
            assertEquals(8.0, hole.depth, 1e-3)
            assertTrue(hole.through)
            assertEquals(1.0, abs(hole.axis.z), 1e-6)
        }
    }

    @Test
    fun `finds every hole in a clean scan-like plate`() {
        val holes = listOf(Hole(-20.0, 8.0, 4.0), Hole(15.0, -9.0, 2.5), Hole(12.0, 9.0, 5.0, depth = 5.0))
        check(holes, step = 0.8, rounding = 0.4, noise = 0.0, sizeTolerance = 0.03)
    }

    @Test
    fun `finds every hole when the surface is uneven like a photo scan`() {
        val holes = listOf(Hole(-20.0, 8.0, 4.0), Hole(15.0, -9.0, 2.5), Hole(12.0, 9.0, 5.0, depth = 5.0))
        for (seed in 1L..4L) check(holes, step = 0.8, rounding = 0.6, noise = 0.08, sizeTolerance = 0.05, seed = seed)
    }

    private fun check(holes: List<Hole>, step: Double, rounding: Double, noise: Double, sizeTolerance: Double, seed: Long = 1) {
        val mesh = TestParts.scannedPlate(60.0, 40.0, 8.0, holes, step, rounding, noise, seed)
        val found = HoleDetector.detect(mesh).filter { it.kind == RoundKind.HOLE }
        val text = "seed $seed, ${mesh.triangleCount} faces: " + found.joinToString("\n") { "${it.start} ${it.end} d=${it.diameter} cov=${it.coverage} through=${it.through}" }
        assertEquals(text, holes.size, found.size)
        for (h in holes) {
            val f = found.single { it.at(h.x, h.y, 0.4) }
            assertEquals(text, h.radius * 2, f.diameter, h.radius * 2 * sizeTolerance)
            assertEquals(text, h.depth == null, f.through)
            assertTrue(text, abs(f.axis.z) > 0.99)
            if (h.depth != null) {
                assertEquals("bottom $text", 8.0 - h.depth, f.end.z, 0.6)
                assertTrue("starts at the open end $text", f.start.z > f.end.z)
            }
        }
    }

    @Test
    fun `a plate without holes has none`() {
        for (seed in 1L..3L) {
            val mesh = TestParts.scannedPlate(60.0, 40.0, 8.0, emptyList(), 0.8, 0.6, 0.08, seed)
            assertEquals(emptyList<RoundFeature>(), HoleDetector.detect(mesh))
        }
    }

    @Test
    fun `other round shapes are not taken for holes or shafts`() {
        val lo = Vec3(-20.0, -20.0, -20.0); val hi = Vec3(20.0, 20.0, 20.0)
        fun box(p: Vec3, x: Double, y: Double, z: Double, r: Double): Double {
            val dx = max(abs(p.x) - x + r, 0.0); val dy = max(abs(p.y) - y + r, 0.0); val dz = max(abs(p.z) - z + r, 0.0)
            return sqrt(dx * dx + dy * dy + dz * dz) - r
        }
        val shapes = mapOf<String, (Vec3) -> Double>(
            "ball" to { p -> p.length - 15.0 },
            "box with wide fillets" to { p -> box(p, 18.0, 14.0, 9.0, 5.0) },
            "slot" to { p -> max(box(p, 18.0, 14.0, 5.0, 0.5), 4.0 - sqrt(max(abs(p.x) - 6.0, 0.0).let { it * it } + p.y * p.y)) },
            "oval hole" to { p -> max(box(p, 18.0, 14.0, 5.0, 0.5), 5.0 * (1.0 - sqrt(p.x * p.x / 64.0 + p.y * p.y / 25.0))) },
            "square hole" to { p -> max(box(p, 18.0, 14.0, 5.0, 0.5), 5.0 - max(abs(p.x), abs(p.y))) },
        )
        for ((name, sdf) in shapes) for (noise in doubleArrayOf(0.0, 0.06)) {
            val found = HoleDetector.detect(TestParts.scanned(lo, hi, 0.8, noise, 1, sdf))
            assertEquals("$name, noise $noise", emptyList<RoundFeature>(), found)
        }
    }

    @Test
    fun `finds a tilted shaft and the hole through it`() {
        val axis = Vec3(0.36, 0.48, 0.8)
        val lo = Vec3(-20.0, -20.0, -20.0); val hi = Vec3(20.0, 20.0, 20.0)
        val mesh = TestParts.scanned(lo, hi, 0.8, 0.05, 1) { p ->
            val h = p dot axis
            val d = (p - axis * h).length
            max(max(d - 9.0, abs(h) - 12.0), 4.0 - d)
        }
        val found = HoleDetector.detect(mesh)
        assertEquals("$found", listOf(RoundKind.HOLE, RoundKind.SHAFT), found.map { it.kind })
        assertEquals(8.0, found[0].diameter, 0.15); assertEquals(18.0, found[1].diameter, 0.15)
        for (f in found) { assertEquals(1.0, abs(f.axis dot axis), 1e-3); assertEquals(24.0, f.depth, 1.0) }
    }

    @Test
    fun `the result does not depend on the model's units`() {
        val holes = listOf(Hole(-20.0, 8.0, 4.0))
        val mesh = TestParts.scannedPlate(60.0, 40.0, 8.0, holes, 0.8, 0.4, 0.0)
        val b = app.strata3d.model.MeshBuilder(mesh.triangleCount)
        val t = FloatArray(9)
        for (i in 0 until mesh.triangleCount) { for (k in 0 until 9) t[k] = mesh.vertices.get(i * 9 + k) * 0.001f; b.addTriangle(t) }
        val found = HoleDetector.detect(b.build())
        assertEquals(1, found.size)
        assertEquals(0.008, found[0].diameter, 0.0003)
    }

    @Test
    fun `cancelling stops the search`() {
        val mesh = TestParts.ring(5.0, 10.0, 8.0, 96)
        val result = runCatching { HoleDetector.detect(mesh) { true } }
        assertTrue(result.exceptionOrNull() is CancellationException)
    }

    @Test
    fun `circle through three points`() {
        val c = Circle3.through(Vec3(5.0, 2.0, 1.0), Vec3(2.0, 5.0, 1.0), Vec3(-1.0, 2.0, 1.0))!!
        assertEquals(3.0, c.radius, 1e-9)
        assertEquals(2.0, c.center.x, 1e-9); assertEquals(2.0, c.center.y, 1e-9); assertEquals(1.0, c.center.z, 1e-9)
        assertEquals(1.0, abs(c.normal.z), 1e-9)
        assertFalse(Circle3.through(Vec3(0.0, 0.0, 0.0), Vec3(1.0, 1.0, 0.0), Vec3(2.0, 2.0, 0.0)) != null)
    }
}

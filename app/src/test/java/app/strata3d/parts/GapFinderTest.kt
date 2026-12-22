package app.strata3d.parts

import app.strata3d.model.Mesh
import app.strata3d.model.MeshBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.sqrt

class GapFinderTest {

    /** A 60 × 40 × 8 plate with a hole, standing on z = 0, as a scan. */
    private val plate: Mesh = TestParts.scannedPlate(
        60.0, 40.0, 8.0, listOf(TestParts.Hole(-15.0, 5.0, 5.0)), step = 1.0, rounding = 0.5, noise = 0.04, seed = 3,
    )

    /** [mesh] without the faces whose middle is in one of the [missing] places. */
    private fun without(mesh: Mesh, turned: Boolean = false, missing: (Vec3) -> Boolean): Mesh {
        val b = MeshBuilder(mesh.triangleCount)
        for (f in 0 until mesh.triangleCount) {
            val p = FloatArray(9) { mesh.vertices.get(f * 9 + it) }
            val middle = Vec3((p[0] + p[3] + p[6]) / 3.0, (p[1] + p[4] + p[7]) / 3.0, (p[2] + p[5] + p[8]) / 3.0)
            if (missing(middle)) continue
            b.addTriangle(if (turned) p.copyOfRange(0, 3) + p.copyOfRange(6, 9) + p.copyOfRange(3, 6) else p)
        }
        return b.build()
    }

    private fun onTop(p: Vec3) = hypot(p.x - 12, p.y + 5) < 4 && p.z > 7
    private fun onTheSide(p: Vec3) = p.x > 29 && hypot(p.y - 3, p.z - 4) < 3
    private fun onTheGround(p: Vec3) = p.z < 0.4

    private fun assertDirection(x: Double, y: Double, z: Double, actual: Vec3) =
        assertTrue("$actual", (Vec3(x, y, z) dot actual) > 0.97)

    @Test
    fun aClosedModelHasNoGaps() {
        val report = GapFinder.find(plate)
        assertEquals(0, report.gaps.size)
        assertEquals(0, report.small)
    }

    @Test
    fun everyGapIsFoundWithItsPlaceSizeAndDirection() {
        val report = GapFinder.find(without(plate) { onTop(it) || onTheSide(it) || onTheGround(it) })
        // The largest comes first, and the side the part stood on last.
        assertEquals(3, report.gaps.size)
        val (top, side, ground) = report.gaps

        assertTrue("${top.centre}", (top.centre - Vec3(12.0, -5.0, 8.0)).length < 0.5)
        assertEquals(8.0, top.width, 1.6)
        assertDirection(0.0, 0.0, 1.0, top.outward)

        assertTrue("${side.centre}", (side.centre - Vec3(30.0, 3.0, 4.0)).length < 0.6)
        assertEquals(6.0, side.width, 1.6)
        assertDirection(1.0, 0.0, 0.0, side.outward)

        assertEquals(sqrt(60.0 * 60 + 40 * 40), ground.width, 2.0)
        assertDirection(0.0, 0.0, -1.0, ground.outward)
        assertEquals(listOf(false, false, true), report.gaps.map { it.underneath })
        // The through hole ends in the missing underside. That end is an edge of the same gap, not another one.
        assertEquals(listOf(1, 1, 2), report.gaps.map { it.rims.size })
    }

    @Test
    fun aModelThatIsWoundInwardsGivesTheSameDirections() {
        val report = GapFinder.find(without(plate, turned = true) { onTop(it) || onTheGround(it) })
        assertDirection(0.0, 0.0, 1.0, report.gaps[0].outward)
        assertDirection(0.0, 0.0, -1.0, report.gaps[1].outward)
    }

    @Test
    fun theUnseenBottomOfABlindHoleIsAGapOfItsOwn() {
        val blind = TestParts.scannedPlate(60.0, 40.0, 8.0, listOf(TestParts.Hole(-15.0, 5.0, 5.0, depth = 5.0)), step = 1.0, rounding = 0.5, noise = 0.04, seed = 4)
        val report = GapFinder.find(without(blind) { onTheGround(it) || (hypot(it.x + 15, it.y - 5) < 6 && it.z > 2 && it.z < 4) })
        assertEquals(listOf(false, true), report.gaps.map { it.underneath })
        assertDirection(0.0, 0.0, 1.0, report.gaps[0].outward)
    }

    @Test
    fun aSingleMissingTriangleIsOnlyCounted() {
        val missing = (0 until plate.triangleCount).first { f -> (0..2).all { plate.vertices.get(f * 9 + it * 3 + 2) > 7.5f } }
        var f = -1
        val report = GapFinder.find(without(plate) { f++; f == missing })
        assertEquals(0, report.gaps.size)
        assertEquals(1, report.small)
    }

    @Test
    fun gapsThatTouchInOneCornerStayApart() {
        // A flat 6 × 6 sheet of unit squares with two missing squares that meet in the corner (3, 3).
        val b = MeshBuilder(72)
        for (x in 0 until 6) for (y in 0 until 6) {
            if ((x == 2 && y == 2) || (x == 3 && y == 3)) continue
            fun p(i: Int, j: Int) = floatArrayOf(i.toFloat(), j.toFloat(), 0f)
            b.addTriangle(p(x, y) + p(x + 1, y) + p(x + 1, y + 1))
            b.addTriangle(p(x, y) + p(x + 1, y + 1) + p(x, y + 1))
        }
        val report = GapFinder.find(b.build())
        assertEquals(listOf(sqrt(2.0), sqrt(2.0), sqrt(72.0)), report.gaps.map { it.width }.sorted())
    }

    @Test
    fun theRimIsAClosedLine() {
        val gap = GapFinder.find(without(plate, missing = ::onTop)).gaps.single()
        val lines = gap.lines()
        assertEquals(gap.rims.single().size * 2, lines.size)
        for (i in 0 until lines.size / 6) for (q in 0 until 3) {
            assertEquals(lines[i * 6 + 3 + q], lines[(i + 1) * 6 % lines.size + q], 0f)
        }
        assertFalse(gap.underneath)
    }
}

package app.strata3d.parts

import app.strata3d.model.LengthUnit
import app.strata3d.model.ModelScale
import app.strata3d.model.StlParser
import app.strata3d.model.UnitSource
import app.strata3d.parts.cad.CadFormat
import app.strata3d.parts.cad.SolidMesh
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CancellationException

class PartExportTest {

    private val hole = PartDimension(1, DimensionKind.HOLE, Vec3(0.0, 0.0, 0.0), Vec3(0.0, 0.0, 0.8), 0.41, through = true, sizeMm = 8.0)
    private val blind = PartDimension(2, DimensionKind.HOLE, Vec3(3.0, 4.0, 0.8), Vec3(3.0, 4.0, 0.3), 0.25, note = "M5\nthread")

    @Test
    fun `the STL is in millimetres and reads back`() {
        val mesh = TestParts.ring(0.5, 1.0, 0.8, 700) // More than one block.
        val out = ByteArrayOutputStream()
        CadFormat.STL.write(SolidMesh.of(mesh, 10.0), "ring", out)
        assertEquals(84L + 50L * mesh.triangleCount, out.size().toLong())
        val back = StlParser.parse(out.toByteArray().inputStream(), out.size().toLong())
        assertEquals(mesh.triangleCount, back.triangleCount)
        assertEquals(20f, back.bounds.sizeX, 1e-4f); assertEquals(8f, back.bounds.sizeZ, 1e-4f)
        assertEquals(mesh.stats.volume * 1000, back.stats.volume, 0.5)
    }

    @Test
    fun `a broken scale or a cancelled export stops`() {
        val mesh = TestParts.ring(0.5, 1.0, 0.8, 12)
        for (scale in doubleArrayOf(0.0, -1.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertTrue(runCatching { SolidMesh.of(mesh, scale) }.exceptionOrNull() is IOException)
        }
        assertTrue(runCatching { CadFormat.STL.write(SolidMesh.of(mesh, 1.0), "ring", ByteArrayOutputStream()) { throw CancellationException() } }.exceptionOrNull() is CancellationException)
    }

    @Test
    fun `the report tells measured from scanned values`() {
        val part = PartModel(listOf(hole, blind))
        val scale = ModelScale.resolve(null, null, 10.0)
        val text = PartReport.write("bracket", part, scale, Vec3(60.0, 40.0, 8.0), "bracket.stl", "bracket.png", 3)
        assertTrue(text, "1. Through hole: diameter 8.00 (measured; scan 8.20); depth 8.00 (scan); axis from (0.00, 0.00, 0.00) to (0.00, 0.00, 8.00)." in text)
        assertTrue(text, "2. Blind hole: diameter 5.00 (scan); depth 5.00 (scan); opens at (30.00, 40.00, 8.00), goes towards (0.000, 0.000, -1.000). Note: M5 thread" in text)
        assertTrue(text, "- 1 to 2: 50.00" in text)
        assertTrue(text, "one measured value, so nothing confirms it" in text)
        assertTrue(text, "3 photos" in text)
        assertFalse(text, "NOT KNOWN" in text)
    }

    @Test
    fun `the report warns when the scale is unknown`() {
        val text = PartReport.write("bracket", PartModel(), ModelScale(LengthUnit.MILLIMETER, UnitSource.ASSUMED), Vec3(1.0, 1.0, 1.0), "bracket.stl", null, 0)
        assertTrue(text, "THE SCALE IS NOT KNOWN" in text)
        assertFalse(text, "photo" in text)
    }

    @Test
    fun `measured sizes win over every other unit`() {
        val scale = ModelScale.resolve(LengthUnit.METER, LengthUnit.INCH, 12.5)
        assertEquals(UnitSource.CALIBRATED, scale.source)
        assertEquals(25.0, scale.toMm(2.0), 1e-12)
        assertTrue(scale.isKnown)
        assertEquals(25.4, ModelScale.resolve(LengthUnit.METER, LengthUnit.INCH).mmPerUnit, 1e-12)
    }
}

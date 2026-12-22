package app.strata3d.parts

import app.strata3d.model.Mesh
import app.strata3d.model.ModelParser
import app.strata3d.parts.cad.CadFormat
import app.strata3d.parts.cad.Deviation
import app.strata3d.parts.cad.SolidMesh
import app.strata3d.parts.cad.StepWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Date
import kotlin.math.abs

class CadExportTest {

    private val ring: Mesh = TestParts.ring(4.0, 10.0, 6.0, 48)

    /** A 60 × 40 × 8 plate with two holes, as a scan of about 30,000 triangles. */
    private fun scannedPlate(seed: Long): Mesh = TestParts.scannedPlate(
        60.0, 40.0, 8.0, listOf(TestParts.Hole(-18.0, 5.0, 4.0), TestParts.Hole(15.0, -8.0, 2.5, depth = 5.0)),
        step = 0.9, rounding = 0.5, noise = 0.04, seed = seed,
    )

    private fun bytes(format: CadFormat, mesh: SolidMesh) = ByteArrayOutputStream().also { format.write(mesh, "test", it) }.toByteArray()

    /** How often each edge is used, to tell a closed surface from an open one. */
    private fun edgeUses(m: SolidMesh): Map<Pair<Int, Int>, Int> {
        val uses = HashMap<Pair<Int, Int>, Int>()
        for (f in 0 until m.faceCount) for (k in 0 until 3) {
            val a = m.faces[f * 3 + k]; val b = m.faces[f * 3 + (k + 1) % 3]
            uses.merge(minOf(a, b) to maxOf(a, b), 1, Int::plus)
        }
        return uses
    }

    private fun openEdges(m: SolidMesh) = edgeUses(m).values.count { it != 2 }

    private fun volume(m: SolidMesh): Double {
        var sum = 0.0
        for (f in 0 until m.faceCount) {
            val (a, b, c) = List(3) { k -> m.faces[f * 3 + k].let { Vec3(m.points[it * 3], m.points[it * 3 + 1], m.points[it * 3 + 2]) } }
            sum += a.x * (b.y * c.z - b.z * c.y) + a.y * (b.z * c.x - b.x * c.z) + a.z * (b.x * c.y - b.y * c.x)
        }
        return sum / 6
    }

    @Test
    fun sharedCornersAreWrittenOnceAndInMillimetres() {
        val solid = SolidMesh.of(ring, 2.5)
        assertEquals(48 * 4, solid.pointCount)
        assertEquals(ring.triangleCount, solid.faceCount)
        assertEquals(0, openEdges(solid))
        assertEquals(ring.stats.volume * 2.5 * 2.5 * 2.5, volume(solid), 1e-3 * volume(solid))
    }

    @Test
    fun anInsideOutModelIsTurnedRound() {
        val v = ring.vertices.duplicate().apply { position(0) }
        val builder = app.strata3d.model.MeshBuilder(ring.triangleCount)
        val p = FloatArray(9)
        repeat(ring.triangleCount) { v.get(p); builder.addTriangle(floatArrayOf(p[0], p[1], p[2], p[6], p[7], p[8], p[3], p[4], p[5])) }
        assertTrue(volume(SolidMesh.of(builder.build(), 1.0)) > 0)
    }

    @Test
    fun singleTrianglesThatFaceTheWrongWayAreTurned() {
        val v = ring.vertices.duplicate().apply { position(0) }
        val builder = app.strata3d.model.MeshBuilder(ring.triangleCount)
        val p = FloatArray(9)
        repeat(ring.triangleCount) { f ->
            v.get(p)
            builder.addTriangle(if (f % 7 != 0) p.copyOf() else floatArrayOf(p[0], p[1], p[2], p[6], p[7], p[8], p[3], p[4], p[5]))
        }
        val solid = SolidMesh.of(builder.build(), 1.0)
        assertEquals(ring.stats.volume, volume(solid), 1e-3 * ring.stats.volume)
        assertTrue(String(bytes(CadFormat.STEP, solid), Charsets.US_ASCII).contains("=MANIFOLD_SOLID_BREP"))
    }

    @Test
    fun theAppReadsItsOwnExportsBack() {
        val solid = SolidMesh.of(ring, 1.0)
        for (format in listOf(CadFormat.STL, CadFormat.OBJ, CadFormat.PLY, CadFormat.THREE_MF)) {
            val data = bytes(format, solid)
            val back = ModelParser.parse(data.inputStream(), "ring.${format.extension}", data.size.toLong())
            assertEquals(format.name, ring.triangleCount, back.triangleCount)
            assertEquals(format.name, ring.stats.volume, back.stats.volume, 1e-3 * ring.stats.volume)
            assertEquals(format.name, ring.bounds.sizeX, back.bounds.sizeX, 1e-3f)
        }
    }

    @Test
    fun aClosedMeshBecomesAStepSolid() {
        val text = String(bytes(CadFormat.STEP, SolidMesh.of(ring, 1.0)), Charsets.US_ASCII)
        assertTrue(text.startsWith("ISO-10303-21;"))
        assertTrue(text.trimEnd().endsWith("END-ISO-10303-21;"))
        assertEquals(1, Regex("=MANIFOLD_SOLID_BREP").findAll(text).count())
        assertEquals(ring.triangleCount, Regex("=ADVANCED_FACE").findAll(text).count())
        // Every edge once, used by two faces.
        assertEquals(ring.triangleCount * 3 / 2, Regex("=EDGE_CURVE").findAll(text).count())
        stepReferencesExist(text)
    }

    @Test
    fun anOpenMeshBecomesAStepSurface() {
        val solid = SolidMesh.of(ring, 1.0)
        val open = SolidMesh(solid.points, solid.faces.copyOf(solid.faces.size - 9))
        val text = String(bytes(CadFormat.STEP, open), Charsets.US_ASCII)
        assertFalse(text.contains("MANIFOLD_SOLID_BREP"))
        assertTrue(text.contains("=SHELL_BASED_SURFACE_MODEL"))
        stepReferencesExist(text)
    }

    private fun stepReferencesExist(text: String) {
        val defined = Regex("(?m)^#(\\d+)=").findAll(text).map { it.groupValues[1] }.toList()
        assertEquals("ids are unique", defined.size, defined.toSet().size)
        val used = Regex("(?m)[(,]#(\\d+)").findAll(text).map { it.groupValues[1] }.toSet()
        assertEquals(emptySet<String>(), used - defined.toSet())
    }

    @Test
    fun stepNamesKeepUmlautsAndQuotes() {
        assertEquals("'Tr\\X2\\00E4\\X0\\ger ''A'''", StepWriter.string("Träger 'A'"))
        val out = ByteArrayOutputStream()
        StepWriter.write(SolidMesh.of(ring, 1.0), "Träger", out, Date(0))
        assertTrue(String(out.toByteArray(), Charsets.US_ASCII).contains("FILE_NAME('Tr\\X2\\00E4\\X0\\ger','1970-01-01T00:00:00'"))
    }

    @Test
    fun dxfHasOneFacePerTriangle() {
        val lines = String(bytes(CadFormat.DXF, SolidMesh.of(ring, 1.0)), Charsets.US_ASCII).trimEnd().lines()
        assertEquals(0, lines.size % 2)
        assertEquals(ring.triangleCount, lines.count { it == "3DFACE" })
        assertEquals("EOF", lines.last())
    }

    @Test
    fun reducingKeepsAScanClosedAndCloseToItsShape() {
        val scan = SolidMesh.of(scannedPlate(3), 1.0)
        assertEquals(0, openEdges(scan))
        val small = CadFormat.reduced(scan, 5000)
        assertTrue("${small.faceCount} faces", small.faceCount in 4500..5000)
        assertEquals(0, openEdges(small))
        assertEquals(volume(scan), volume(small), 0.005 * volume(scan))
        val d = Deviation.between(scan, small)
        assertTrue("typical ${d.typical}", d.typical < 0.1)
        assertTrue("largest ${d.largest}", d.largest < 0.4)
    }

    @Test
    fun reducingAnExactPartKeepsItExact() {
        // 48 segments need 384 triangles; there is nothing to gain without changing the circle.
        val solid = SolidMesh.of(ring, 1.0)
        val same = CadFormat.reduced(solid, 100_000)
        assertTrue(same === solid)
        val fewer = CadFormat.reduced(solid, 200)
        assertEquals(0, openEdges(fewer))
        assertTrue(fewer.faceCount <= 200)
        assertEquals(volume(solid), volume(fewer), 0.02 * volume(solid))
    }

    @Test
    fun reducingKeepsAnOpenBorder() {
        // A flat 40 × 20 sheet: all inner corners can go, the outline has to stay.
        val n = 20
        val points = DoubleArray((2 * n + 1) * (n + 1) * 3)
        for (j in 0..n) for (i in 0..2 * n) { val p = (j * (2 * n + 1) + i) * 3; points[p] = i.toDouble(); points[p + 1] = j.toDouble() }
        val faces = ArrayList<Int>()
        for (j in 0 until n) for (i in 0 until 2 * n) {
            val a = j * (2 * n + 1) + i; val b = a + 1; val c = a + 2 * n + 1; val d = c + 1
            faces += listOf(a, b, d, a, d, c)
        }
        val sheet = SolidMesh(points, faces.toIntArray())
        val small = CadFormat.reduced(sheet, 100)
        assertTrue(small.faceCount <= 100)
        var area = 0.0
        for (f in 0 until small.faceCount) {
            val (a, b, c) = List(3) { k -> small.faces[f * 3 + k] * 3 }
            area += abs((small.points[b] - small.points[a]) * (small.points[c + 1] - small.points[a + 1]) -
                (small.points[c] - small.points[a]) * (small.points[b + 1] - small.points[a + 1])) / 2
        }
        assertEquals(800.0, area, 0.5)
    }

    @Test
    fun deviationIsMeasuredToTheSurface() {
        val solid = SolidMesh.of(ring, 1.0)
        assertEquals(0.0, Deviation.between(solid, solid).largest, 1e-9)
        val moved = SolidMesh(DoubleArray(solid.points.size) { solid.points[it] + if (it % 3 == 2) 0.5 else 0.0 }, solid.faces)
        assertEquals(0.5, Deviation.between(solid, moved).largest, 1e-9)
    }

    @Test
    fun theSizeEstimateIsAboutRight() {
        val scan = CadFormat.reduced(SolidMesh.of(scannedPlate(5), 1.0), 20_000)
        for (format in CadFormat.entries) {
            val plain = bytes(format, scan).size.toDouble()
            assertEquals("${format.name}: ${plain / scan.faceCount} per face", 1.0, format.estimateBytes(scan.faceCount, false) / plain, 0.25)
            if (!format.canBeZipped) continue
            val zipped = ByteArrayOutputStream().also { out ->
                java.util.zip.ZipOutputStream(out).use { zip -> zip.putNextEntry(java.util.zip.ZipEntry("a")); zip.write(bytes(format, scan)); zip.closeEntry() }
            }.size().toDouble()
            assertEquals("${format.name} zipped: ${zipped / scan.faceCount} per face", 1.0, format.estimateBytes(scan.faceCount, true) / zipped, 0.25)
        }
    }
}

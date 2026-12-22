package app.strata3d.parts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PartDimensionTest {

    private fun hole(number: Int, x: Double, diameter: Double, mm: Double? = null, forScale: Boolean = true) = PartDimension(
        number, DimensionKind.HOLE, Vec3(x, 0.0, 1.0), Vec3(x, 0.0, 0.0), diameter / 2, through = true, detected = true, sizeMm = mm, forScale = forScale,
    )

    private fun distance(number: Int, length: Double, mm: Double?) =
        PartDimension(number, DimensionKind.DISTANCE, Vec3(0.0, 0.0, 0.0), Vec3(length, 0.0, 0.0), sizeMm = mm)

    @Test
    fun `one entered size sets the scale`() {
        val fit = PartScale.fit(listOf(hole(1, 0.0, 0.5, mm = 8.0), hole(2, 3.0, 0.25)))!!
        assertEquals(16.0, fit.mmPerUnit, 1e-12)
        assertEquals(setOf(1), fit.used)
        assertTrue(fit.doubtful.isEmpty())
    }

    @Test
    fun `no scale without a size meant for it`() {
        assertNull(PartScale.fit(emptyList()))
        assertNull(PartScale.fit(listOf(hole(1, 0.0, 0.5), hole(2, 1.0, 0.5, mm = 8.0, forScale = false), hole(3, 2.0, 0.0, mm = 8.0))))
    }

    @Test
    fun `long distances count more than small holes`() {
        // The same scan error of 0.1 mm on both: the long one pins the scale down.
        val fit = PartScale.fit(listOf(distance(1, 10.0, 100.0), hole(2, 0.0, 0.51, mm = 5.0)))!!
        assertEquals(10.0, fit.mmPerUnit, 0.01)
    }

    @Test
    fun `a mistyped size is left out and pointed out`() {
        val fit = PartScale.fit(listOf(distance(1, 10.0, 100.0), distance(2, 5.0, 50.2), distance(3, 4.0, 400.0)))!!
        assertEquals(10.0, fit.mmPerUnit, 0.02)
        assertEquals(setOf(1, 2), fit.used)
        assertEquals(setOf(3), fit.doubtful)
    }

    @Test
    fun `two sizes that contradict each other are both doubtful`() {
        val fit = PartScale.fit(listOf(distance(1, 10.0, 100.0), distance(2, 10.0, 120.0)))!!
        assertEquals(setOf(1, 2), fit.doubtful)
    }

    @Test
    fun `a new search keeps what is there and continues the numbers`() {
        val part = PartModel(listOf(hole(1, 0.0, 1.0, mm = 8.0), hole(4, 5.0, 1.0)))
        val found = listOf(
            RoundFeature(RoundKind.HOLE, Vec3(0.02, 0.0, 0.0), Vec3(0.02, 0.0, 1.0), 0.51, 1.0, 0.0, true),
            RoundFeature(RoundKind.SHAFT, Vec3(9.0, 0.0, 0.0), Vec3(9.0, 0.0, 1.0), 0.5, 1.0, 0.0, false),
        )
        val merged = part.withFeatures(found, forScale = true)
        assertTrue(merged.searched)
        assertEquals(listOf(1, 4, 5), merged.dimensions.map { it.number })
        assertEquals(8.0, merged[1]!!.sizeMm!!, 0.0)
        assertEquals(DimensionKind.SHAFT, merged[5]!!.kind)
    }

    @Test
    fun `removing a hole keeps the distance that was measured to it`() {
        val part = PartModel(listOf(hole(1, 0.0, 1.0), hole(2, 5.0, 1.0), distance(3, 5.0, 50.0).copy(from = 1, to = 2)))
        val left = part.without(2)
        assertEquals(listOf(1, 3), left.dimensions.map { it.number })
        assertNull(left[3]!!.from)
        assertEquals(50.0, left[3]!!.sizeMm!!, 0.0)
    }

    @Test
    fun `dimensions survive being stored`() {
        val part = PartModel(
            listOf(
                hole(1, 0.123456789, 0.5, mm = 8.05).copy(depthMm = 12.0, note = "M8 \"fein\"\nüber Ø"),
                hole(2, 1e-7, 0.5, forScale = false).copy(through = false),
                distance(7, 3.3, 41.0).copy(from = 1, to = 2),
                PartDimension(8, DimensionKind.CIRCLE, Vec3(1.0, 2.0, 3.0), Vec3(1.0, 2.0, 4.0), radius = 2.5),
            ),
            searched = true,
        )
        assertEquals(part, PartCodec.decode(PartCodec.encode(part)))
        assertEquals(PartModel(), PartCodec.decode(PartCodec.encode(PartModel())))
    }

    @Test
    fun `damaged or newer files are ignored`() {
        for (text in listOf("", "{", "[]", "{\"version\":99}", "nonsense")) assertNull(text, PartCodec.decode(text))
        // One unreadable entry does not take the others with it.
        val text = PartCodec.encode(PartModel(listOf(hole(1, 0.0, 1.0), hole(2, 1.0, 1.0)))).replaceFirst("\"hole\"", "\"cone\"")
        assertEquals(listOf(2), PartCodec.decode(text)!!.dimensions.map { it.number })
    }
}

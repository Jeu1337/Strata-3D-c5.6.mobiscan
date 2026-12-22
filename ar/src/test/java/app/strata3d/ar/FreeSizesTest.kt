package app.strata3d.ar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class FreeSizesTest {

    @Test fun aSteadyPointIgnoresSingleWrongPlaces() {
        val random = Random(4)
        val steady = SteadyPoint(15)
        var result: RoomPoint? = null
        for (i in 0 until 15) {
            val off = if (i == 6) 0.025f else 0f
            result = steady.add(RoomPoint(0.1f + off + random.nextFloat() * 0.002f, 0.2f, -0.5f + random.nextFloat() * 0.002f))
            if (i < 14) assertNull(result)
        }
        assertTrue(result!!.distanceTo(RoomPoint(0.101f, 0.2f, -0.499f)) < 0.001f)
    }

    @Test fun aimingElsewhereStartsAgain() {
        val steady = SteadyPoint(4)
        repeat(3) { assertNull(steady.add(RoomPoint(0f, 0f, -1f))) }
        repeat(3) { assertNull(steady.add(RoomPoint(0.2f, 0f, -1f))) }
        assertEquals(RoomPoint(0.2f, 0f, -1f), steady.add(RoomPoint(0.2f, 0f, -1f)))
    }

    @Test fun nothingToAimAtIsNoticed() {
        val steady = SteadyPoint(4)
        repeat(5) { assertNull(steady.add(null)) }
        assertTrue(steady.lost)
    }

    @Test fun pointsAppearWhereTheCameraSeesThem() {
        // A camera at the origin that looks along -z with 90° in both directions: x and y divided by the depth.
        val m = FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = -1f; it[11] = -1f }
        val view = ScreenView(m, 200f, 100f)
        assertEquals(100f to 50f, view.place(RoomPoint(0f, 0f, -2f)))
        assertEquals(200f to 0f, view.place(RoomPoint(2f, 2f, -2f)))
        assertNull(view.place(RoomPoint(0f, 0f, 1f)))
        assertNotNull(view.place(RoomPoint(5f, 0f, -1f)))
    }
}

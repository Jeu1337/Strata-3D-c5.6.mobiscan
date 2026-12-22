package app.strata3d.parts

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PartInputTest {

    @Test
    fun `sizes can be typed with a comma or a point`() {
        for ((text, mm) in listOf("8" to 8.0, "8,05" to 8.05, " 12.5 mm" to 12.5, ".5" to 0.5, "120," to 120.0)) {
            assertEquals(text, mm, PartInput.parseMm(text)!!, 1e-12)
        }
    }

    @Test
    fun `anything else is refused`() {
        for (text in listOf("", " ", ".", "0", "-3", "1e3", "8 5", "1.2.3", "NaN", "abc", "8 cm", "200000")) assertNull(text, PartInput.parseMm(text))
    }
}

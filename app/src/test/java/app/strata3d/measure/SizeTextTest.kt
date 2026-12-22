package app.strata3d.measure

import app.strata3d.capture.format.Intrinsics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

class SizeTextTest {

    @Test fun decimalsFollowTheUncertainty() {
        assertEquals("42.35", SizeText.number(Length(42.349, 0.08), Locale.ROOT))
        assertEquals("42.3", SizeText.number(Length(42.349, 0.41), Locale.ROOT))
        assertEquals("0.4", SizeText.plusMinus(Length(42.349, 0.41), Locale.ROOT))
        assertEquals("42,3", SizeText.number(Length(42.349, 0.41), Locale.GERMANY))
    }

    @Test fun readsHeights() {
        assertEquals(12.5, SizeText.parseHeight("12,5 mm")!!, 0.0)
        assertEquals(-0.8, SizeText.parseHeight(" -0.8")!!, 0.0)
        assertEquals(-0.8, SizeText.parseHeight("−.8")!!, 0.0)
        for (wrong in listOf("", "-", "1.2.3", "a", "1e3", "5000", ".")) assertNull(wrong, SizeText.parseHeight(wrong))
    }

    @Test fun writesHeightsWithoutZeros() {
        assertEquals("0", SizeText.height(0.0, Locale.ROOT))
        assertEquals("0", SizeText.height(-0.001, Locale.ROOT))
        assertEquals("12", SizeText.height(12.0, Locale.ROOT))
        assertEquals("100", SizeText.height(100.0, Locale.ROOT))
        assertEquals("-0,8", SizeText.height(-0.8, Locale.GERMANY))
    }

    @Test fun theLensTurnsWithThePhoto() {
        // A mark at (1000, 200) in the stored photo of 4000 × 3000.
        val k = Intrinsics(3000.0, 3000.0, 1000.0, 200.0, 4000, 3000)
        assertEquals(PhotoLens(3000.0, 1000.0, 200.0), MeasurePhoto.upright(k, 0))
        assertEquals(PhotoLens(3000.0, 2799.0, 1000.0), MeasurePhoto.upright(k, 90))
        assertEquals(PhotoLens(3000.0, 2999.0, 2799.0), MeasurePhoto.upright(k, 180))
        assertEquals(PhotoLens(3000.0, 200.0, 2999.0), MeasurePhoto.upright(k, 270))
    }
}

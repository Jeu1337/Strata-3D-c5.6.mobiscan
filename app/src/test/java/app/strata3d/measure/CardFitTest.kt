package app.strata3d.measure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class CardFitTest {

    private fun check(scene: PhotoScene, error: Double, worst: Double, outline: List<Pixel> = scene.outline(error)): FoundCard {
        val card = CardFit.fit(scene.image, outline, scene.guess)
        assertNotNull("card not found", card)
        val a = scene.pixel(scene.left, scene.top); val b = scene.pixel(scene.left + scene.plateWidth, scene.top)
        val c = scene.pixel(scene.left, scene.top + scene.plateDepth)
        val h = scene.plateHeight
        val long = card!!.distance(a, b, h)!!; val short = card.distance(a, c, h)!!
        println("tilt %.1f rms %.2f support %.2f  80 -> %.3f ± %.2f  60 -> %.3f ± %.2f  f %.4f".format(card.pose.tiltDegrees, card.rms, card.support, long.mm, long.plusMinus, short.mm, short.plusMinus, card.pose.lens.focal / scene.lens.focal))
        assertEquals(80.0, long.mm, worst); assertEquals(60.0, short.mm, worst)
        assertTrue(abs(long.mm - 80) < long.plusMinus); assertTrue(abs(short.mm - 60) < short.plusMinus)
        return card
    }

    @Test fun aRoughOutlineGivesExactSizes() { check(PhotoScene(), 12.0, 0.15) }

    @Test fun theOutlineMayStartAnywhereAndRunBothWays() {
        val scene = PhotoScene()
        val o = scene.outline(8.0)
        for (k in 0..3) check(scene, 0.0, 0.15, o.drop(k) + o.take(k))
        check(scene, 0.0, 0.15, o.reversed())
    }

    @Test fun aSteepViewStillGivesTheSize() { check(PhotoScene(tilt = 30.0), 10.0, 0.3) }

    @Test fun aHigherPartNeedsItsHeight() {
        val scene = PhotoScene(plateHeight = 12.0)
        val card = check(scene, 8.0, 0.2)
        val a = scene.pixel(scene.left, scene.top); val b = scene.pixel(scene.left + scene.plateWidth, scene.top)
        // Without the height, 12 mm at a distance of 330 mm make everything almost 4 % too large.
        assertTrue(card.distance(a, b)!!.mm > 82.5)
    }

    @Test fun aWhiteCardOnALightTableIsFound() { check(PhotoScene(cardShade = { _, _ -> 215.0 }, table = 185.0), 8.0, 0.25) }

    @Test fun noCardGivesNothing() {
        val scene = PhotoScene()
        val somewhere = listOf(Pixel(100.0, 900.0), Pixel(400.0, 900.0), Pixel(400.0, 1090.0), Pixel(100.0, 1090.0))
        assertNull(CardFit.fit(scene.image, somewhere, scene.guess))
    }

    @Test fun pixelsAndPlanePointsMatch() {
        val pose = PhotoScene().pose
        val p = PlanePoint(31.0, -17.0)
        val back = pose.toPlane(pose.toPhoto(p, 5.0)!!, 5.0)!!
        assertEquals(p.x, back.x, 1e-9); assertEquals(p.y, back.y, 1e-9)
    }
}

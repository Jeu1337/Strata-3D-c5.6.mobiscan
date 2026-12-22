package app.strata3d.measure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class FinderTest {

    private fun assertCard(scene: PhotoScene) {
        scene.image
        val t = System.nanoTime()
        val card = CardFinder.find(scene.image, scene.guess)
        println("found in %d ms".format((System.nanoTime() - t) / 1_000_000))
        assertNotNull("card not found", card)
        assertTrue("only ${card!!.roundCorners} round corners", card.roundCorners >= 3)
        // The card can be found upside down, which makes no difference to any size.
        for (c in scene.outline(0.0001)) assertTrue(card.corners.minOf { (it - c).length } < 1.5)
    }

    @Test fun findsTheCard() = assertCard(PhotoScene())
    @Test fun findsATurnedCardFromTheSide() = assertCard(PhotoScene(tilt = 28.0, turn = 65.0))
    @Test fun findsASmallCard() = assertCard(PhotoScene(distance = 600.0, turn = -35.0))
    @Test fun findsAWhiteCardOnALightTable() = assertCard(PhotoScene(cardShade = { _, _ -> 215.0 }, table = 185.0))

    @Test fun findsNoCardWhereThereIsNone() {
        val scene = PhotoScene(cardShade = { _, _ -> 95.0 }, table = 95.0)
        assertNull(CardFinder.find(scene.image, scene.guess))
    }

    @Test fun aBoxWithTheShapeOfACardIsNone() {
        val scene = PhotoScene(sharpCorners = true)
        assertEquals(0, CardFit.fit(scene.image, scene.outline(5.0), scene.guess)!!.roundCorners)
        assertNull(CardFinder.find(scene.image, scene.guess))
    }

    @Test fun measuresHolesFromATapInside() {
        for (scene in listOf(PhotoScene(), PhotoScene(tilt = 25.0, plateHeight = 12.0))) {
            val card = CardFit.fit(scene.image, scene.outline(5.0), scene.guess)!!
            for (hole in scene.holes) {
                val tap = scene.pixel(hole.x + hole.diameter * 0.2, hole.y - hole.diameter * 0.15)
                val t = System.nanoTime()
                val round = PlaceFinder.round(scene.image, card, tap, scene.plateHeight)
                assertNotNull("hole of ${hole.diameter} mm", round)
                val d = card.diameter(round!!.centre, round.radius, scene.plateHeight)!!
                println("Ø %.1f -> %.3f ± %.2f support %.2f in %d ms".format(hole.diameter, d.mm, d.plusMinus, round.support, (System.nanoTime() - t) / 1_000_000))
                assertEquals(hole.diameter, d.mm, 0.12)
                assertTrue(abs(d.mm - hole.diameter) < d.plusMinus)
            }
        }
    }

    @Test fun noHoleGivesNothing() {
        val scene = PhotoScene()
        val card = CardFit.fit(scene.image, scene.outline(5.0), scene.guess)!!
        assertNull(PlaceFinder.round(scene.image, card, scene.pixel(66.0, 18.0), near = 4.0))
    }

    @Test fun tapsNextToAnEdgeMoveOntoIt() {
        val scene = PhotoScene()
        val card = CardFit.fit(scene.image, scene.outline(5.0), scene.guess)!!
        val y = scene.top + 5
        val a = scene.pixel(scene.left, y); val b = scene.pixel(scene.left + scene.plateWidth, y)
        val tapA = a + Pixel(5.0, 3.0); val tapB = b + Pixel(-6.0, 2.0)
        val inA = PlaceFinder.edge(scene.image, tapA, tapB, 14.0)!!
        val inB = PlaceFinder.edge(scene.image, tapB, inA, 14.0)!!
        val mm = card.distance(inA, inB)!!
        println("tapped %.2f, on the edges %.3f ± %.2f".format(card.distance(tapA, tapB)!!.mm, mm.mm, mm.plusMinus))
        assertEquals(80.0, mm.mm, 0.25)
    }
}

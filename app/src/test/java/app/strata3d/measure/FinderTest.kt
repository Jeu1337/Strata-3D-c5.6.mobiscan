package app.strata3d.measure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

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
        for ((distance, turn) in listOf(330.0 to 20.0, 250.0 to 0.0, 450.0 to 65.0, 600.0 to -35.0, 750.0 to 10.0)) {
            val scene = PhotoScene(sharpCorners = true, distance = distance, turn = turn)
            assertEquals("from $distance mm", 0, CardFit.fit(scene.image, scene.outline(3.0), scene.guess)!!.roundCorners)
            assertNull("from $distance mm", CardFinder.find(scene.image, scene.guess))
        }
    }

    /** Any photo may miss the card, but none may take something else for it. */
    @Test fun findsTheCardOrNothing() {
        for (sharp in listOf(false, true)) {
            val found = java.util.concurrent.atomic.AtomicInteger()
            java.util.stream.IntStream.range(0, 20).parallel().forEach { i ->
                val r = java.util.Random(977L * i)
                val scene = PhotoScene(
                    tilt = 25 * r.nextDouble(), turn = 180 * r.nextDouble() - 90, distance = 240 + 150 * r.nextDouble(), sharpCorners = sharp,
                    shift = Pixel(-60 + 30 * r.nextDouble(), -10 + 20 * r.nextDouble()), table = if (i % 3 == 0) 185.0 else 95.0, noise = 2 + 4 * r.nextDouble(),
                )
                val card = CardFinder.find(scene.image, scene.guess) ?: return@forEach
                for (c in scene.outline(0.0001)) assertTrue("photo $i, sharp corners $sharp", !sharp && card.corners.minOf { (it - c).length } < 2)
                found.incrementAndGet()
            }
            println("found in ${found.get()} of 20 photos, sharp corners $sharp")
            if (!sharp) assertTrue("only ${found.get()} of 20", found.get() >= 18)
        }
    }

    /** A house of large squares, as the emulated camera shows it. Two of its windows have nearly the shape of a card. */
    @Test fun aHouseWithWindowsHasNoCard() {
        val rows = listOf(
            "99999999999999999999", "99999999999999999999", "99999999999999999999", "99999999999999999999", "99999999999999999999",
            "99999999999999999999", "99999999999999999999", "99999999999999999999", "99999999999999999999", "99999997777777777777",
            "99999987777777773337", "99999777777777773337", "99998733333333333333", "99998733333333333333", "99877733333333333333",
            "79877733333333333333", "79877775555555555555", "49844445555555555555", "49944445555555555555", "99944445000522250005",
            "99999445110522251105", "99999985555522255555", "99999985555522255555", "99999985555522255555", "99999994444444444444",
            "99999994444444444444", "99999994444444444444",
        )
        val shades = intArrayOf(38, 14, 101, 118, 131, 151, 0, 217, 235, 246)
        val wrong = ArrayList<String>()
        for (block in listOf(24, 32, 48, 60, 96)) {
            val random = java.util.Random(5)
            val w = 20 * block; val h = rows.size * block - block / 2
            val image = GrayImage(w, h, ByteArray(w * h) { (shades[rows[it / w / block][it % w / block] - '0'] + 1.5 * random.nextGaussian()).toInt().coerceIn(0, 255).toByte() })
            for (focal in listOf(0.7, 0.8, 0.95, 1.1)) {
                val card = CardFinder.find(image, LensGuess(PhotoLens(max(w, h) * focal, w / 2 - 0.5, h / 2 - 0.5), 0.03))
                if (card != null) wrong += "squares of $block pixels, focal length $focal: %.0f pixels long, %d round corners, rms %.2f".format((card.corners[0] - card.corners[1]).length, card.roundCorners, card.rms)
            }
        }
        assertEquals("", wrong.joinToString("\n"))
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

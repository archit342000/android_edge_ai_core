package com.aanand.edgeaicore

import dev.architanand.console.sphere.SphereLines
import dev.architanand.console.sphere.SphereYield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SphereBareBoxesTest {
    private val everywhere = SphereBareBoxes.Clip(-10_000f, -10_000f, 10_000f, 10_000f)

    private fun assertBox(left: Float, top: Float, width: Float, height: Float, box: SphereYield.Box) {
        assertEquals("left", left, box.left, 1e-4f)
        assertEquals("top", top, box.top, 1e-4f)
        assertEquals("width", width, box.width, 1e-4f)
        assertEquals("height", height, box.height, 1e-4f)
    }

    @Test
    fun eachLineGetsItsOwnBoxAsWideAsItsWords() {
        // A centred paragraph in a 300 px wide view: a long line and a short one under it.
        val lines = listOf(SphereLines.Line(0f, 0f, 300f, 20f), SphereLines.Line(110f, 20f, 190f, 40f))
        val boxes = SphereBareBoxes.words(lines, typeSizePx = 0f, originXPx = 0f, originYPx = 0f, clip = everywhere, density = 1f)
        assertEquals(2, boxes.size)
        assertBox(0f, 0f, 300f, 20f, boxes[0])
        // The short centred line clears only its own words, not the width of the view.
        assertBox(110f, 20f, 80f, 20f, boxes[1])
    }

    @Test
    fun aRowTallerThanItsLettersIsCutToThem() {
        // 20 px type is 24 px of letters; the row is 40 tall, so 8 is cut from the top and the bottom.
        val box = SphereBareBoxes.words(listOf(SphereLines.Line(0f, 0f, 100f, 40f)), 20f, 0f, 0f, everywhere, 1f).single()
        assertBox(0f, 8f, 100f, 24f, box)
    }

    @Test
    fun theBoxesAreOffsetByTheOriginAndInDp() {
        val box = SphereBareBoxes.words(listOf(SphereLines.Line(10f, 0f, 110f, 30f)), 0f, 40f, 60f, everywhere, density = 2f).single()
        assertBox(25f, 30f, 50f, 15f, box)
    }

    @Test
    fun aLineWithNoWordsGivesNothing() {
        assertTrue(SphereBareBoxes.words(listOf(SphereLines.Line(50f, 0f, 50f, 20f)), 0f, 0f, 0f, everywhere, 1f).isEmpty())
    }

    @Test
    fun aLinePartlyOutOfSightIsCutAndOneWhollyOutOfSightGivesNothing() {
        val clip = SphereBareBoxes.Clip(0f, 100f, 400f, 500f)
        val lines = listOf(SphereLines.Line(0f, 0f, 200f, 20f), SphereLines.Line(0f, 90f, 200f, 110f))
        val box = SphereBareBoxes.words(lines, 0f, 0f, 0f, clip, 1f).single()
        assertBox(0f, 100f, 200f, 10f, box)
    }

    @Test
    fun aShapeGivesItsBoundsAndNothingWhenHidden() {
        val shown = SphereBareBoxes.shape(10f, 20f, 23f, 33f, everywhere, density = 2f)
        assertNotNull(shown)
        assertBox(5f, 10f, 6.5f, 6.5f, requireNotNull(shown))
        assertNull(SphereBareBoxes.shape(10f, 20f, 23f, 33f, SphereBareBoxes.Clip(100f, 100f, 200f, 200f), 1f))
    }

    @Test
    fun sameComparesTheBoxesNotTheObjects() {
        val a = listOf(SphereYield.Box(1f, 2f, 3f, 4f), SphereYield.Box(5f, 6f, 7f, 8f))
        val b = listOf(SphereYield.Box(1f, 2f, 3f, 4f), SphereYield.Box(5f, 6f, 7f, 8f))
        assertTrue(SphereBareBoxes.same(a, b))
        assertFalse(SphereBareBoxes.same(a, b.take(1)))
        assertFalse(SphereBareBoxes.same(a, listOf(SphereYield.Box(1f, 2f, 3f, 4f), SphereYield.Box(5f, 6f, 7f, 9f))))
    }
}

package com.aanand.edgeaicore

import dev.architanand.console.sphere.SphereKinds
import dev.architanand.console.sphere.SphereValues
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The app's wiring of the `sphere` library: touch, motion off, rest and strength. The maths itself (dot count, seed,
 * ripple decay, alpha range and order, the pulse) is tested by the library (`SphereMathsTest`, `SphereLayoutTest`).
 */
class DotSphereEngineTest {
    private var now = START_NANOS

    private fun engine(width: Float = 400f, height: Float = 800f, dark: Boolean = false) =
        DotSphereEngine().apply {
            configure(width, height, dark)
            start()
            frame(now)
        }

    /** Runs frames 16 ms apart for [ms] milliseconds. */
    private fun DotSphereEngine.run(ms: Long) {
        val end = now + ms * NANOS_PER_MS
        while (now < end) {
            now += FRAME_NANOS
            frame(now)
        }
    }

    private fun DotSphereEngine.positions() = maths.x.copyOf() + maths.y.copyOf()

    @Test
    fun withMotionOffAFrameATouchAndARippleChangeNothing() {
        val e = engine()
        e.motionEnabled = false
        val before = e.positions()
        e.pointer(10f, 10f)
        e.ripple()
        repeat(30) {
            now += FRAME_NANOS
            e.frame(now)
        }
        e.project()
        assertArrayEquals(before, e.positions(), 0f)
        assertEquals(0.0, e.maths.rippleStrength, 0.0)
    }

    @Test
    fun aTouchMovesTheCentreTowardIt() {
        val e = engine(400f, 800f)
        e.pointer(50f, 100f)
        e.run(1000)
        assertTrue(e.maths.followX < 0)
        assertTrue(e.maths.followY < 0)
    }

    @Test
    fun aTapLeavesTheSphereSettlingWhereItWasTouched() {
        val e = engine(400f, 800f)
        e.pointer(300f, 600f)
        e.run(100) // a tap lasts about 100 ms
        e.release()
        e.run(4000)
        // The centre settles where the finger was, as an offset from the middle of the view.
        assertEquals(100.0, e.maths.followX, 2.0)
        assertEquals(200.0, e.maths.followY, 2.0)
    }

    @Test
    fun aShortStepStillMovesTheSphereAfterDaysOfRunning() {
        val e = engine()
        e.working = true // keeps it from resting
        repeat(4_000_000) { e.maths.advance(64f, pulseOn = true) } // about 71 hours of the longest step, without drawing
        now += 64 * NANOS_PER_MS
        e.frame(now)
        val before = e.positions()
        now += 5 * NANOS_PER_MS
        e.frame(now)
        assertFalse(before.contentEquals(e.positions()))
    }

    @Test
    fun leftAloneItRestsAfterAboutFiveSecondsAndNotBefore() {
        val e = engine()
        e.run(2500)
        assertFalse(e.asleep)
        e.run(1500)
        assertFalse(e.asleep)
        e.run(1500)
        assertTrue(e.asleep)
    }

    @Test
    fun aRestingSphereStandsStill() {
        val e = engine()
        e.run(6000)
        assertTrue(e.asleep)
        val before = e.positions()
        e.run(1000)
        assertArrayEquals(before, e.positions(), 0f)
    }

    @Test
    fun aTouchARippleAndAWakeWakeIt() {
        for (wakeUp in listOf<(DotSphereEngine) -> Unit>({ it.pointer(10f, 10f) }, { it.ripple() }, { it.wake() })) {
            val e = engine()
            e.run(6000)
            assertTrue(e.asleep)
            wakeUp(e)
            assertFalse(e.asleep)
            e.run(500)
            assertFalse(e.asleep)
        }
    }

    @Test
    fun aHeldFingerWorkAndARunningRippleKeepItMovingAndALiftedFingerDoesNot() {
        val held = engine().apply { pointer(10f, 10f) }
        val working = engine().apply { working = true }
        held.run(10_000)
        working.run(10_000)
        assertFalse(held.asleep)
        assertFalse(working.asleep)

        val rippled = engine().apply { ripple() }
        rippled.run(5000)
        assertTrue(rippled.maths.rippleStrength > 0.0)
        assertFalse(rippled.asleep)

        held.release()
        held.run(6000)
        assertTrue(held.asleep)
    }

    @Test
    fun stopLetsGoOfTheFinger() {
        val e = engine().apply { pointer(10f, 10f) }
        e.stop()
        e.start()
        e.run(6000)
        assertTrue(e.asleep)
    }

    @Test
    fun theStrengthFollowsTheKindTheModeAndThePhone() {
        val phone = engine(400f, 800f)
        val wide = engine(1280f, 800f)
        assertEquals(SphereValues.open.day * SphereValues.PHONE_FACTOR, phone.strength(still = true), 1e-6f)
        assertEquals(SphereValues.open.day, wide.strength(still = true), 1e-6f)
        wide.kind = SphereKinds.Kind.READING
        assertEquals(SphereValues.read.day, wide.strength(still = true), 1e-6f)
        val night = engine(1280f, 800f, dark = true)
        assertEquals(SphereValues.open.night, night.strength(still = true), 1e-6f)
        assertTrue(SphereValues.open.day > SphereValues.read.day)
    }

    @Test
    fun aReadingScreenDimsAtOnceAndAnOpenOneEasesBack() {
        val e = engine(1280f, 800f)
        val open = e.strength(still = false)
        e.kind = SphereKinds.Kind.READING
        e.run(16)
        assertEquals(SphereValues.read.day, e.strength(still = false), 1e-6f)
        e.kind = SphereKinds.Kind.OPEN
        e.run(16)
        val easing = e.strength(still = false)
        assertTrue(easing > SphereValues.read.day && easing < open)
        e.run(1000)
        assertEquals(open, e.strength(still = false), 1e-6f)
    }

    @Test
    fun noStarsByDayAndAllOfThemAtNightOnAnOpenScreen() {
        assertEquals(0f, engine(dark = false).starsAlpha(still = true), 0f)
        val night = engine(dark = true)
        assertEquals(1f, night.starsAlpha(still = true), 0f)
        assertTrue(night.stars.count > 0)
    }

    @Test
    fun nothingIsDrawnBeforeTheViewHasASize() {
        val e = DotSphereEngine()
        e.configure(0f, 0f, dark = false)
        e.start()
        e.frame(now)
        assertEquals(0f, e.strength(still = true), 0f)
        assertEquals(0, e.maths.count)
    }

    @Test
    fun aTouchAndARippleBeforeTheFirstSizeChangeNothing() {
        val e = DotSphereEngine()
        e.pointer(10f, 10f)
        e.ripple()
        e.configure(400f, 800f, dark = false)
        e.start()
        e.frame(now)
        assertEquals(0.0, e.maths.followX, 0.0)
        assertEquals(0.0, e.maths.rippleStrength, 0.0)
    }

    @Test
    fun theSameSizeKeepsTheLayoutAndANewSizeMakesANewOne() {
        val e = engine(400f, 800f)
        val first = e.layout
        e.configure(400f, 800f, dark = false)
        assertSame(first, e.layout)
        e.configure(800f, 400f, dark = false)
        assertNotSame(first, e.layout)
        assertEquals(800f, e.layout.widthDp, 0f)
    }

    private companion object {
        const val NANOS_PER_MS = 1_000_000L
        const val FRAME_NANOS = 16 * NANOS_PER_MS
        const val START_NANOS = 1_000_000_000L
    }
}

package com.aanand.edgeaicore

import dev.architanand.console.sphere.SphereEngine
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
 * How the app uses the `sphere` library's `SphereEngine` (`DotSphereView` drives one): touch, motion off, rest and strength.
 * The engine's own maths (dot count, seed, ripple decay, alpha range and order, the pulse) is tested by the library
 * (`SphereMathsTest`, `SphereLayoutTest`, `SphereEngineTest`). The calls here are the ones the view makes: a frame carries
 * the kind of screen and whether the app works, a ripple is asked for with the next frame, and the view runs no frame
 * while animations are off.
 */
class SphereEngineUseTest {
    private var now = START_NANOS
    private var kind = SphereKinds.Kind.OPEN
    private var working = false
    private var ripple = false

    private fun engine(width: Float = 400f, height: Float = 800f, dark: Boolean = false): SphereEngine {
        kind = SphereKinds.Kind.OPEN
        working = false
        ripple = false
        return SphereEngine().apply {
            configure(width, height, dark)
            start()
            step()
        }
    }

    /** One frame as the view draws it. */
    private fun SphereEngine.step() {
        frame(now, kind, working, ripple)
        ripple = false
        project()
    }

    /** Runs frames 16 ms apart for [ms] milliseconds. */
    private fun SphereEngine.run(ms: Long) {
        val end = now + ms * NANOS_PER_MS
        while (now < end) {
            now += FRAME_NANOS
            step()
        }
    }

    private fun SphereEngine.positions() = maths.x.copyOf() + maths.y.copyOf()

    @Test
    fun withMotionOffAFrameATouchAndARippleChangeNothing() {
        val e = engine()
        e.stop() // with animations off the view stops the engine and runs no frame (DotSphereView has no unit test; the device checks cover it)
        val before = e.positions()
        e.pointer(10f, 10f, pressed = true)
        repeat(30) { now += FRAME_NANOS }
        e.project()
        assertArrayEquals(before, e.positions(), 0f)
        assertEquals(0.0, e.maths.rippleStrength, 0.0)
    }

    @Test
    fun aTouchMovesTheCentreTowardIt() {
        val e = engine(400f, 800f)
        e.pointer(50f, 100f, pressed = true)
        e.run(1000)
        assertTrue(e.maths.followX < 0)
        assertTrue(e.maths.followY < 0)
    }

    @Test
    fun aTapLeavesTheSphereSettlingWhereItWasTouched() {
        val e = engine(400f, 800f)
        e.pointer(300f, 600f, pressed = true)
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
        working = true // keeps it from resting
        repeat(4_000_000) { e.maths.advance(64f, pulseOn = true) } // about 71 hours of the longest step, without drawing
        now += 64 * NANOS_PER_MS
        e.step()
        val before = e.positions()
        now += 5 * NANOS_PER_MS
        e.step()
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
        for (wakeUp in listOf<(SphereEngine) -> Unit>({ it.pointer(10f, 10f, pressed = true) }, { ripple = true; it.wake() }, { it.wake() })) {
            val e = engine()
            e.run(6000)
            assertTrue(e.asleep)
            wakeUp(e)
            e.step()
            assertFalse(e.asleep)
            e.run(500)
            assertFalse(e.asleep)
        }
    }

    @Test
    fun aHeldFingerAndWorkKeepItMovingAndALiftedFingerDoesNot() {
        val held = engine().apply { pointer(10f, 10f, pressed = true) }
        held.run(10_000)
        assertFalse(held.asleep)

        held.release()
        held.run(6000)
        assertTrue(held.asleep)

        val busy = engine()
        working = true
        busy.run(10_000)
        assertFalse(busy.asleep)
    }

    @Test
    fun aRippleIsRungByTheNextFrameAndWakesTheSphere() {
        val e = engine()
        e.run(6000)
        assertTrue(e.asleep)
        ripple = true
        e.step()
        assertFalse(e.asleep)
        assertTrue(e.maths.rippleStrength > 0.0)
    }

    @Test
    fun stopLetsGoOfTheFinger() {
        val e = engine().apply { pointer(10f, 10f, pressed = true) }
        e.stop() // the view's stop also releases the finger
        e.release()
        e.start()
        e.run(6000)
        assertTrue(e.asleep)
    }

    @Test
    fun theStrengthFollowsTheKindTheModeAndThePhone() {
        val phone = engine(400f, 800f)
        assertEquals(SphereValues.open.day * SphereValues.PHONE_FACTOR, phone.strength(SphereKinds.Kind.OPEN, still = true), 1e-6f)
        val wide = engine(1280f, 800f)
        assertEquals(SphereValues.open.day, wide.strength(SphereKinds.Kind.OPEN, still = true), 1e-6f)
        assertEquals(SphereValues.read.day, wide.strength(SphereKinds.Kind.READING, still = true), 1e-6f)
        val night = engine(1280f, 800f, dark = true)
        assertEquals(SphereValues.open.night, night.strength(SphereKinds.Kind.OPEN, still = true), 1e-6f)
        assertTrue(SphereValues.open.day > SphereValues.read.day)
    }

    @Test
    fun aReadingScreenDimsAtOnceAndAnOpenOneEasesBack() {
        val e = engine(1280f, 800f)
        val open = e.strength(SphereKinds.Kind.OPEN, still = false)
        kind = SphereKinds.Kind.READING
        e.run(16)
        assertEquals(SphereValues.read.day, e.strength(kind, still = false), 1e-6f)
        kind = SphereKinds.Kind.OPEN
        e.run(16)
        val easing = e.strength(kind, still = false)
        assertTrue(easing > SphereValues.read.day && easing < open)
        e.run(1000)
        assertEquals(open, e.strength(kind, still = false), 1e-6f)
    }

    @Test
    fun noStarsByDayAndAllOfThemAtNightOnAnOpenScreen() {
        assertEquals(0f, engine(dark = false).starsAlpha(SphereKinds.Kind.OPEN, still = true), 0f)
        val night = engine(dark = true)
        assertEquals(1f, night.starsAlpha(SphereKinds.Kind.OPEN, still = true), 0f)
        assertTrue(night.stars.count > 0)
    }

    @Test
    fun nothingIsDrawnBeforeTheViewHasASize() {
        val e = SphereEngine()
        e.configure(0f, 0f, dark = false)
        e.start()
        e.frame(now, SphereKinds.Kind.OPEN, pulsing = false)
        assertEquals(0f, e.strength(SphereKinds.Kind.OPEN, still = true), 0f)
        assertEquals(0, e.maths.count)
    }

    @Test
    fun aTouchBeforeTheFirstSizeChangesNothing() {
        val e = SphereEngine()
        e.start()
        e.pointer(10f, 10f, pressed = true)
        e.configure(400f, 800f, dark = false)
        e.frame(now, SphereKinds.Kind.OPEN, pulsing = false)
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

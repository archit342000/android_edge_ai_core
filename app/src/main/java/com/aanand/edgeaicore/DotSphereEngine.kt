package com.aanand.edgeaicore

import dev.architanand.console.sphere.SphereKinds
import dev.architanand.console.sphere.SphereLayout
import dev.architanand.console.sphere.SphereMaths
import dev.architanand.console.sphere.SphereRest
import dev.architanand.console.sphere.SphereRules
import dev.architanand.console.sphere.SphereStars
import dev.architanand.console.sphere.SphereStrength

/**
 * Everything the dot sphere does between the app and the canvas (rule book Part 3), as plain Kotlin: the library's
 * [SphereMaths], night [stars], [SphereRest] and the animated strengths of the dots and the stars. The Views twin of the
 * Console at Rest Compose library's `SphereEngine`, which the app does not take. `DotSphereView` owns one, feeds it frames,
 * touches and the app's state, and draws what [maths] and [stars] hold. Main thread only.
 *
 * Time moves only in [frame]. The view calls [configure] when its size changes, and the draw calls [strength] and
 * [starsAlpha]; [project] puts the dots on the screen for the last configure. Before the first [configure] nothing happens.
 */
class DotSphereEngine {
    val maths = SphereMaths(0)

    /** The night stars behind the dots (rule book 3.4), for the size of the last [configure]. */
    val stars = SphereStars()

    /** The layout of the last [configure]; empty before the first one and for a view with no size. */
    var layout: SphereLayout = SphereLayout.EMPTY
        private set

    /** False when the device asks for less motion: no frames run, and touches and ripples change nothing. */
    var motionEnabled = true

    /** Open (the Server tab's top) or reading (everything else): the strength the dots and stars are drawn at (rule 3.2). */
    var kind: SphereKinds.Kind = SphereKinds.Kind.OPEN

    /** The app is working (a server starting, a test or a size being tried): the sphere pulses and does not rest. */
    var working = false

    /** True once the sphere has come to a stop (rule book 3.1): no more frames are needed until [wake]. */
    val asleep: Boolean get() = rest.asleep

    private val rest = SphereRest()
    private val strengthAnimator = SphereStrength.Animator()
    private val starsAnimator = SphereStrength.Animator()
    private var dark = false
    private var cap = SphereRules.depthAlphaCap(dark = false)
    private var down = false
    private var lastNanos = NO_FRAME

    /** Sizes the sphere for a view of [widthDp] by [heightDp] in the day or night ([dark]) mode; the same size keeps the layout. */
    fun configure(widthDp: Float, heightDp: Float, dark: Boolean) {
        if (widthDp != layout.widthDp || heightDp != layout.heightDp) layout = SphereLayout.of(widthDp, heightDp)
        this.dark = dark
        cap = SphereRules.depthAlphaCap(dark)
        if (layout.isEmpty) return
        maths.configure(layout.dotCount)
        stars.configure(layout.widthDp, layout.heightDp)
    }

    /** A frame loop starts: the clock starts afresh and the sphere is awake. */
    fun start() {
        lastNanos = NO_FRAME
        wake()
    }

    /** The frame loop ends: the finger is let go, the ripple and the pulse come to rest, so nothing is left half moved. */
    fun stop() {
        down = false
        maths.rest()
        lastNanos = NO_FRAME
    }

    /** Something touched the sphere or the app: it eases back to full speed, and the clock starts afresh after a rest. */
    fun wake() {
        if (rest.asleep) lastNanos = NO_FRAME
        rest.wake()
    }

    /**
     * A finger is down at ([xDp], [yDp]) of the view: the centre follows it and the ball leans toward it, easing in [frame],
     * and stays there after the finger lifts (rule book 3.1). Ignored while motion is off or before the first [configure].
     */
    fun pointer(xDp: Float, yDp: Float) {
        if (!motionEnabled || layout.isEmpty) return
        down = true
        val halfWidth = layout.widthDp / 2f
        val halfHeight = layout.heightDp / 2f
        val offsetX = xDp.coerceIn(0f, layout.widthDp) - halfWidth
        val offsetY = yDp.coerceIn(0f, layout.heightDp) - halfHeight
        maths.aim(offsetX, offsetY, offsetX / halfWidth, offsetY / halfHeight)
        wake()
    }

    /** The finger lifted: it no longer keeps the sphere moving. */
    fun release() {
        down = false
    }

    /** A ripple for a commit (rule book 3.1: the person sends or commits something). Ignored while motion is off. */
    fun ripple() {
        if (!motionEnabled || layout.isEmpty) return
        maths.ripple(layout.radiusDp, SphereRules.SEND_RIPPLE_STRENGTH)
        wake()
    }

    /**
     * One frame at [nowNanos] (the frame's own time): the rest counts real time, the maths moves by the capped step times
     * the rest's energy, both strengths move toward their targets and the dots are projected. Does nothing while motion is
     * off or before the first [configure].
     */
    fun frame(nowNanos: Long) {
        if (!motionEnabled || layout.isEmpty) return
        val dt = if (lastNanos == NO_FRAME) 0f else ((nowNanos - lastNanos) / NANOS_PER_MS).coerceIn(0f, SphereRules.MAX_STEP_MS)
        lastNanos = nowNanos
        // A finger held down, the app working or a ripple still running keeps it moving; the rest is counted from then.
        val moving = down || working || maths.rippleStrength > 0.0
        val energy = rest.step(nowNanos / NANOS_PER_MS_LONG, moving)
        maths.advance(dt * energy, working)
        strengthAnimator.advance(strengthTarget(), dt, still = false, fallAtOnce = true)
        starsAnimator.advance(starsTarget(), dt, still = false, fallAtOnce = true)
        project()
    }

    /** The strength to draw the dots at; under [still] the target at once. 0 before the first [configure]. */
    fun strength(still: Boolean): Float {
        if (layout.isEmpty) return 0f
        return strengthAnimator.advance(strengthTarget(), 0f, still, fallAtOnce = true)
    }

    /** The alpha of the star layer (rule book 3.4): 1 at night behind an open screen, 0.4 behind a reading one, 0 by day. */
    fun starsAlpha(still: Boolean): Float {
        if (layout.isEmpty) return 0f
        return starsAnimator.advance(starsTarget(), 0f, still, fallAtOnce = true)
    }

    /** Puts the dots on the screen for the layout of the last [configure]. */
    fun project() {
        if (layout.isEmpty) return
        maths.project(layout, cap)
    }

    private fun strengthTarget() = SphereStrength.target(kind, dark, layout.phone)

    private fun starsTarget() = SphereStars.layerAlpha(dark, kind, shows = true)

    private companion object {
        const val NO_FRAME = -1L
        const val NANOS_PER_MS = 1_000_000f
        const val NANOS_PER_MS_LONG = 1_000_000L
    }
}

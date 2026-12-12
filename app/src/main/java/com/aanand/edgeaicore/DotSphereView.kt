package com.aanand.edgeaicore

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.SystemClock
import android.util.AttributeSet
import android.util.Log
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.withScale
import dev.architanand.console.sphere.SphereEngine
import dev.architanand.console.sphere.SphereKinds
import dev.architanand.console.sphere.SphereLines
import dev.architanand.console.sphere.SphereMaths
import dev.architanand.console.sphere.SphereYield
import dev.architanand.console.views.R as ConsoleR

/**
 * The background of every screen: the dot sphere (rule book Part 3) and, at night, the still stars, drawn by the Console
 * at Rest `sphere` library's [SphereEngine], which this view drives. Dots give way under every view marked bare with [markBare] (rule 3.3):
 * one box per line of words and one per shape, measured again before every draw. Left alone it comes to rest and asks for no
 * more frames until something wakes it (rule 3.1). It hands the same dots to the [SphereFrostView]s that frost the floating
 * pieces. The frame loop runs only between [start] and [stop] (the activity's resume and pause); when the system turns
 * animations off it draws one still frame.
 */
class DotSphereView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs),
    Choreographer.FrameCallback {

    /** What a bare view reports to the sphere: each line of its words, or its own bounds as one shape. */
    enum class Bare { WORDS, SHAPE }

    private val density = resources.displayMetrics.density
    private val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private val engine = SphereEngine()
    // What the engine does not keep (it is told on each call): the kind of screen in front, whether the app is working, whether
    // animations run, and a ripple asked for that the next frame rings.
    private var kind = SphereKinds.Kind.OPEN
    private var working = false
    private var motionEnabled = true
    private var rippleAsked = false
    private val palette = DOT_COLOURS.map { ContextCompat.getColor(context, it) }.toIntArray()
    private val starColour = ContextCompat.getColor(context, ConsoleR.color.console_fg)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frosts = mutableListOf<SphereFrostView>()
    private val generatingIntervalMs = resources.getInteger(R.integer.sphere_frame_interval_ms)
    private val activeIntervalMs = resources.getInteger(R.integer.sphere_frame_interval_active_ms)
    private val activeAfterTouchMs = resources.getInteger(R.integer.sphere_active_after_touch_ms)
    private var lastTouchMs = 0L
    private var lastDrawnNanos = 0L

    private val location = IntArray(2)
    /** Between start() and stop(): the activity is showing, so the sphere moves whenever the system allows it. */
    private var wanted = false
    /** A frame callback is waiting: every request for a frame goes through [postFrame], so there is never a second one. */
    private var framePosted = false
    private var resting = false
    private val motionCheckMs = resources.getInteger(R.integer.motion_setting_check_ms).toLong()
    /** While still because animations are off, looks again now and then: they can be turned back on while showing. */
    private val motionCheck = object : Runnable {
        override fun run() {
            if (!wanted) return
            if (ValueAnimator.areAnimatorsEnabled()) start() else postDelayed(this, motionCheckMs)
        }
    }

    // The bare views of the window (rescanned on each layout) and the boxes they report (measured before each draw).
    private var bareViews: List<View> = emptyList()
    private var boxes: List<SphereYield.Box> = emptyList()
    private val visible = Rect()
    private val bareLines = ArrayList<SphereLines.Line>()
    private val scanBare = ViewTreeObserver.OnGlobalLayoutListener { bareViews = collectBare(rootView) }
    private val measureBare = ViewTreeObserver.OnPreDrawListener {
        measureBoxes()
        true
    }

    private val still: Boolean get() = !motionEnabled

    /** The sphere's current strength (0..1): the library's open or reading strength for the mode, with the phone factor. */
    val currentStrength: Float get() = engine.strength(kind, still)

    /** Open screens show the sphere at full strength; reading screens dim it (rule book 3.2). */
    fun setOpen(isOpen: Boolean) {
        val next = if (isOpen) SphereKinds.Kind.OPEN else SphereKinds.Kind.READING
        if (kind == next) return
        kind = next
        wake()
        if (!framePosted) invalidateAll()
    }

    /**
     * Starts the frame loop, or draws one still frame when animations are off; while still it looks at the setting again every
     * `motion_setting_check_ms` and starts moving by itself when animations come back. Call from `onResume`.
     */
    fun start() {
        wanted = true
        removeCallbacks(motionCheck)
        motionEnabled = ValueAnimator.areAnimatorsEnabled()
        if (!motionEnabled) {
            cancelFrame()
            rippleAsked = false
            stopEngine()
            engine.project()
            invalidateAll()
            postDelayed(motionCheck, motionCheckMs)
            return
        }
        engine.start()
        resting = false
        postFrame()
    }

    /** Stops the frame loop. Call from `onPause`. */
    fun stop() {
        wanted = false
        removeCallbacks(motionCheck)
        cancelFrame()
        rippleAsked = false
        stopEngine()
    }

    /** The frame loop ends: the finger is let go as well (the library's `stop` leaves it to the caller), so nothing is left half moved. */
    private fun stopEngine() {
        engine.stop()
        engine.release()
    }

    /** Something happened (a touch, a change of tab, a commit, work starting): a resting sphere moves again. */
    fun wake() {
        engine.wake()
        if (!wanted || !motionEnabled) return
        if (resting) {
            resting = false
            Log.d(TAG, "Sphere woke")
        }
        postFrame()
    }

    /** A ripple through the sphere for a commit (server switched on, token generated). */
    fun ripple() {
        // Rung by the next frame; with animations off there is no frame, and nothing is drawn moving.
        if (motionEnabled) rippleAsked = true
        wake()
    }

    /** Pulses while the app works (a model loading, a test running); work keeps it from resting. */
    fun setWorking(working: Boolean) {
        val started = working && !this.working
        this.working = working
        if (started) wake()
    }

    /** The touch ended: the smoother frame rate runs on while the sphere settles, and the finger no longer keeps it moving. */
    fun touchEnded() {
        lastTouchMs = SystemClock.uptimeMillis()
        engine.release()
    }

    /** Leans toward a finger at window coordinates ([x], [y]) in pixels. */
    fun leanToward(x: Float, y: Float) {
        getLocationInWindow(location)
        engine.pointer((x - location[0]) / density, (y - location[1]) / density, pressed = true)
        lastTouchMs = SystemClock.uptimeMillis()
        wake()
    }

    internal fun addFrost(frost: SphereFrostView) {
        if (frost !in frosts) frosts.add(frost)
    }

    internal fun removeFrost(frost: SphereFrostView) {
        frosts.remove(frost)
    }

    override fun doFrame(frameTimeNanos: Long) {
        framePosted = false
        if (!wanted) return
        // Animations can be turned off while the activity stays showing (quick settings): draw the still frame and stop.
        if (!ValueAnimator.areAnimatorsEnabled()) {
            start()
            return
        }
        // Every frame, as in the script, except while a reply is generated: then the model gets the CPU and the sphere
        // draws slowly, with a smoother rate for a moment after a touch or while a ripple runs.
        val touched = engine.maths.rippleStrength > 0.0 || SystemClock.uptimeMillis() - lastTouchMs < activeAfterTouchMs
        val interval = GenerationTracker.sphereFrameIntervalMs(GenerationTracker.active, touched, generatingIntervalMs, activeIntervalMs)
        if (interval > 0 && lastDrawnNanos != 0L && (frameTimeNanos - lastDrawnNanos) / NANOS_PER_MS < interval) {
            postFrame()
            return
        }
        // No size yet: nothing to move; onSizeChanged starts the loop again once there is one.
        if (engine.layout.isEmpty) {
            resting = true
            return
        }
        lastDrawnNanos = frameTimeNanos
        engine.frame(frameTimeNanos, kind, working, ripple = rippleAsked)
        rippleAsked = false
        engine.project()
        invalidateAll()
        if (engine.asleep) {
            resting = true
            Log.d(TAG, "Sphere at rest")
        } else {
            postFrame()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnGlobalLayoutListener(scanBare)
        viewTreeObserver.addOnPreDrawListener(measureBare)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        engine.configure(w / density, h / density, dark)
        engine.project()
        wake()
    }

    override fun onDetachedFromWindow() {
        stop()
        viewTreeObserver.removeOnGlobalLayoutListener(scanBare)
        viewTreeObserver.removeOnPreDrawListener(measureBare)
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.withScale(density, density) {
            drawStars(this)
            drawDots(this, currentStrength)
        }
    }

    /**
     * Draws the current dots at [alphaScale] onto [canvas], whose units are dp relative to this view. Each dot gives way
     * under the bare boxes (rule book 3.3): it shrinks and fades near one and is not drawn inside it.
     */
    internal fun drawDots(canvas: Canvas, alphaScale: Float) {
        if (alphaScale <= 0f) return
        val maths = engine.maths
        for (k in 0 until maths.count) {
            val i = maths.order[k]
            if (maths.alpha[i] == SphereMaths.SKIPPED_ALPHA) continue
            val show = if (boxes.isEmpty()) 1f else SphereYield.at(boxes, maths.x[i], maths.y[i])
            if (show < SphereYield.hideBelow) continue
            paint.color = palette[maths.colour[i]]
            paint.alpha = (maths.alpha[i] * alphaScale * show * FULL_ALPHA).toInt().coerceIn(0, FULL_ALPHA)
            canvas.drawCircle(maths.x[i], maths.y[i], SphereYield.size(maths.size[i], show), paint)
        }
    }

    private fun drawStars(canvas: Canvas) {
        val layer = engine.starsAlpha(kind, still)
        if (layer <= 0f) return
        val stars = engine.stars
        paint.color = starColour
        for (i in 0 until stars.count) {
            paint.alpha = (stars.alpha[i] * layer * FULL_ALPHA).toInt().coerceIn(0, FULL_ALPHA)
            canvas.drawCircle(stars.x[i], stars.y[i], stars.radius[i], paint)
        }
    }

    private fun postFrame() {
        if (framePosted) return
        framePosted = true
        Choreographer.getInstance().postFrameCallback(this)
    }

    private fun cancelFrame() {
        Choreographer.getInstance().removeFrameCallback(this)
        framePosted = false
    }

    /** Every view under [view] (itself included) marked with [markBare]. */
    private fun collectBare(view: View, out: MutableList<View> = ArrayList()): List<View> {
        if (view.getTag(R.id.sphere_bare) is Bare) out.add(view)
        if (view is ViewGroup) for (i in 0 until view.childCount) collectBare(view.getChildAt(i), out)
        return out
    }

    /** Measures the box of every bare view that shows, relative to this view; redraws when they changed. */
    private fun measureBoxes() {
        getLocationInWindow(location)
        val sphereX = location[0].toFloat()
        val sphereY = location[1].toFloat()
        val measured = ArrayList<SphereYield.Box>()
        for (view in bareViews) {
            // A view on a hidden page keeps its old bounds; only one that is shown, and only the part that shows, counts.
            if (!view.isShown || !view.getGlobalVisibleRect(visible)) continue
            val clip = SphereBareBoxes.Clip(
                visible.left - sphereX, visible.top - sphereY, visible.right - sphereX, visible.bottom - sphereY,
            )
            view.getLocationInWindow(location)
            val x = location[0] - sphereX
            val y = location[1] - sphereY
            if (view.getTag(R.id.sphere_bare) == Bare.WORDS) {
                // Words report their lines, never their view's rectangle; until the text is laid out they report nothing.
                val layout = (view as? TextView)?.layout ?: continue
                bareLines.clear()
                for (line in 0 until layout.lineCount) {
                    bareLines.add(
                        SphereLines.Line(
                            layout.getLineLeft(line), layout.getLineTop(line).toFloat(),
                            layout.getLineRight(line), layout.getLineBottom(line).toFloat(),
                        )
                    )
                }
                val originX = x + view.totalPaddingLeft - view.scrollX
                val originY = y + view.totalPaddingTop - view.scrollY
                measured.addAll(SphereBareBoxes.words(bareLines, view.textSize, originX, originY, clip, density))
            } else {
                SphereBareBoxes.shape(x, y, x + view.width, y + view.height, clip, density)?.let(measured::add)
            }
        }
        if (SphereBareBoxes.same(measured, boxes)) return
        boxes = measured
        // A diagnostic for the device check of rule 3.3 (lit dots inside the boxes), off unless
        // `adb shell setprop log.tag.DotSphereView DEBUG`.
        if (Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "Bare boxes (dp): " + measured.joinToString { "[%.1f,%.1f %.1fx%.1f]".format(it.left, it.top, it.width, it.height) })
        }
        invalidateAll()
    }

    private fun invalidateAll() {
        invalidate()
        frosts.forEach { it.invalidate() }
    }

    companion object {
        private const val TAG = "DotSphereView"
        private const val NANOS_PER_MS = 1_000_000f
        private const val FULL_ALPHA = 255
        private val DOT_COLOURS = intArrayOf(
            ConsoleR.color.console_dot_1, ConsoleR.color.console_dot_2, ConsoleR.color.console_dot_3,
            ConsoleR.color.console_dot_4, ConsoleR.color.console_dot_5,
        )

        /**
         * Marks [views] as bare on the open sphere (rule book 3.3): the dots give way under each line of their words
         * ([Bare.WORDS], for a TextView) or under each one's bounds ([Bare.SHAPE]: a status light with its ring, the working
         * dots, a button with no fill). Solid things are not marked. The sphere finds marked views in its window by itself.
         */
        fun markBare(kind: Bare, vararg views: View) {
            for (view in views) view.setTag(R.id.sphere_bare, kind)
        }
    }
}

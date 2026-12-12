package com.aanand.edgeaicore

import android.animation.AnimatorInflater
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.Choreographer
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.widget.TextViewCompat
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import dev.architanand.console.views.R as ConsoleR
import kotlin.math.ceil

/**
 * The window's own dim is off (ThemeOverlay.Console.BottomSheetDialog): the full-window container of a bottom sheet takes the
 * library's scrim colour instead. Call it after `setContentView`. The confirming sheet and the drop-down's sheet share it.
 */
internal fun BottomSheetDialog.tintScrim() {
    findViewById<View>(com.google.android.material.R.id.container)
        ?.setBackgroundColor(ContextCompat.getColor(context, ConsoleR.color.console_scrim))
}

/**
 * The Console at Rest pieces `MainActivity` and its tabs show from code: the brief message, the confirming sheet, the
 * explain card, the notice strip, the busy spinner on buttons and the working movements (pulsing status light, working
 * dots). With the system's animations off, looping movements draw their first frame and stay still. Main thread only.
 */
class ConsoleUi(private val context: Context, private val briefHost: ViewGroup) {
    private val res = context.resources
    private var brief: TextView? = null
    private val hideBrief = Runnable { brief?.let { briefHost.removeView(it) }; brief = null }
    /** Each looping movement: its frame for a time in ms since it started, and when it started. */
    private class Loop(val start: Long, val frame: (Long) -> Unit)
    private val loops = LinkedHashMap<Any, Loop>()
    private val loopIntervalMs = res.getInteger(R.integer.sphere_frame_interval_ms)
    private var lastTickMs = 0L
    private var paused = false
    private var sheet: BottomSheetDialog? = null
    private val motionCheckMs = res.getInteger(R.integer.motion_setting_check_ms).toLong()
    /** While still because of the system setting, looks again now and then: it can be turned back on while showing. */
    private val motionCheck = object : Runnable {
        override fun run() {
            if (paused) return
            if (ValueAnimator.areAnimatorsEnabled()) startTicker() else briefHost.postDelayed(this, motionCheckMs)
        }
    }

    // The working dots' dotBounce numbers (pieces.xml, .dots i), read once.
    private val dotPeriod = res.getInteger(R.integer.working_dots_loop_ms)
    private val dotDelay = res.getInteger(R.integer.working_dot_delay_ms)
    private val dotRestAlpha = ResourcesCompat.getFloat(res, R.dimen.working_dot_alpha_rest)
    private val dotRestScale = ResourcesCompat.getFloat(res, R.dimen.working_dot_scale_rest)
    private val dotPeakScale = ResourcesCompat.getFloat(res, R.dimen.working_dot_scale_peak)
    private val dotPeakAt = ResourcesCompat.getFloat(res, R.dimen.working_dot_peak_at)
    private val dotRestFrom = ResourcesCompat.getFloat(res, R.dimen.working_dot_rest_from)
    private val dotEase = PathInterpolator(
        ResourcesCompat.getFloat(res, R.dimen.working_dot_ease_x1), ResourcesCompat.getFloat(res, R.dimen.working_dot_ease_y1),
        ResourcesCompat.getFloat(res, R.dimen.working_dot_ease_x2), ResourcesCompat.getFloat(res, R.dimen.working_dot_ease_y2),
    )::getInterpolation

    private val ticker = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (paused || loops.isEmpty()) return
            if (!ValueAnimator.areAnimatorsEnabled()) {
                startTicker()
                return
            }
            val now = SystemClock.uptimeMillis()
            if (now - lastTickMs >= loopIntervalMs) {
                lastTickMs = now
                loops.values.toList().forEach { it.frame(now - it.start) }
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /**
     * Shows [text] at the bottom centre for 2.6 s (rule book 7.11), with its [kind]'s mark before it and no cross, replacing any
     * brief message already showing.
     */
    fun brief(text: CharSequence, kind: BriefKind = BriefKind.INFO) {
        brief?.let {
            it.removeCallbacks(hideBrief)
            briefHost.removeView(it)
        }
        val view = TextView(context, null, 0, R.style.Widget_Console_Brief).apply {
            this.text = text
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            val icon = ContextCompat.getDrawable(context, kind.icon)?.mutate()?.apply {
                val size = res.getDimensionPixelSize(R.dimen.brief_icon_size)
                setBounds(0, 0, size, size)
            }
            setCompoundDrawablesRelative(icon, null, null, null)
            TextViewCompat.setCompoundDrawableTintList(this, ContextCompat.getColorStateList(context, kind.iconColour))
        }
        val params = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            bottomMargin = res.getDimensionPixelSize(R.dimen.brief_bottom_offset)
        }
        briefHost.addView(view, params)
        brief = view
        if (ValueAnimator.areAnimatorsEnabled()) {
            AnimatorInflater.loadAnimator(context, R.animator.pop_over_in).apply { setTarget(view) }.start()
        }
        view.postDelayed(hideBrief, res.getInteger(R.integer.brief_duration_ms).toLong())
    }

    /**
     * A sheet rising from the bottom that confirms something that cannot be undone (rule book 7.11, Part 6): its handle, [title]
     * as the question, [body] saying what is lost, the red [action] and a plain Cancel under it, over the library's scrim.
     * Back or Cancel closes it without acting.
     */
    fun confirm(title: CharSequence, body: CharSequence, action: CharSequence, onConfirm: () -> Unit) {
        val dialog = BottomSheetDialog(context)
        val sheet = LayoutInflater.from(dialog.context).inflate(R.layout.sheet_confirm, briefHost, false)
        sheet.findViewById<TextView>(R.id.tv_sheet_title).text = title
        sheet.findViewById<TextView>(R.id.tv_sheet_body).text = body
        sheet.findViewById<MaterialButton>(R.id.btn_sheet_cancel).setOnClickListener { dialog.dismiss() }
        sheet.findViewById<MaterialButton>(R.id.btn_sheet_confirm).apply {
            text = action
            setOnClickListener {
                dialog.dismiss()
                onConfirm()
            }
        }
        dialog.setContentView(sheet)
        dialog.tintScrim()
        dialog.setOnDismissListener { if (this.sheet === dialog) this.sheet = null }
        this.sheet?.dismiss()
        this.sheet = dialog
        dialog.show()
    }

    /** Closes an open confirming sheet without acting, so it does not outlive its activity (as when the screen turns). */
    fun dismissSheet() {
        sheet?.dismiss()
        sheet = null
    }

    /**
     * Fills an explain card ([card] is an included `view_explain_card`) and wires its two equal buttons, side by side, or one above
     * the other, the allow button first, when a label would not fit its half (checked now and whenever the row's width changes).
     */
    fun bindExplainCard(
        card: View, title: CharSequence, body: CharSequence, allow: CharSequence, buttonsEnabled: Boolean,
        onAllow: () -> Unit, onNotNow: () -> Unit,
    ) {
        val arriving = card.visibility != View.VISIBLE
        card.visibility = View.VISIBLE
        card.findViewById<TextView>(R.id.tv_explain_title).text = title
        card.findViewById<TextView>(R.id.tv_explain_body).text = body
        card.findViewById<MaterialButton>(R.id.btn_explain_allow).apply {
            text = allow
            isEnabled = buttonsEnabled
            setOnClickListener { onAllow() }
        }
        card.findViewById<MaterialButton>(R.id.btn_explain_not_now).apply {
            isEnabled = buttonsEnabled
            setOnClickListener { onNotNow() }
        }
        val row = card.findViewById<LinearLayout>(R.id.row_explain_buttons)
        if (row.getTag(R.id.row_explain_buttons) == null) {
            row.setTag(R.id.row_explain_buttons, true)
            row.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
                if (right - left != oldRight - oldLeft) row.post { stackExplainButtonsIfCramped(row) }
            }
        }
        row.post { stackExplainButtonsIfCramped(row) }
        if (arriving) arrive(card)
    }

    /**
     * The explain card's two buttons stack, the allow button first and each full width, when either whole label is wider than its
     * half of the row (a button's words never wrap and are never cut, rule book 7.1). The gap is always the side-by-side one, so
     * the same width gives the same answer whichever way the row stands. Nothing is decided before the row has a width.
     */
    private fun stackExplainButtonsIfCramped(row: LinearLayout) {
        if (row.width == 0) return
        val notNow = row.findViewById<MaterialButton>(R.id.btn_explain_not_now)
        val allow = row.findViewById<MaterialButton>(R.id.btn_explain_allow)
        val gap = res.getDimensionPixelSize(ConsoleR.dimen.console_space_8)
        val buttons = listOf(notNow, allow)
        // Side by side, the layout gives each button a whole number of pixels, the smaller half when the width is odd.
        val half = (row.width - row.paddingLeft - row.paddingRight - gap) / 2
        val cramped = SegmentFit.mustStack(
            trackInner = (2 * half + gap).toFloat(),
            margins = gap.toFloat(),
            segmentPadding = buttons.maxOf { it.paddingLeft + it.paddingRight }.toFloat(),
            longestWords = buttons.map { ceil(it.paint.measureText(it.text.toString())) },
        )
        val orientation = if (cramped) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (row.orientation == orientation) return
        row.orientation = orientation
        val focused = buttons.firstOrNull { it.isFocused }
        row.removeAllViews()
        for (button in if (cramped) listOf(allow, notNow) else listOf(notNow, allow)) {
            val width = if (cramped) ViewGroup.LayoutParams.MATCH_PARENT else 0
            row.addView(button, LinearLayout.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                weight = if (cramped) 0f else 1f
                if (button === notNow) {
                    if (cramped) topMargin = gap else marginEnd = gap
                }
            })
        }
        focused?.requestFocus()
    }

    /**
     * Shows the notice strip [notice] (an included `view_notice`, rule book 7.11) with its [words] and [kind]. With an [action] it has
     * that one button under the words, pressable when [actionEnabled]; without one, no button. A notice that was hidden arrives.
     * This is the one way to show a notice.
     */
    fun showNotice(
        notice: View, words: CharSequence, kind: NoticeKind, action: CharSequence? = null, actionEnabled: Boolean = true,
        onAction: (() -> Unit)? = null,
    ) {
        val arriving = notice.visibility != View.VISIBLE
        notice.visibility = View.VISIBLE
        notice.setBackgroundResource(kind.background)
        notice.findViewById<TextView>(R.id.tv_notice_text).apply {
            text = words
            TextViewCompat.setCompoundDrawableTintList(this, ContextCompat.getColorStateList(context, kind.light))
        }
        notice.findViewById<MaterialButton>(R.id.btn_notice_action).apply {
            visibility = if (action == null) View.GONE else View.VISIBLE
            text = action
            isEnabled = actionEnabled
            setOnClickListener { onAction?.invoke() }
        }
        if (arriving) arrive(notice)
    }

    /** Hides the notice strip [notice]. */
    fun hideNotice(notice: View) {
        notice.visibility = View.GONE
    }

    /** msgIn: a card or notice arriving rises and fades in; nothing moves when animations are off. */
    fun arrive(view: View) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        AnimatorInflater.loadAnimator(context, R.animator.msg_in).apply { setTarget(view) }.start()
    }

    /**
     * Shows or clears the busy state of [button]: a small spinner before [busyLabel], or its own [label]. A busy button keeps its
     * resting look (rule book 7.1) rather than the switched-off one: it is enabled but cannot be pressed. Call it after setting
     * the button's `isEnabled` for this render; not busy, it only gives the button back its presses and leaves `isEnabled` alone.
     * With [offLook] a busy button takes the switched-off look instead (the well, muted words and a muted spinner), as the confirm
     * row's red verb does while its action runs (`ConfirmRowView`; the hand-off's `busyBtn`).
     */
    fun setBusy(button: MaterialButton, busy: Boolean, label: CharSequence, busyLabel: CharSequence, offLook: Boolean = false) {
        if (busy) {
            button.isEnabled = !offLook
            button.isClickable = false
            if (button.icon !is SpinnerDrawable) {
                val spinner = SpinnerDrawable(button.currentTextColor)
                button.icon = spinner
                val period = res.getInteger(R.integer.spinner_loop_ms)
                addLoop(button) { t ->
                    spinner.angle = LoopFrames.spinnerAngle(t, period)
                    spinner.invalidateSelf()
                }
            }
            button.text = busyLabel
        } else {
            button.isClickable = true
            stopLoop(button)
            button.icon = null
            button.text = label
        }
    }

    /** The busy status light (led keyframe): a soft pulse, 1 s loop, while [working]. */
    fun setLightPulsing(light: View, working: Boolean) {
        if (!working) {
            stopLoop(light)
            return
        }
        if (light in loops) return
        val period = res.getInteger(R.integer.status_light_pulse_ms)
        val low = ResourcesCompat.getFloat(res, R.dimen.status_light_pulse_alpha)
        addLoop(light) { t -> light.alpha = LoopFrames.ledAlpha(t, period, low) }
    }

    /** The three working dots (dotBounce): each swells in turn, 1.4 s loop. Hidden when not [working]. */
    fun setDotsWorking(dots: ViewGroup, working: Boolean) {
        dots.visibility = if (working) View.VISIBLE else View.GONE
        for (i in 0 until dots.childCount) {
            val dot = dots.getChildAt(i)
            if (!working) {
                stopLoop(dot)
                continue
            }
            if (dot in loops) continue
            val delay = i * dotDelay
            addLoop(dot) { t ->
                dot.alpha = LoopFrames.dotBounce(t, dotPeriod, delay, dotRestAlpha, 1f, dotPeakAt, dotRestFrom, dotEase)
                val scale = LoopFrames.dotBounce(t, dotPeriod, delay, dotRestScale, dotPeakScale, dotPeakAt, dotRestFrom, dotEase)
                dot.scaleX = scale
                dot.scaleY = scale
            }
        }
    }

    /**
     * Side-by-side choices (rule book 7.3) stack one above another when a label's longest word does not fit its share of the
     * [track], as with large text on a phone, so no word breaks in the middle. Checked again whenever the track's width changes.
     */
    fun fitSegments(track: LinearLayout) {
        track.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) track.post { stackIfCramped(track) }
        }
    }

    private fun stackIfCramped(track: LinearLayout) {
        val segments = (0 until track.childCount).map { track.getChildAt(it) }.filterIsInstance<TextView>()
        if (segments.isEmpty()) return
        val margins = segments.sumOf { segment ->
            (segment.layoutParams as LinearLayout.LayoutParams).let { it.marginStart + it.marginEnd }
        }
        val cramped = SegmentFit.mustStack(
            trackInner = (track.width - track.paddingLeft - track.paddingRight).toFloat(),
            margins = margins.toFloat(),
            segmentPadding = segments.maxOf { it.paddingLeft + it.paddingRight }.toFloat(),
            longestWords = segments.map { segment -> segment.text.split(' ').maxOf { segment.paint.measureText(it) } },
        )
        val orientation = if (cramped) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        if (track.orientation == orientation) return
        track.orientation = orientation
        for (segment in segments) {
            segment.layoutParams = (segment.layoutParams as LinearLayout.LayoutParams).apply {
                width = if (cramped) ViewGroup.LayoutParams.MATCH_PARENT else 0
                weight = if (cramped) 0f else 1f
            }
        }
    }

    /** Stops the looping movements while the activity is not showing. */
    fun pause() {
        paused = true
        Choreographer.getInstance().removeFrameCallback(ticker)
        briefHost.removeCallbacks(motionCheck)
    }

    /** Resumes the looping movements; they stay still when the system turns animations off. */
    fun resume() {
        paused = false
        startTicker()
    }

    /**
     * Runs [frame] with the time since it was added, on one shared ticker at the sphere's resting rate: the movements are
     * slow, and drawing them at the display's full rate took a CPU core from the model on the test emulator. With animations
     * off the first frame is drawn and nothing moves.
     */
    private fun addLoop(key: Any, frame: (Long) -> Unit) {
        val start = SystemClock.uptimeMillis()
        loops[key] = Loop(start, frame)
        frame(0)
        startTicker()
    }

    /** Runs the ticker; with the system's animations off, every movement goes to its first frame and stays still. */
    private fun startTicker() {
        briefHost.removeCallbacks(motionCheck)
        if (paused || loops.isEmpty()) return
        if (!ValueAnimator.areAnimatorsEnabled()) {
            Choreographer.getInstance().removeFrameCallback(ticker)
            loops.values.toList().forEach { it.frame(0) }
            briefHost.postDelayed(motionCheck, motionCheckMs)
            return
        }
        Choreographer.getInstance().removeFrameCallback(ticker)
        Choreographer.getInstance().postFrameCallback(ticker)
    }

    private fun stopLoop(key: Any) {
        loops.remove(key) ?: return
        if (key is View && key !is MaterialButton) {
            key.alpha = 1f
            key.scaleX = 1f
            key.scaleY = 1f
        }
    }

    /** The busy spinner (.spin): a 14 ring with a 2 stroke and a quarter open, turned by the ticker. */
    private inner class SpinnerDrawable(colour: Int) : Drawable() {
        private val size = res.getDimensionPixelSize(R.dimen.spinner_size)
        private val stroke = res.getDimension(R.dimen.spinner_stroke)
        private val sweep = ResourcesCompat.getFloat(res, R.dimen.spinner_sweep)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = colour
            style = Paint.Style.STROKE
            strokeWidth = stroke
            strokeCap = Paint.Cap.ROUND
        }
        private val oval = RectF()
        var angle = 0f

        override fun draw(canvas: Canvas) {
            val b = bounds
            val half = stroke / 2
            oval.set(b.left + half, b.top + half, b.right - half, b.bottom - half)
            canvas.drawArc(oval, angle, sweep, false, paint)
        }

        override fun getIntrinsicWidth() = size
        override fun getIntrinsicHeight() = size

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}

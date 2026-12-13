package com.aanand.edgeaicore

import android.animation.AnimatorInflater
import android.animation.ValueAnimator
import android.content.Context
import android.content.ContextWrapper
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import com.google.android.material.button.MaterialButton

/**
 * `Widget.Console.ConfirmRow` (rule book 7.8, "Asking first, in place"; edge.mjs `askRow`): the row a bin turns into the question.
 * Its words wrap and are never cut, then two buttons of equal width side by side: the red verb (`Widget.Console.Button.Danger`)
 * and an Outline Keep. Focus lands on Keep; Back keeps; while the action runs Keep takes the off look (7.1) and the red verb
 * is busy and keeps its own red look (7.1, "busy keeps its own look"). Rows of one list share a [ConfirmRowGroup], so only one asks at a time. It is not shown at rest: the screen's own
 * row is. The decisions are in [ConfirmRowPolicy]. Main thread only.
 *
 * Put it where the row was, with `style="@style/Widget.Console.ConfirmRow"`, and call [ask] when the bin is pressed.
 */
class ConfirmRowView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    private val question: TextView
    private val verb: MaterialButton
    private val keepButton: MaterialButton
    private var verbWords: CharSequence = ""
    private var busyWords: CharSequence = ""
    private var onVerb: () -> Unit = {}
    private var onKeep: () -> Unit = {}
    private var ui: ConsoleUi? = null
    private var group: ConfirmRowGroup<ConfirmRowView>? = null

    /** Where the row is now. */
    var state: ConfirmRowState = ConfirmRowState.REST
        private set

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            // Back keeps; while the action runs it changes nothing (the callback stays on to take the press).
            if (ConfirmRowPolicy.look(state).backKeeps) keep()
        }
    }

    init {
        orientation = VERTICAL
        LayoutInflater.from(context).inflate(R.layout.view_confirm_row, this, true)
        question = findViewById(R.id.tv_confirm_question)
        verb = findViewById(R.id.btn_confirm_verb)
        keepButton = findViewById(R.id.btn_confirm_keep)
        verb.setOnClickListener { confirm() }
        keepButton.setOnClickListener { keep() }
        visibility = GONE
    }

    /**
     * Turns the row into the question [words], with the red [verbWords] first and Keep second, and puts focus on Keep.
     * [busyWords] are the verb's while the action runs. [onVerb] runs when the red verb is pressed (the row then stays busy until
     * [finish]); [onKeep] when the row is kept. The [group], when given, keeps the row that was asking.
     */
    fun ask(
        ui: ConsoleUi,
        words: CharSequence,
        verbWords: CharSequence,
        busyWords: CharSequence,
        group: ConfirmRowGroup<ConfirmRowView>? = null,
        onVerb: () -> Unit,
        onKeep: () -> Unit = {},
    ) {
        if (state != ConfirmRowState.REST) return
        this.ui = ui
        this.verbWords = verbWords
        this.busyWords = busyWords
        this.onVerb = onVerb
        this.onKeep = onKeep
        this.group = group
        question.text = words
        state = ConfirmRowPolicy.ask(state)
        group?.ask(this)
        render()
        arrive()
        announceForAccessibility(words)
    }

    /** Keep, Back, or another row asking: the row goes back to resting. A row running its action stays. */
    fun keep() {
        val next = ConfirmRowPolicy.keep(state)
        if (next == state) return
        state = next
        group?.release(this)
        render()
        onKeep()
    }

    /** The action ended, done or failed: the row goes back to resting (the screen decides what shows in its place). */
    fun finish() {
        val next = ConfirmRowPolicy.finish(state)
        if (next == state) return
        state = next
        group?.release(this)
        render()
    }

    private fun confirm() {
        val next = ConfirmRowPolicy.confirm(state)
        if (next == state) return
        state = next
        render()
        onVerb()
    }

    private fun render() {
        val look = ConfirmRowPolicy.look(state)
        visibility = if (look.visible) VISIBLE else GONE
        keepButton.isEnabled = look.keepEnabled
        verb.isEnabled = look.verbEnabled
        val console = ui
        if (console != null) {
            console.setBusy(verb, look.verbBusy, verbWords, busyWords)
            if (!look.verbBusy) verb.isEnabled = look.verbEnabled
        } else {
            verb.text = verbWords
        }
        backCallback.isEnabled = look.visible
        if (look.focusOnKeep) focusKeep()
    }

    /**
     * Focus lands on Keep. When the row is opened from the keyboard the view takes focus (and shows its ring); by touch a button cannot
     * take focus (a later Tab starts at the top of the screen, as in any Android screen). TalkBack is told the question when the row
     * opens ([ask]); it is not forced to a view.
     */
    private fun focusKeep() {
        // After layout: a row opened while its screen is still being built (or shown) has no place to take focus yet.
        keepButton.post { if (state == ConfirmRowState.ASKING) keepButton.requestFocus() }
    }

    private fun arrive() {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        AnimatorInflater.loadAnimator(context, R.animator.msg_in).apply { setTarget(this@ConfirmRowView) }.start()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        activity()?.onBackPressedDispatcher?.addCallback(backCallback)
        backCallback.isEnabled = ConfirmRowPolicy.look(state).visible
    }

    override fun onDetachedFromWindow() {
        backCallback.remove()
        // A row taken off the screen is resting again: no stale question, spinner loop or group entry when it comes back.
        if (state != ConfirmRowState.REST) {
            state = ConfirmRowState.REST
            group?.release(this)
            render()
        }
        super.onDetachedFromWindow()
    }

    private fun activity(): ComponentActivity? {
        var c: Context? = context
        while (c is ContextWrapper) {
            if (c is ComponentActivity) return c
            c = c.baseContext
        }
        return null
    }
}

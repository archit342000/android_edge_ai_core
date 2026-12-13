package com.aanand.edgeaicore

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * `Widget.Console.Dropdown` (rule book 7.2, "pick from a list", and Part 6, drop-downs open as bottom sheets; edge.mjs `pick`): a
 * box 48 tall showing the chosen option (its icon, its words, a short muted word at the end, the down chevron) that opens a bottom
 * sheet (`sheet_pick.xml`) titled with the field's label. Each option has two lines (title, muted detail) and at its end a status
 * light and word; the chosen one has the tint and a tick. The sheet has the handle, rises over the scrim and closes on Back, on
 * the scrim and on choosing. The option model is [DropdownOption] and the decisions are in [DropdownPolicy]. Main thread only.
 *
 * Use it with `style="@style/Widget.Console.Dropdown"`, then call [bind].
 */
class DropdownView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    private val icon: ImageView
    private val title: TextView
    private val short: TextView
    private var label: CharSequence = ""
    private var options: List<DropdownOption> = emptyList()
    private var onChosen: (DropdownOption) -> Unit = {}
    private var sheet: BottomSheetDialog? = null

    /** The id of the chosen option, or null when none is. */
    var chosenId: String? = null
        private set

    init {
        orientation = HORIZONTAL
        LayoutInflater.from(context).inflate(R.layout.view_dropdown, this, true)
        icon = findViewById(R.id.iv_dropdown_icon)
        title = findViewById(R.id.tv_dropdown_title)
        short = findViewById(R.id.tv_dropdown_short)
        setOnClickListener { open() }
        ViewCompat.setAccessibilityDelegate(this, object : androidx.core.view.AccessibilityDelegateCompat() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                // A drop-down list to TalkBack, not a plain button.
                info.className = DROPDOWN_CLASS
            }
        })
    }

    /**
     * Shows [options] with [chosenId] chosen, under the field's [label] (also the sheet's title). [onChosen] is called when the
     * person picks an option; the box then shows it.
     */
    fun bind(label: CharSequence, options: List<DropdownOption>, chosenId: String?, onChosen: (DropdownOption) -> Unit) {
        this.label = label
        this.options = options
        this.onChosen = onChosen
        select(chosenId)
    }

    /** Shows [id] as the chosen option (the screen's own change, such as a state word that moved). Nothing is called back. */
    fun select(id: String?) {
        chosenId = id
        val option = DropdownPolicy.chosen(options, id)
        icon.visibility = if (option != null && option.icon != 0) VISIBLE else GONE
        if (option != null && option.icon != 0) icon.setImageResource(option.icon)
        title.text = option?.title.orEmpty()
        short.text = option?.short.orEmpty()
        short.visibility = if (option?.short.isNullOrEmpty()) GONE else VISIBLE
        contentDescription = DropdownPolicy.boxSpoken(label.toString(), option)
    }

    /** Shows the options' sheet. Pressing the box does this; a screen's test or demo may call it too. */
    fun open() {
        if (sheet != null || options.isEmpty() || !isEnabled) return
        val dialog = BottomSheetDialog(context)
        val content = LayoutInflater.from(dialog.context).inflate(R.layout.sheet_pick, FrameLayout(dialog.context), false)
        content.findViewById<TextView>(R.id.tv_pick_title).apply {
            text = label
            ViewCompat.setAccessibilityHeading(this, true)
        }
        // The list's box rounds the first and last option's corners (clipToOutline has no layout attribute below API 31).
        val list = content.findViewById<ViewGroup>(R.id.list_pick_options).apply { clipToOutline = true }
        var chosenRow: View? = null
        for (option in options) {
            val row = optionRow(dialog, list, option)
            list.addView(row)
            if (DropdownPolicy.isChosen(option, chosenId)) chosenRow = row
        }
        dialog.setContentView(content)
        dialog.tintScrim()
        dialog.behavior.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }
        dialog.setOnDismissListener {
            if (sheet === dialog) {
                sheet = null
                // Keyboard focus goes back to the box it was opened from.
                if (isAttachedToWindow) requestFocus()
            }
        }
        sheet = dialog
        dialog.show()
        // The keyboard starts on the chosen option, or the first (once the sheet is laid out, or the scroll view keeps the focus).
        val start = chosenRow ?: list.getChildAt(0)
        start?.post { start.requestFocus() }
    }

    /** Closes the sheet if it is open, without choosing (as when the screen turns). */
    fun close() {
        sheet?.dismiss()
        sheet = null
    }

    private fun optionRow(dialog: BottomSheetDialog, parent: ViewGroup, option: DropdownOption): View {
        val row = LayoutInflater.from(dialog.context).inflate(R.layout.row_pick_option, parent, false)
        val chosen = DropdownPolicy.isChosen(option, chosenId)
        row.isActivated = chosen
        row.findViewById<TextView>(R.id.tv_pick_title).text = option.title
        row.findViewById<TextView>(R.id.tv_pick_detail).apply {
            text = option.detail.orEmpty()
            visibility = if (option.detail.isNullOrEmpty()) GONE else VISIBLE
        }
        val level = DropdownPolicy.stateLevel(option)
        val wordRes = DropdownPolicy.stateWord(option)
        val word = wordRes?.let { context.getString(it) }
        row.findViewById<ImageView>(R.id.iv_pick_light).apply {
            visibility = if (level == null) GONE else VISIBLE
            setImageLevel(level ?: 0)
        }
        row.findViewById<TextView>(R.id.tv_pick_state).apply {
            text = word.orEmpty()
            visibility = if (word == null) GONE else VISIBLE
        }
        row.findViewById<View>(R.id.iv_pick_tick).visibility = if (chosen) VISIBLE else GONE
        // Each option says its title, detail and state, and that it is the chosen one (rule book 7.14).
        row.contentDescription = DropdownPolicy.spoken(option, word, chosen, context.getString(R.string.pick_option_selected))
        row.setOnClickListener {
            val picked = DropdownPolicy.choose(options, chosenId, option.id)
            dialog.dismiss()
            if (picked != null && picked != chosenId) {
                select(picked)
                onChosen(option)
            }
        }
        return row
    }

    override fun onDetachedFromWindow() {
        close()
        super.onDetachedFromWindow()
    }

    companion object {
        private const val DROPDOWN_CLASS = "android.widget.Spinner"
    }
}

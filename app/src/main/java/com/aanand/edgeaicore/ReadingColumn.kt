package com.aanand.edgeaicore

import android.view.View
import androidx.core.view.updatePadding

/**
 * Keeps one panel's words in a centred column ([FramePolicy.columnInset]): the panel itself fills the width, its side padding grows
 * to leave [measure] px between the words. The padding set in the layout is the least it ever has (the page padding).
 */
class ReadingColumn private constructor(private val view: View, private val measure: () -> Int) {
    private val minInset = maxOf(view.paddingStart, view.paddingEnd)

    /** Sets the side padding for the panel's width now; [attach] also calls it at every layout, so a new width follows. */
    fun update() {
        val inset = FramePolicy.columnInset(view.width, measure(), minInset)
        if (view.paddingStart != inset || view.paddingEnd != inset) view.updatePadding(left = inset, right = inset)
    }

    companion object {
        /** Centres [view]'s content in a column of [measure] px (read again at every layout). */
        fun attach(view: View, measure: () -> Int): ReadingColumn {
            val column = ReadingColumn(view, measure)
            view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> column.update() }
            return column
        }
    }
}

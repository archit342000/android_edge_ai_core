package com.aanand.edgeaicore

/**
 * Whether side-by-side pieces must stack, as one above another. For choices (rule book 7.3), so that no word breaks in the middle:
 * pass each choice's widest word. For a row of equal buttons whose labels never wrap (the explain card), pass each whole label.
 * Plain Kotlin.
 */
object SegmentFit {
    /**
     * True when a segment's longest word is wider than its share of the track: [trackInner] is the track's width inside its
     * padding, [margins] the gaps between segments added up, [segmentPadding] one segment's left and right padding together, and
     * [longestWords] each segment's widest word (or whole label). All in the same unit. The caller decides what to do before
     * the track has a width.
     */
    fun mustStack(trackInner: Float, margins: Float, segmentPadding: Float, longestWords: List<Float>): Boolean {
        if (longestWords.isEmpty()) return false
        val textWidth = (trackInner - margins) / longestWords.size - segmentPadding
        return longestWords.any { it > textWidth }
    }
}

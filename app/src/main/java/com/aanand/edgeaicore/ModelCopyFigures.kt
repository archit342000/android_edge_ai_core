package com.aanand.edgeaicore

import java.util.Locale

/**
 * The sizes a model is shown with: a file's size ("3.6 GB") and how far a copy is ("2.1 of 3.6 GB"). Plain Kotlin. Units are
 * 1000s, as a model's download page shows them (a 484,622,336-byte file is "485 MB"); the Models list and the model page
 * (AEAC-62, AEAC-63) are to use these functions too.
 */
object ModelCopyFigures {
    private const val KB = 1000.0
    private const val MB = KB * 1000
    private const val GB = MB * 1000

    /** [bytes] as one figure with a unit: GB with one decimal once it rounds to 1000 MB, else whole MB (at least 1) from 1000 KB, else whole KB (at least 1). */
    fun size(bytes: Long): String = when {
        Math.round(bytes / MB) >= 1000 -> String.format(Locale.ROOT, "%.1f GB", bytes / GB)
        Math.round(bytes / KB) >= 1000 -> String.format(Locale.ROOT, "%d MB", maxOf(1L, Math.round(bytes / MB)))
        else -> String.format(Locale.ROOT, "%d KB", maxOf(1L, Math.round(bytes / KB)))
    }

    /** "2.1 of 3.6 GB": [copied] and [total] in the unit of the total; just [copied] with its unit when the total is not known. */
    fun progress(copied: Long, total: Long): String {
        if (total <= 0) return size(copied)
        val unit = size(total).substringAfterLast(' ')
        val divisor = when (unit) {
            "GB" -> GB
            "MB" -> MB
            else -> KB
        }
        val decimals = if (unit == "GB") 1 else 0
        val shown = String.format(Locale.ROOT, "%.${decimals}f", minOf(copied, total) / divisor)
        return "$shown of ${size(total)}"
    }
}

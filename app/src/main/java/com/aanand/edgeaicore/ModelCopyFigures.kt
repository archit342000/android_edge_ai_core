package com.aanand.edgeaicore

import java.util.Locale

/** The sizes the model row shows, counted in 1000s as a download page counts them (design ruling, AEAC-62): a file's size ("3.6 GB") and how far a copy is ("2.1 of 3.6 GB"). Plain Kotlin. */
object ModelCopyFigures {
    private const val KB = 1000.0
    private const val MB = KB * 1000
    private const val GB = MB * 1000

    /** [bytes] as one figure with a unit: GB with one decimal from 1 GB, else whole MB (at least 1), else whole KB. */
    fun size(bytes: Long): String = when {
        bytes >= GB - MB / 2 -> String.format(Locale.ROOT, "%.1f GB", bytes / GB)
        bytes >= MB -> String.format(Locale.ROOT, "%d MB", Math.round(bytes / MB))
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

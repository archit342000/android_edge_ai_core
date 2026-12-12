package com.aanand.edgeaicore

import dev.architanand.console.sphere.SphereLines
import dev.architanand.console.sphere.SphereYield
import kotlin.math.max
import kotlin.math.min

/**
 * The boxes a bare thing on the open sphere reports (rule book 3.3, rules 14 to 20), as plain numbers: one per line of words,
 * as wide as its words and as tall as its letters ([words]), or one for a shape ([shape]). Inputs are in pixels relative to
 * the sphere view's top left; the boxes are in the sphere's own dp, as [SphereYield] takes them. Each is cut to the part of
 * the thing that shows ([Clip]), so words scrolled out of their page clear nothing.
 */
object SphereBareBoxes {
    /** The part of a thing that shows, in pixels relative to the sphere. */
    data class Clip(val left: Float, val top: Float, val right: Float, val bottom: Float)

    /**
     * One box per line of words. [lines] are the text's laid-out lines relative to where its text starts, which is at
     * ([originXPx], [originYPx]); [typeSizePx] is the size of the type, so a row taller than its letters is cut down to them
     * ([SphereLines.boxes]). A line with no words, or one wholly outside [clip], gives nothing.
     */
    fun words(
        lines: List<SphereLines.Line>,
        typeSizePx: Float,
        originXPx: Float,
        originYPx: Float,
        clip: Clip,
        density: Float,
    ): List<SphereYield.Box> = SphereLines.boxes(lines, typeSizePx).mapNotNull { line ->
        shape(originXPx + line.left, originYPx + line.top, originXPx + line.right, originYPx + line.bottom, clip, density)
    }

    /** The box of a shape from ([leftPx], [topPx]) to ([rightPx], [bottomPx]), cut to [clip]; null when nothing of it shows. */
    fun shape(leftPx: Float, topPx: Float, rightPx: Float, bottomPx: Float, clip: Clip, density: Float): SphereYield.Box? {
        val left = max(leftPx, clip.left)
        val top = max(topPx, clip.top)
        val right = min(rightPx, clip.right)
        val bottom = min(bottomPx, clip.bottom)
        if (right <= left || bottom <= top) return null
        return SphereYield.Box(left / density, top / density, (right - left) / density, (bottom - top) / density)
    }

    /** True when [a] and [b] hold the same boxes in the same order ([SphereYield.Box] has no `equals` of its own). */
    fun same(a: List<SphereYield.Box>, b: List<SphereYield.Box>): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) {
            val x = a[i]
            val y = b[i]
            if (x.left != y.left || x.top != y.top || x.width != y.width || x.height != y.height) return false
        }
        return true
    }
}

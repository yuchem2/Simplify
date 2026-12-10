package dev.yoom.simplify.core.design

import kotlin.math.max
import kotlin.math.min

/**
 * Where a floating box goes beside or under what it is about, kept inside its bounds (Swift's
 * `EventPopoverLayer.placement` and `InkPanel.place`). Plain numbers in dp, top-left origin.
 */
object PopoverPlacement {
    /** The box's top-left; [arrowOnLeft] when it sits right of the target, [arrowY] from the box's top. */
    data class Beside(val x: Double, val y: Double, val arrowOnLeft: Boolean, val arrowY: Double)

    /**
     * Right of the target ([left]…[right], [top]…[bottom]) when the box fits, otherwise left; level with the
     * target's middle (28 above it, as the Mac), kept [margin] inside the bounds. The arrow stays 18 from the box's ends.
     */
    fun beside(left: Double, top: Double, right: Double, bottom: Double, width: Double, height: Double,
               boundsWidth: Double, boundsHeight: Double, gap: Double, margin: Double): Beside {
        val middle = (top + bottom) / 2
        var x = right + gap
        val fitsRight = x + width <= boundsWidth - margin
        if (!fitsRight) x = max(margin, left - gap - width)
        val y = min(max(margin, middle - 28), max(margin, boundsHeight - height - margin))
        val arrowY = min(max(middle - y, 18.0), height - 18)
        return Beside(x, y, fitsRight, arrowY)
    }

    /**
     * Under an anchor ([left], [top]…[bottom]), its top on the anchor's bottom edge less [overlap] so the two
     * hairlines are one; above the anchor when there is no room under it, and kept inside the bounds.
     */
    fun below(left: Double, top: Double, bottom: Double, width: Double, height: Double,
              boundsWidth: Double, boundsHeight: Double, overlap: Double): Pair<Double, Double> {
        val x = max(0.0, min(left, boundsWidth - width))
        val under = bottom - overlap
        val y = when {
            under + height <= boundsHeight -> under
            top + overlap - height >= 0 -> top + overlap - height
            else -> max(0.0, boundsHeight - height)
        }
        return x to y
    }
}

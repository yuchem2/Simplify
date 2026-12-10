package dev.yoom.simplify.core.design

import kotlin.math.max
import kotlin.math.min

/**
 * How the wide screen shares its width between the calendar and the day panel (Swift's `PanelLayout`). The
 * panel is folded away, beside the full calendar (normal), or wide beside a small month; the spine between
 * them can be dragged, and dragging past the calendar's narrowest folds it into the small month, the way a
 * Finder sidebar folds. Widths in dp.
 */
object PanelLayout {
    /** The narrowest normal panel. */
    const val NORMAL_MIN = 300.0
    /** The normal panel's own width until it is dragged: about a third of the window, up to this. */
    const val NORMAL_DEFAULT_MAX = 460.0
    /** The small month's column beside a wide panel; it starts at the narrowest. */
    val miniRange = 248.0..360.0
    /** How far past the midpoint the spine has to go before the calendar folds or unfolds, so it never flickers at the edge. */
    const val HYSTERESIS = 24.0

    /** The window and the calendar's narrowest (seven of the smallest day cells and the sheet's padding). */
    data class Space(val window: Double, val calendarMin: Double, val spine: Double) {
        /** The widest normal panel: the calendar keeps its narrowest. Never below the narrowest panel. */
        val normalMax: Double get() = max(NORMAL_MIN, window - spine - calendarMin)

        /** A normal panel's width as first shown, or after a double tap on the spine. */
        val normalDefault: Double get() = minOf(max(window * 0.32, NORMAL_MIN), NORMAL_DEFAULT_MAX, normalMax)
    }

    /** Where the spine is after a drag, from its place in the window (the calendar's width). */
    sealed interface Place {
        /** The panel beside the full calendar, this wide. */
        data class Normal(val panel: Double) : Place
        /** The panel wide beside the small month, whose column is this wide. */
        data class Wide(val mini: Double) : Place
    }

    /** The normal panel's width: the one dragged to (null until then), kept inside what the window allows. */
    fun normalWidth(chosen: Double?, space: Space): Double = min(max(chosen ?: space.normalDefault, NORMAL_MIN), space.normalMax)

    /** The small month's column, kept inside its range. */
    fun miniWidth(chosen: Double?): Double = (chosen ?: miniRange.start).coerceIn(miniRange)

    /** The spine dragged to [x] (the calendar side's width) while the panel was wide or not. */
    fun drag(x: Double, isWide: Boolean, space: Space): Place {
        val middle = (space.calendarMin + miniRange.endInclusive) / 2
        val wide = if (isWide) x < middle + HYSTERESIS else x < middle - HYSTERESIS
        return if (wide) Place.Wide(miniWidth(x)) else Place.Normal(normalWidth(space.window - space.spine - x, space))
    }
}

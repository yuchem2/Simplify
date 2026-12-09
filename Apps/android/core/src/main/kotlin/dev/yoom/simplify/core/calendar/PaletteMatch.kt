package dev.yoom.simplify.core.calendar

import dev.yoom.simplify.core.design.Palette
import kotlin.math.abs

/**
 * The palette colour closest in hue to a provider's calendar colour (`#4986e7`, or CalDAV's `#4986e7ff`).
 * Near-grey colours become [GREY]; unreadable input falls back to [BLUE].
 */
fun Palette.Companion.nearest(hex: String?): Palette {
    val rgb = hex?.trim('#')?.take(6)?.toLongOrNull(16) ?: return Palette.BLUE
    val r = ((rgb shr 16) and 0xff) / 255.0
    val g = ((rgb shr 8) and 0xff) / 255.0
    val b = (rgb and 0xff) / 255.0
    val maxV = maxOf(r, g, b)
    val delta = maxV - minOf(r, g, b)
    if (maxV == 0.0 || delta / maxV < 0.18) return Palette.GREY
    var hue = when (maxV) {
        r -> (g - b) / delta
        g -> (b - r) / delta + 2
        else -> (r - g) / delta + 4
    }
    hue = (hue * 60 + 360) % 360
    return Palette.entries.filter { it.hueCenter != null }.minBy { distance(hue, it.hueCenter!!) }
}

private fun distance(a: Double, b: Double): Double = abs(a - b).let { minOf(it, 360 - it) }

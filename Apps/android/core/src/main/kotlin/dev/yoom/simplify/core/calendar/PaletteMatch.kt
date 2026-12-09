package dev.yoom.simplify.core.calendar

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.abs

/** The nine colours people put on their own content; raw values match Swift's `Palette`. Inks and tints are the app's. */
@Serializable
enum class Palette(val label: String, private val hueCenter: Double?) {
    // Hue centers are tuned so Google's named calendar colours land where a person would expect
    // (Tangerine → orange, Sage and Basil → green, Grape → purple).
    @SerialName("red") RED("빨강", 5.0),
    @SerialName("orange") ORANGE("주황", 22.0),
    @SerialName("yellow") YELLOW("노랑", 48.0),
    @SerialName("green") GREEN("초록", 135.0),
    @SerialName("teal") TEAL("청록", 180.0),
    @SerialName("blue") BLUE("파랑", 215.0),
    @SerialName("purple") PURPLE("보라", 255.0),
    @SerialName("pink") PINK("분홍", 330.0),
    @SerialName("grey") GREY("회색", null);

    val raw: String get() = name.lowercase()

    companion object {
        /**
         * The palette colour closest in hue to a provider's calendar colour (`#4986e7`, or CalDAV's `#4986e7ff`).
         * Near-grey colours become [GREY]; unreadable input falls back to [BLUE].
         */
        fun nearest(hex: String?): Palette {
            val rgb = hex?.trim('#')?.take(6)?.toLongOrNull(16) ?: return BLUE
            val r = ((rgb shr 16) and 0xff) / 255.0
            val g = ((rgb shr 8) and 0xff) / 255.0
            val b = (rgb and 0xff) / 255.0
            val maxV = maxOf(r, g, b)
            val delta = maxV - minOf(r, g, b)
            if (maxV == 0.0 || delta / maxV < 0.18) return GREY
            var hue = when (maxV) {
                r -> (g - b) / delta
                g -> (b - r) / delta + 2
                else -> (r - g) / delta + 4
            }
            hue = (hue * 60 + 360) % 360
            return entries.filter { it.hueCenter != null }.minBy { distance(hue, it.hueCenter!!) }
        }

        private fun distance(a: Double, b: Double): Double = abs(a - b).let { minOf(it, 360 - it) }
    }
}

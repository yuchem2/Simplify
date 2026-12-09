package dev.yoom.simplify.core.design

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The nine colours people put on their own content; raw values match Swift's `Palette`. Inks and tints are the app's. */
@Serializable
enum class Palette(val label: String, internal val hueCenter: Double?) {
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
        fun of(raw: String): Palette? = entries.firstOrNull { it.raw == raw }
    }
}

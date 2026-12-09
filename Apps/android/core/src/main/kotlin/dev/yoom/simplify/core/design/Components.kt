package dev.yoom.simplify.core.design

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// The pure parts of Swift's `Components.swift`; the drawing is the Android UI's.

/** The shapes a calendar's marks take when patterns are on, picked or following its colour. Raw values match Swift. */
@Serializable
enum class MarkShape(val raw: String, val label: String) {
    @SerialName("square") SQUARE("square", "네모"),
    @SerialName("triangle") TRIANGLE("triangle", "세모"),
    @SerialName("diamond") DIAMOND("diamond", "마름모"),
    @SerialName("cross") CROSS("cross", "십자"),
    @SerialName("hollowSquare") HOLLOW_SQUARE("hollowSquare", "속 빈 네모"),
    @SerialName("verticalBar") VERTICAL_BAR("verticalBar", "세로 막대"),
    @SerialName("horizontalBar") HORIZONTAL_BAR("horizontalBar", "가로 막대"),
    @SerialName("halfSquare") HALF_SQUARE("halfSquare", "반 채운 네모"),
    @SerialName("x") X("x", "엑스"),
}

/** The shape a calendar in this colour takes unless one is picked for it. */
val Palette.markShape: MarkShape
    get() = when (this) {
        Palette.RED -> MarkShape.SQUARE
        Palette.ORANGE -> MarkShape.TRIANGLE
        Palette.YELLOW -> MarkShape.DIAMOND
        Palette.GREEN -> MarkShape.CROSS
        Palette.TEAL -> MarkShape.HOLLOW_SQUARE
        Palette.BLUE -> MarkShape.VERTICAL_BAR
        Palette.PURPLE -> MarkShape.HORIZONTAL_BAR
        Palette.PINK -> MarkShape.HALF_SQUARE
        Palette.GREY -> MarkShape.X
    }

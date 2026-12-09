package dev.yoom.simplify.core.design

/** The nine colours people put on their own content (Swift's `Palette`, from Tokens.generated.swift). Stored by [raw] name. */
enum class Palette(val raw: String) {
    RED("red"), ORANGE("orange"), YELLOW("yellow"), GREEN("green"), TEAL("teal"),
    BLUE("blue"), PURPLE("purple"), PINK("pink"), GREY("grey");

    companion object {
        fun of(raw: String): Palette? = entries.firstOrNull { it.raw == raw }
    }
}

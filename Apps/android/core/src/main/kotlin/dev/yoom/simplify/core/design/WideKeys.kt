package dev.yoom.simplify.core.design

/**
 * A hardware keyboard on the wide screen (Swift's `MainCommands` and `calendarKeys`, docs/MOBILE_SCREENS.md §8):
 * which command a key press is. ⌘ is Ctrl here (Meta counts too). What the command does, and whether it is on
 * (a popover or settings open), is the screen's to decide.
 */
object WideKeys {
    enum class Key { COMMA, N, ONE, TWO, THREE, BACKSLASH, T, LEFT, RIGHT, UP, DOWN, TAB, ENTER, DELETE, SPACE, ESCAPE }

    enum class Command {
        SETTINGS, NEW_EVENT, VIEW_WEEK, VIEW_MONTH, VIEW_YEAR, TOGGLE_PANEL, TOGGLE_PANEL_WIDTH, TODAY, PREVIOUS_PAGE, NEXT_PAGE,
        DAY_BACK, DAY_FORWARD, WEEK_BACK, WEEK_FORWARD, NEXT_EVENT, PREVIOUS_EVENT, OPEN, DELETE, SPACE, ESCAPE,
    }

    /**
     * [command]: Ctrl or Meta held. [typing]: a text field or the memo has the keys, so only the menu commands
     * and Esc count, and not ⌘← ⌘→ (they move the caret, as the Mac's 이동 menu waits while a memo is written).
     */
    fun command(key: Key, command: Boolean, shift: Boolean, alt: Boolean, typing: Boolean): Command? {
        if (alt) return null
        if (command) return when (key) {
            Key.COMMA -> Command.SETTINGS.takeIf { !shift }
            Key.N -> Command.NEW_EVENT.takeIf { !shift }
            // ⌘1–3 in the order of the top bar's switch: 주 · 월 · 년.
            Key.ONE -> Command.VIEW_WEEK.takeIf { !shift }
            Key.TWO -> Command.VIEW_MONTH.takeIf { !shift }
            Key.THREE -> Command.VIEW_YEAR.takeIf { !shift }
            Key.BACKSLASH -> if (shift) Command.TOGGLE_PANEL_WIDTH else Command.TOGGLE_PANEL
            Key.T -> Command.TODAY.takeIf { !shift }
            Key.LEFT -> Command.PREVIOUS_PAGE.takeIf { !shift && !typing }
            Key.RIGHT -> Command.NEXT_PAGE.takeIf { !shift && !typing }
            else -> null
        }
        if (key == Key.ESCAPE) return Command.ESCAPE.takeIf { !shift }
        if (typing) return null
        if (key == Key.TAB) return if (shift) Command.PREVIOUS_EVENT else Command.NEXT_EVENT
        if (shift) return null
        return when (key) {
            Key.LEFT -> Command.DAY_BACK
            Key.RIGHT -> Command.DAY_FORWARD
            Key.UP -> Command.WEEK_BACK
            Key.DOWN -> Command.WEEK_FORWARD
            Key.ENTER -> Command.OPEN
            Key.DELETE -> Command.DELETE
            Key.SPACE -> Command.SPACE
            else -> null
        }
    }
}

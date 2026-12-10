package dev.yoom.simplify.core

import dev.yoom.simplify.core.design.WideKeys
import dev.yoom.simplify.core.design.WideKeys.Command
import dev.yoom.simplify.core.design.WideKeys.Key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WideKeysTest {
    private fun cmd(key: Key, command: Boolean = false, shift: Boolean = false, alt: Boolean = false, typing: Boolean = false) =
        WideKeys.command(key, command, shift, alt, typing)

    @Test fun theMenuShortcutsAreCtrlKeys() {
        assertEquals(Command.SETTINGS, cmd(Key.COMMA, command = true))
        assertEquals(Command.NEW_EVENT, cmd(Key.N, command = true))
        assertEquals(Command.VIEW_WEEK, cmd(Key.ONE, command = true))
        assertEquals(Command.VIEW_MONTH, cmd(Key.TWO, command = true))
        assertEquals(Command.VIEW_YEAR, cmd(Key.THREE, command = true))
        assertEquals(Command.TOGGLE_PANEL, cmd(Key.BACKSLASH, command = true))
        assertEquals(Command.TOGGLE_PANEL_WIDTH, cmd(Key.BACKSLASH, command = true, shift = true))
        assertEquals(Command.TODAY, cmd(Key.T, command = true))
        assertEquals(Command.PREVIOUS_PAGE, cmd(Key.LEFT, command = true))
        assertEquals(Command.NEXT_PAGE, cmd(Key.RIGHT, command = true))
        assertNull(cmd(Key.N))
        assertNull(cmd(Key.N, command = true, alt = true))
    }

    @Test fun typingKeepsTheCaretKeysAndThePlainKeys() {
        assertEquals(Command.NEW_EVENT, cmd(Key.N, command = true, typing = true))
        assertNull(cmd(Key.LEFT, command = true, typing = true))
        assertNull(cmd(Key.LEFT, typing = true))
        assertNull(cmd(Key.TAB, typing = true))
        assertNull(cmd(Key.DELETE, typing = true))
        assertNull(cmd(Key.SPACE, typing = true))
        assertEquals(Command.ESCAPE, cmd(Key.ESCAPE, typing = true))
    }

    @Test fun theCalendarKeys() {
        assertEquals(Command.DAY_BACK, cmd(Key.LEFT))
        assertEquals(Command.DAY_FORWARD, cmd(Key.RIGHT))
        assertEquals(Command.WEEK_BACK, cmd(Key.UP))
        assertEquals(Command.WEEK_FORWARD, cmd(Key.DOWN))
        assertEquals(Command.NEXT_EVENT, cmd(Key.TAB))
        assertEquals(Command.PREVIOUS_EVENT, cmd(Key.TAB, shift = true))
        assertEquals(Command.OPEN, cmd(Key.ENTER))
        assertEquals(Command.DELETE, cmd(Key.DELETE))
        assertEquals(Command.SPACE, cmd(Key.SPACE))
        // Only plain arrows move the day.
        assertNull(cmd(Key.LEFT, shift = true))
        assertNull(cmd(Key.LEFT, alt = true))
    }
}

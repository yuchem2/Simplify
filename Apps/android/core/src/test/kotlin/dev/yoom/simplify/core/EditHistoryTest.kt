package dev.yoom.simplify.core

import dev.yoom.simplify.core.mobile.EditHistory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EditHistoryTest {
    @Test fun typingWithinThePauseIsOneStep() {
        val h = EditHistory<String>()
        h.record("", typing = true, now = 0)
        h.record("a", typing = true, now = 300)
        h.record("ab", typing = true, now = 600)
        assertEquals("", h.undo("abc"))
        assertFalse(h.canUndo)
        assertEquals("abc", h.redo(""))
        assertFalse(h.canRedo)
    }

    @Test fun aPauseOrASpaceStartsANewStep() {
        val h = EditHistory<String>()
        h.record("", typing = true, now = 0)
        h.record("a", typing = true, now = 2000)
        h.record("ab", typing = true, now = 2100, endsWord = true)
        h.record("ab ", typing = true, now = 2200)
        assertEquals("ab ", h.undo("ab c"))
        assertEquals("a", h.undo("ab "))
        assertEquals("", h.undo("a"))
        assertNull(h.undo(""))
    }

    @Test fun otherChangesAreStepsOfTheirOwnAndCutTyping() {
        val h = EditHistory<String>()
        h.record("", typing = true, now = 0)
        h.record("a", now = 100)
        h.record("A", typing = true, now = 200)
        assertEquals("A", h.undo("Ab"))
        assertEquals("a", h.undo("A"))
        assertEquals("", h.undo("a"))
    }

    @Test fun aNewChangeDropsTheRedosAndUndoCutsTyping() {
        val h = EditHistory<String>()
        h.record("", typing = true, now = 0)
        assertEquals("", h.undo("a"))
        h.record("", typing = true, now = 100)
        assertFalse(h.canRedo)
        assertTrue(h.canUndo)
        h.clear()
        assertFalse(h.canUndo)
    }

    @Test fun keepsAtMostTheLimit() {
        val h = EditHistory<Int>(limit = 2)
        (0 until 5).forEach { h.record(it) }
        assertEquals(4, h.undo(5))
        assertEquals(3, h.undo(4))
        assertNull(h.undo(3))
    }
}

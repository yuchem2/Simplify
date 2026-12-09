package dev.yoom.simplify.core

import dev.yoom.simplify.core.store.Memos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Port of PeriodMemosTests.swift, its naming case. Skipped: makingRenamingAndLeavingMemos,
 * savingByIdLeavesTheOtherMemosAlone, todoLinesNameTheMemoOnlyBesideOthers,
 * versionThreeFileOpensAsVersionFour, RealStoreUpgradeTests (SwiftData store);
 * notesNamesCarryTheMemosName (NotesHTML, Apple Notes only).
 */
class PeriodMemosTest {
    @Test fun namesFollowTheNewMemoRule() {
        assertEquals(emptyList(), Memos.names(emptyList()))
        assertEquals(listOf("새 메모"), Memos.names(listOf("")))
        assertEquals(listOf("새 메모(1)", "새 메모"), Memos.names(listOf("", "새 메모")))
        assertEquals(listOf("회의록", "새 메모", "새 메모(1)"), Memos.names(listOf("회의록", "", "새 메모(1)")))
        assertEquals(listOf("회의록", "회의록(1)"), Memos.names(listOf("회의록", "회의록")))
        assertEquals("새 메모(2)", Memos.freeName("새 메모", setOf("새 메모", "새 메모(1)", "새 메모(3)")))
        assertTrue(Memos.isDefaultName("새 메모") && Memos.isDefaultName("새 메모(12)"))
        assertTrue(!Memos.isDefaultName("새 메모 정리") && !Memos.isDefaultName("새 메모()") && !Memos.isDefaultName("새 메모(a)"))
    }
}

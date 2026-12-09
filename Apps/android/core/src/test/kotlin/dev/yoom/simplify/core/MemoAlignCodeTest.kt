package dev.yoom.simplify.core

import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAlign
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Port of MemoAlignCodeTests.swift. Skipped: syncKeepsAlignmentAndInlineCodeWhenJoining
 * (SyncMerge, the sync agent's), notesGetTextAlignAndFixedWidthLetters and
 * listLinesStayLeftAndCarryNoInsetToNotes (NotesHTML, Apple Notes only).
 */
class MemoAlignCodeTest {
    private fun t(s: String, a: MemoAttrs = MemoAttrs.NONE) = AttributedText(s, a)
    private fun json(text: AttributedText) = MemoText.encode(text)!!.toString(Charsets.UTF_8)

    @Test fun alignmentIsSavedAndReadBackWithoutANewVersion() {
        val text = t("가운데", MemoAttrs(align = MemoAlign.CENTER)) + t("\n") + t("오른쪽", MemoAttrs(align = MemoAlign.RIGHT))
        val saved = json(text)
        assertTrue(saved.contains(""""al":"center"""") && saved.contains(""""al":"right""""))
        assertTrue(saved.contains(""""v":1"""))
        assertEquals(text, MemoText.decodeIfReadable(MemoText.encode(text)))
    }

    @Test fun inlineCodeIsSavedAndReadBackWithoutANewVersion() {
        val text = t("설치는 ") + t("install.sh", MemoAttrs(inlineCode = true)) + t(" 로 해요")
        val saved = json(text)
        assertTrue(saved.contains(""""kc":true""") && saved.contains(""""v":1"""))
        assertEquals(text, MemoText.decodeIfReadable(MemoText.encode(text)))
    }

    @Test fun inlineCodeHasNoHighlighterAndGivesWayToACodeBlock() {
        assertTrue(!json(t("x", MemoAttrs(inlineCode = true, highlight = Palette.YELLOW))).contains("\"h\""))
        val saved = json(t("x", MemoAttrs(inlineCode = true, code = true)))
        assertTrue(saved.contains(""""k":true""") && !saved.contains("\"kc\""))
    }

    @Test fun anOlderBuildSkipsTheNewKeys() {
        val text = assertNotNull(MemoText.decodeIfReadable("""{"v":1,"runs":[{"t":"제목","al":"center","b":true},{"t":"코드","kc":true}]}""".toByteArray()))
        assertEquals("제목코드", text.string)
        assertEquals("줄", MemoText.decodeIfReadable("""{"v":1,"runs":[{"t":"줄","al":3,"kc":"yes"}]}""".toByteArray())?.string)
        val unknown = assertNotNull(MemoText.decodeIfReadable("""{"v":1,"runs":[{"t":"줄","al":"justified"}]}""".toByteArray()))
        assertTrue(unknown.runs.all { it.attributes.align == null })
    }
}

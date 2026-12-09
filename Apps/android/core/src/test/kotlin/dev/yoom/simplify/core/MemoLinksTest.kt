package dev.yoom.simplify.core

import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoAttrs
import dev.yoom.simplify.core.store.MemoLinks
import dev.yoom.simplify.core.store.MemoTablePaste
import dev.yoom.simplify.core.store.MemoTablePaste.Cell
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.store.TextRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Port of MemoLinksTests.swift. Skipped: theNotesCopyAndHTMLCarryAnchors (NotesHTML, Apple Notes only). */
class MemoLinksTest {
    private fun linked(letters: String, address: String) = AttributedText(letters, MemoAttrs(link = address))

    @Test fun onlyWebAndMailAddressesAreTaken() {
        assertEquals("https://figma.com/file/simplify-ds", MemoLinks.address("https://figma.com/file/simplify-ds"))
        assertEquals("http://example.com/a?b=c#d", MemoLinks.address("  http://example.com/a?b=c#d \n"))
        assertEquals("mailto:yoom@example.com", MemoLinks.address("mailto:yoom@example.com"))
        assertEquals("https://www.apple.com/kr", MemoLinks.address("www.apple.com/kr"))
        for (bad in listOf("javascript:alert(1)", "file:///etc/passwd", "figma.com/file", "https://a.com https://b.com", "다음 분기 계획", "https://", "mailto:")) {
            assertNull(MemoLinks.address(bad), bad)
        }
        assertEquals("HTTPS://Example.com", MemoLinks.stored("HTTPS://Example.com"))
        assertNull(MemoLinks.stored("www.apple.com"))
    }

    @Test fun aTypedAddressLeavesTheSentencesPunctuationOut() {
        assertEquals("https://developer.apple.com/documentation", MemoLinks.typedAddress("https://developer.apple.com/documentation")?.address)
        assertEquals(MemoLinks.Typed("https://apple.com", 17), MemoLinks.typedAddress("https://apple.com)."))
        assertEquals("https://en.wikipedia.org/wiki/Swift_(language)", MemoLinks.typedAddress("https://en.wikipedia.org/wiki/Swift_(language)")?.address)
        assertEquals("https://www.naver.com", MemoLinks.typedAddress("www.naver.com,")?.address)
        assertNull(MemoLinks.typedAddress("www."))
        assertNull(MemoLinks.typedAddress("https://"))
        assertNull(MemoLinks.typedAddress("apple.com"))
        assertNull(MemoLinks.typedAddress("ftp://files.example.com"))
    }

    @Test fun aLinkIsStoredWithoutRaisingTheVersion() {
        val text = AttributedText("발표 자료는 ") + linked("디자인 시스템 문서", "https://figma.com/file/simplify-ds") + AttributedText("에 있어요.")
        val data = MemoText.encode(text)!!
        val json = data.toString(Charsets.UTF_8)
        assertTrue(json.contains(""""v":1"""))
        assertTrue(json.contains(""""ln":"https:\/\/figma.com\/file\/simplify-ds""""))
        val back = MemoText.decode(data)
        assertEquals(text, back)
        val run = back.runs.first { it.attributes.link != null }
        assertEquals("디자인 시스템 문서", back.substring(run.range))
        val bold = text.copy()
        bold.update(TextRange(7, 10)) { it.copy(bold = true) }
        assertEquals(bold, MemoText.decode(MemoText.encode(bold)))
    }

    @Test fun anAddressNoLinkMayHoldIsDropped() {
        val text = MemoText.decode("""{"v":1,"runs":[{"t":"눌러","ln":"javascript:alert(1)"},{"t":" 파일","ln":"file:///etc"},{"t":" 웹","ln":"https://a.com"},{"t":" 이상","ln":42}]}""".toByteArray())
        assertEquals("눌러 파일 웹 이상", text.string)
        assertEquals(listOf("https://a.com"), text.runs.mapNotNull { it.attributes.link })
        assertTrue(!MemoText.encode(linked("x", "javascript:alert(1)"))!!.toString(Charsets.UTF_8).contains("ln"))
    }

    @Test fun aLinkStaysOffLineBreaksAndTableTabs() {
        val text = MemoText.decode("""{"v":1,"runs":[{"t":"한 줄\n둘\t셋","ln":"https://a.com"}]}""".toByteArray())
        assertEquals(listOf("한 줄", "둘", "셋"), text.runs.filter { it.attributes.link != null }.map { text.substring(it.range) })
    }

    @Test fun aPastedTableKeepsItsCellsLinks() {
        val cell = Cell("Figma 시안 · 패널", links = listOf(Cell.Link("Figma 시안", "https://figma.com/x"), Cell.Link("패널", "javascript:void(0)")))
        val text = MemoTablePaste.table(listOf(listOf(Cell("자료"), cell)), "t1")
        assertEquals(listOf("Figma 시안"), text.runs.filter { it.attributes.link != null }.map { text.substring(it.range) })
        assertTrue(text.runs.all { it.attributes.table == "t1" })
        val back = MemoTablePaste.unclip(MemoTablePaste.clip(text)!!) { "t2" }
        assertEquals(listOf("https://figma.com/x"), back?.runs?.mapNotNull { it.attributes.link })
    }

    /** URL(string:) refuses a port that is not a number. */
    @Test fun aPortMustBeANumber() {
        assertNull(MemoLinks.stored("https://a.com:abc/x"))
        assertEquals("https://a.com:8080/x", MemoLinks.stored("https://a.com:8080/x"))
    }
}

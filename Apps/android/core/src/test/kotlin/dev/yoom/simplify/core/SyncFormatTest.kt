package dev.yoom.simplify.core

import dev.yoom.simplify.core.calendar.CalendarStyle
import dev.yoom.simplify.core.calendar.NewEventCalendar
import dev.yoom.simplify.core.calendar.swiftDate
import dev.yoom.simplify.core.design.MarkShape
import dev.yoom.simplify.core.design.Palette
import dev.yoom.simplify.core.store.AttributedText
import dev.yoom.simplify.core.store.MemoText
import dev.yoom.simplify.core.sync.SettingValue
import dev.yoom.simplify.core.sync.SyncDeletion
import dev.yoom.simplify.core.sync.SyncFile
import dev.yoom.simplify.core.sync.SyncKind
import dev.yoom.simplify.core.sync.SyncLink
import dev.yoom.simplify.core.sync.SyncMerge
import dev.yoom.simplify.core.sync.SyncNote
import dev.yoom.simplify.core.sync.SyncPart
import dev.yoom.simplify.core.sync.SyncSetting
import dev.yoom.simplify.core.sync.SyncSnapshot
import dev.yoom.simplify.core.sync.SyncTodo
import dev.yoom.simplify.core.sync.SyncedSettings
import dev.yoom.simplify.core.widget.SharedSettings
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Port of SyncFormatTests.swift: the sync files (docs/SYNC_FORMAT.md) held to the bytes in
 * `Fixtures/sync-format3/`, which Mac and iPhone write. A failure here means Android would write files
 * the other devices read differently.
 */
class SyncFormatTest {
    companion object {
        val todoID: UUID = UUID.fromString("3F2504E0-4F89-11D3-9A0C-0305E82C3301")
        const val ATTACHMENT_ID = "6F9619FF-8B86-D011-B42D-00C04FC964FF"

        /** Every formatting key `MemoText` writes, each on its own run. */
        val memoBody = """
            {"runs":[
            {"b":true,"c":"red","h":"yellow","t":"견적서"},{"t":" 보내기\n"},
            {"p":"heading","t":"제목"},{"t":"\n"},
            {"i":true,"t":"기울임","u":true,"x":true},{"t":" "},{"kc":true,"t":"code"},{"t":"\n"},
            {"al":"center","t":"가운데"},{"t":"\n"},
            {"k":true,"t":"let x = 1"},{"t":"\n"},
            {"m":true,"t":"E=mc"},{"m":true,"s":"raised","t":"2"},{"t":"\n"},
            {"t":"A\tB","tl":"T1"},{"t":"\n"},
            {"fa":"$ATTACHMENT_ID/견적서.pdf","t":"PLACEHOLDER"},{"t":"\n"},
            {"t":"□ ","tb":true,"td":"TODO","tx":true},{"t":"전화하기","td":"TODO","tx":true},{"t":"\n"},
            {"ln":"https://example.com","t":"링크"}
            ],"v":2}
        """.trimIndent().replace("\n", "").replace("PLACEHOLDER", "￼").replace("TODO", todoID.toString().uppercase())

        val date = swiftDate(800_000_000.0)

        val file: SyncFile
            get() {
                val noteID = UUID.fromString("E621E1F8-C36C-495A-93FC-0C247A3E6E5F")
                val body = MemoText.encode(MemoText.decode(memoBody.toByteArray()))!!
                val weekBody = MemoText.encode(AttributedText("주간"))!!
                val snapshot = SyncSnapshot(
                    notes = listOf(
                        SyncNote(noteID, "day", "2026-11-03", body, date.plusSeconds(60), listOf(SyncMerge.digest(body)), "회의", date, 1.5),
                        // A week memo never dragged: no `order`. A time with a fraction, as edits have.
                        SyncNote(UUID.fromString("0B9E5C2A-1D6F-4E1A-8C3B-2A7D9F0E4B11"), "week", "2026-W45", weekBody,
                            swiftDate(800_000_000.123456), listOf(SyncMerge.digest(weekBody)), createdAt = date),
                    ),
                    todos = listOf(
                        SyncTodo(todoID, "전화하기", true, "day", "2026-11-03", 1.0, "blue", noteID, date, date.plusSeconds(30)),
                        // Places between and before others: tiny and negative numbers. No colour, no memo.
                        SyncTodo(UUID.fromString("5E6F7A8B-9C0D-4E1F-8A2B-3C4D5E6F7A8B"), "장보기", false, "week", "2026-W45", 0.00009,
                            null, null, date, date),
                    ),
                    links = listOf(
                        SyncLink(UUID.fromString("9A1B2C3D-4E5F-4A6B-8C7D-0E1F2A3B4C5D"), todoID, "month", "2026-11", -1.5, date, date),
                    ),
                    deletions = listOf(
                        SyncDeletion(SyncKind.NOTE, "B1C2D3E4-F5A6-4B7C-8D9E-0F1A2B3C4D5E", date),
                        SyncDeletion(SyncKind.NOTE, "month|2026-10", date),
                        SyncDeletion(SyncKind.TODO, "C1D2E3F4-A5B6-4C7D-8E9F-0A1B2C3D4E5F", date),
                        SyncDeletion(SyncKind.LINK, "D1E2F3A4-B5C6-4D7E-8F9A-0B1C2D3E4F5A", date),
                    ),
                    settings = mapOf(
                        SharedSettings.SHOWS_PATTERNS to SyncSetting(SettingValue.Bool(true), date),
                        SharedSettings.FIRST_WEEKDAY to SyncSetting(SettingValue.Int(2), date),
                        NewEventCalendar.PREFERRED_KEY to SyncSetting(SettingValue.Str("google:104857600123456789012|primary"), date),
                        SharedSettings.SHOWS_CELL_TIMES to SyncSetting(null, SyncedSettings.NEVER_CHOSEN),
                        SharedSettings.SHOWS_COMPLETED_REMINDERS to SyncSetting(SettingValue.Bool(false), SyncedSettings.CHOSEN_LONG_AGO),
                        "calendarStyles|icloud:/123456789/principal/|https://p01-caldav.icloud.com/123456789/calendars/home/" to
                            SyncSetting(SettingValue.Style(CalendarStyle(Palette.TEAL, "#3366CC", MarkShape.DIAMOND)), date),
                    ),
                )
                return SyncFile("A1B2C3D4-0000-4000-8000-000000000001", snapshot)
            }

        fun fixture(path: String): ByteArray =
            SyncFormatTest::class.java.getResourceAsStream("/$path")?.use { it.readBytes() } ?: fail("no fixture $path")
    }

    @Test fun memoBodyKeepsEveryKey() {
        val body = MemoText.encode(MemoText.decode(memoBody.toByteArray()))!!
        assertTrue(MemoText.encode(MemoText.decode(body))!!.contentEquals(body))
        val json = body.toString(Charsets.UTF_8)
        for (key in listOf("al", "b", "c", "fa", "h", "i", "k", "kc", "ln", "m", "p", "s", "tb", "td", "tl", "tx", "u", "x")) {
            assertTrue(json.contains("\"$key\":"), "$key lost")
        }
    }

    @Test fun writesEachPart() {
        for (part in SyncPart.entries) {
            val written = SyncFile(file.device, part.slice(file.data)).encoded()
            assertEquals(fixture("sync-format3/${part.fileName}").toString(Charsets.UTF_8), written.toString(Charsets.UTF_8), "$part")
        }
    }

    @Test fun readsThePartsBackWhole() {
        val parts = SyncPart.entries.map { part ->
            val contents = SyncFile.decode(fixture("sync-format3/${part.fileName}"))
            val read = (contents as? SyncFile.Contents.File)?.file ?: fail("$part unreadable: $contents")
            assertTrue(read.format == 3 && read.device == file.device)
            read.data
        }
        assertEquals(file.data.sorted, SyncSnapshot.joining(parts).sorted)
    }

    @Test fun readsFormatTwo() {
        val read = (SyncFile.decode(fixture("sync-format2.json")) as? SyncFile.Contents.File)?.file ?: fail("format 2 unreadable")
        assertTrue(read.format == 2 && read.device == file.device)
        assertEquals(file.data.sorted, read.data)
    }

    // Kotlin only.

    /** Every fixture, the format 2 one included, reads and writes back to the very same bytes. */
    @Test fun everyFixtureRoundTripsByteForByte() {
        for (path in listOf("sync-format3/notes.json", "sync-format3/todos.json", "sync-format3/settings.json",
            "sync-format3/settings-keys.json", "sync-format2.json")) {
            val bytes = fixture(path)
            val read = (SyncFile.decode(bytes) as? SyncFile.Contents.File)?.file ?: fail("$path unreadable")
            assertEquals(bytes.toString(Charsets.UTF_8), read.encoded().toString(Charsets.UTF_8), path)
        }
    }

    /** The calendar-key settings fixture reads as the values the format document lists. */
    @Test fun settingsByCalendarKeyRead() {
        val read = (SyncFile.decode(fixture("sync-format3/settings-keys.json")) as SyncFile.Contents.File).file.data.settings
        assertEquals(SyncSetting(SettingValue.Style(CalendarStyle(Palette.TEAL, "#3366CC", MarkShape.DIAMOND)), date),
            read["calendarStyles|apple:icloud:집"])
        assertEquals(SyncSetting(null, date), read["calendarStyles|apple:reminders:장보기"])
        assertEquals(SettingValue.Str("google:me@example.com:업무"), read[NewEventCalendar.PREFERRED_KEY]?.value)
    }

    /** Numbers and keys exactly as Swift's `JSONEncoder` (`.sortedKeys`) wrote them on macOS 27 for the same values. */
    @Test fun numbersAndKeysAsSwiftWritesThem() {
        val values = listOf(0.0, -0.0, 1.0, 1.5, -1.0, 9e-05, 0.0001, 0.00011, 0.0001220703125, 0.000122, 0.00013, 1e15, 9e15,
            9007199254740992.0, 9007199254740994.0, 1e16, 2e16, 123456789012345.6, 800000000.123456, 1e-7, 1.5e-7, 1e100, 5e-324,
            1.7976931348623157e308, 0.1, 100.0, 1e21, 12345678901234567890.0, 0.0000999, Math.nextDown(0.0001), -0.0000999,
            -9007199254740992.0, -9007199254740994.0, 1e17)
        val swift = "0,-0,1,1.5,-1,9e-05,0.0001,0.00011,0.0001220703125,0.000122,0.00013,1000000000000000,9000000000000000," +
            "9007199254740992,9.007199254740994e+15,1e+16,2e+16,123456789012345.6,800000000.123456,1e-07,1.5e-07,1e+100,5e-324," +
            "1.7976931348623157e+308,0.1,100,1e+21,1.2345678901234567e+19,9.99e-05,9.999999999999999e-05,-9.99e-05," +
            "-9007199254740992,-9.007199254740994e+15,1e+17"
        val snapshot = SyncSnapshot(todos = values.mapIndexed { index, order ->
            SyncTodo(UUID(0, index.toLong()), "", false, "day", "", order, null, null, date, date)
        })
        val written = SyncFile("A", snapshot).encoded().toString(Charsets.UTF_8)
        val orders = Regex("\"order\":([^,]+),").findAll(written).map { it.groupValues[1] }.toList()
        assertEquals(swift, orders.joinToString(","))
        // Keys in code point order (an emoji after U+FF61, where UTF-16 order would put it first), and Swift's escapes.
        val settings = listOf("b", "B", "_x", "a10", "a9", "é", "Z", "😀", "｡")
            .associateWith { SyncSetting(null, date) }
        val keys = Regex("\"([^\"]+)\":\\{\"changedAt\"").findAll(SyncFile("A", SyncSnapshot(settings = settings)).encoded().toString(Charsets.UTF_8))
            .map { it.groupValues[1] }.toList()
        assertEquals(listOf("B", "Z", "_x", "a10", "a9", "b", "é", "｡", "😀"), keys)
        val escaped = SyncFile("A/b\"\\\n\t\u0001\u001f\u007f é😀\b\u000C\r", SyncSnapshot()).encoded().toString(Charsets.UTF_8)
        assertTrue(escaped.contains("\"device\":\"A\\/b\\\"\\\\\\n\\t\\u0001\\u001f\u007f é😀\\b\\f\\r\""), escaped)
    }

    /** What Swift could not read, Android does not read either. */
    @Test fun damagedFilesAreUnreadable() {
        val good = SyncFile("A", SyncSnapshot(deletions = listOf(SyncDeletion(SyncKind.TODO, "k", date)))).encoded().toString(Charsets.UTF_8)
        for (bad in listOf(
            good.replace("\"todo\"", "\"widget\""), // a kind this version does not know
            good.replace("\"device\":\"A\",", ""), // a key missing
            """{"data":{"notes":[{"body":"eyJ","id":"E621E1F8-C36C-495A-93FC-0C247A3E6E5F","periodKey":"k","scope":"day","updatedAt":1}]},"device":"A","format":3}""",
            """{"data":{"todos":[{"createdAt":1,"id":"1-1-1-1-1","isDone":true,"order":1,"periodKey":"k","scope":"day","title":"","updatedAt":1}]},"device":"A","format":3}""",
            """{"data":{"settings":{"x":{"changedAt":1,"value":{"bool":{"_0":1}}}}},"device":"A","format":3}""",
            """{"format":"3"}""",
        )) {
            assertEquals(SyncFile.Contents.Unreadable, SyncFile.decode(bad.toByteArray()), bad)
        }
        assertEquals(SyncFile.Contents.Unreadable, SyncFile.decode(byteArrayOf(0x7B, 0xC3.toByte(), 0x28, 0x7D)))
    }
}

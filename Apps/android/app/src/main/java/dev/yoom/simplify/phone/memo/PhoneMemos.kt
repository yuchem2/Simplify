package dev.yoom.simplify.phone.memo

import dev.yoom.simplify.phone.PhoneApp

// shortcut: A3-1 placeholder; the memo agent fills it in.
/** 메모: 열린 메모, 탭, 편집, 서식, 첨부 (Swift `PhoneMemos`). */
class PhoneMemos(private val app: PhoneApp) {
    fun resumed() {}

    fun paused() {}
}

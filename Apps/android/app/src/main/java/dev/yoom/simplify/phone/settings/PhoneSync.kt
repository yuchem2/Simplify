package dev.yoom.simplify.phone.settings

import dev.yoom.simplify.phone.PhoneApp

// shortcut: A3-1 placeholder; the settings agent fills it in.
/** 메모·할 일 동기화: Google Drive, 앞에 있을 때 5분마다 (Swift `PhoneSync`). */
class PhoneSync(private val app: PhoneApp) {
    fun resumed() {}

    fun paused() {}

    /** Something here changed memos, ToDos or a synced setting: push after a short wait. */
    fun localChanged() {}
}

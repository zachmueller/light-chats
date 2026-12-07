package com.lightphone.chats

/**
 * "The app was left" marker for the chat list's every-open Favorites reset
 * (2026-12-07). The SDK reports a pause only to the screen on top, and its
 * build rules block the activity lifecycle (LocalLifecycleOwner), so each
 * screen's onAppPause calls [markLeft] and the chat list consumes it on its
 * next show.
 */
object AppReopen {

    @Volatile
    private var left = false

    /** Called from screens' onAppPause: the tool left the foreground. */
    fun markLeft() {
        left = true
    }

    /** True once after the app was left (and reopened); clears the mark. */
    fun consume(): Boolean {
        val was = left
        left = false
        return was
    }
}

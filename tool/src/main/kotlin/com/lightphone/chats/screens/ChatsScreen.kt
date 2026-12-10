package com.lightphone.chats.screens

import com.lightphone.chats.AppReopen
import com.lightphone.chats.MessagesOnScreen
import com.thelightphone.sdk.LightScreen
import com.thelightphone.sdk.LightViewModel
import com.thelightphone.sdk.SealedLightActivity
import com.thelightphone.sdk.SimpleLightScreen

/*
 * Every Messages screen derives from one of these, so the hooks below can't be missed by a new
 * screen. The SDK reports show/pause only to the screen on top, and its build rules block the
 * activity lifecycle (LocalLifecycleOwner), so each screen carries them:
 * - willShow (also on every activity resume): Messages is on screen, clear the alert asterisk.
 * - onAppPause: Messages was left. Marks it for the chat list's every-open Favorites reset
 *   ([AppReopen]) and moves the alert watermark ([MessagesOnScreen.left]).
 */

/** A Messages screen with a view model. */
abstract class ChatsScreen<R, VM : LightViewModel<R>>(sealedActivity: SealedLightActivity) :
    LightScreen<R, VM>(sealedActivity) {
    override fun willShow() {
        super.willShow()
        MessagesOnScreen.shown(lightContext)
    }

    override fun onAppPause() {
        super.onAppPause()
        AppReopen.markLeft()
        MessagesOnScreen.left(lightContext)
    }
}

/** [ChatsScreen] without a view model. */
abstract class SimpleChatsScreen<R>(sealedActivity: SealedLightActivity) : SimpleLightScreen<R>(sealedActivity) {
    override fun willShow() {
        super.willShow()
        MessagesOnScreen.shown(lightContext)
    }

    override fun onAppPause() {
        super.onAppPause()
        AppReopen.markLeft()
        MessagesOnScreen.left(lightContext)
    }
}

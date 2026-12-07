package com.lightphone.chats

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.thelightphone.sdk.SealedLightContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Favorites (2026-12-07): a phone-local set of room ids the chat list's
 * default "Favorites" view filters to. Deliberately separate from Pin (the
 * synced m.favourite tag): favorites never leave the device, don't reorder
 * anything (the view keeps latest-message order), and can be a long list.
 *
 * Persisted in the SDK's DataStore, one string set per Matrix account
 * (`chats.favorites.<userId>`), so an account switch never shows another
 * account's favorites and signing back in to the same account restores them.
 */
object Favorites {

    private val _ids = MutableStateFlow<Set<String>?>(null)

    /** The active account's favorite room ids; null until [load] has read them. */
    val ids: StateFlow<Set<String>?> = _ids.asStateFlow()

    private var userId: String? = null
    private val lock = Mutex()

    private fun key(userId: String) = stringSetPreferencesKey("chats.favorites.$userId")

    /** Loads [userId]'s favorites (no-op when already loaded for that account). */
    suspend fun load(lightContext: SealedLightContext, userId: String) = lock.withLock {
        if (this.userId == userId && _ids.value != null) return@withLock
        this.userId = userId
        _ids.value = runCatching { lightContext.dataStore.data.first()[key(userId)] }
            .getOrNull()
            .orEmpty()
    }

    /** Adds or removes [roomId]; ignored before [load] (no account to key it under). */
    suspend fun toggle(lightContext: SealedLightContext, roomId: String) = lock.withLock {
        val user = userId ?: return@withLock
        val current = _ids.value ?: return@withLock
        val next = if (roomId in current) current - roomId else current + roomId
        _ids.value = next
        runCatching { lightContext.dataStore.edit { it[key(user)] = next } }
            .onFailure { android.util.Log.w("ChatsFavorites", "persist failed: ${it.message}") }
    }
}

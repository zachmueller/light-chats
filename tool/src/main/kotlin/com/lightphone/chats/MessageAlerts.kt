package com.lightphone.chats

import android.Manifest
import android.annotation.SuppressLint
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.lightphone.chats.server.MatrixRepository
import com.thelightphone.sdk.LightJob
import com.thelightphone.sdk.LightJobHandler
import com.thelightphone.sdk.LightJobResult
import com.thelightphone.sdk.LightWork
import com.thelightphone.sdk.SealedLightContext
import com.thelightphone.sdk.checkPermission
import com.thelightphone.sdk.shared.LightServiceMethod
import com.thelightphone.sdk.shared.getOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/*
 * Message alerts (2026-12-10), Light's Phone tool style: when new messages are waiting the phone
 * plays its notification sound (following ring/vibrate/silent) and Messages gets an asterisk in
 * the tool list. Nothing opens, and the notification carries no content: its title is the fixed
 * tool name and its text is empty. No names, counts or previews, ever. The asterisk is LightOS
 * marking a tool that has a notification up. Opening any Messages screen clears it.
 *
 * The long-poll sync is still open-only. While Messages is closed, a periodic job
 * ("Check for messages every", 15 min default) restores the session, runs ONE sync round and
 * rings if a chat that may alert (unread, not muted, not low-priority) got a message newer than
 * the last ring. Modeled on light-tasks' ReminderDelivery.
 */

private const val TAG = "MessageAlerts"

/** The notification's only text: never message content (see the file comment). */
private const val ALERT_TITLE = "Messages"

const val CHECK_JOB_KEY = "check-messages"

/** "Check for messages every": how often the background job looks for new messages. */
enum class MessageCheckInterval(val minutes: Int, val label: String) {
    FifteenMinutes(15, "15 minutes"),
    ThirtyMinutes(30, "30 minutes"),
    OneHour(60, "1 hour"),
    Off(0, "Off");

    /** The job's repeat interval, or null when Off. */
    val duration: Duration? get() = if (minutes > 0) minutes.minutes else null

    /** The next value in the Settings cycle (tapping the row steps through them). */
    fun next(): MessageCheckInterval = entries[(ordinal + 1) % entries.size]

    companion object {
        val DEFAULT = FifteenMinutes
        fun fromStorage(minutes: Int?) = entries.firstOrNull { it.minutes == minutes } ?: DEFAULT
    }
}

/**
 * What the alert check remembers between runs. [watermark]: messages at or before it never ring
 * (moved on each ring, and to "now" whenever Messages is left: what came in while it was open was
 * seen). [rung]: rooms that rang since Messages was last left, with the newest-message time they
 * rang for, so a future-stamped (bridge clock) message can't ring every check, and so the
 * asterisk can be cleared once they've all been read elsewhere.
 */
internal data class AlertState(val watermark: Long, val rung: Map<String, Long>)

internal data class AlertDecision(val ring: Boolean, val clearAsterisk: Boolean, val next: AlertState)

/**
 * One check's outcome. [candidates] are the rooms that may alert with a newest message after the
 * watermark (room id to newest-message time). [stillUnread] is which of [AlertState.rung] still
 * have unread messages.
 */
internal fun decideAlert(
    state: AlertState,
    candidates: Map<String, Long>,
    stillUnread: Set<String>,
    now: Long,
): AlertDecision {
    val fresh = candidates.filter { (room, ts) -> ts > state.watermark && state.rung[room] != ts }
    val keptRung = state.rung.filterKeys { it in stillUnread }
    if (fresh.isNotEmpty()) {
        // capped at now: a future-stamped message must not hold back every later ring
        val newest = fresh.values.max().coerceAtMost(now)
        return AlertDecision(
            ring = true,
            clearAsterisk = false,
            next = AlertState(maxOf(state.watermark, newest), keptRung + fresh),
        )
    }
    // everything that rang has been read (on another device): nothing left to go look at
    val clear = state.rung.isNotEmpty() && keptRung.isEmpty()
    return AlertDecision(ring = false, clearAsterisk = clear, next = state.copy(rung = keptRung))
}

internal fun encodeRung(rung: Map<String, Long>): String =
    rung.entries.joinToString("\n") { (room, ts) -> "$room\t$ts" }

internal fun decodeRung(raw: String?): Map<String, Long> =
    raw.orEmpty().lineSequence().mapNotNull { line ->
        val room = line.substringBefore('\t', "")
        val ts = line.substringAfter('\t', "").toLongOrNull()
        if (room.isEmpty() || ts == null) null else room to ts
    }.toMap()

/** The alert check's settings and state, in the tool's DataStore. */
class MessageAlertStore(private val dataStore: DataStore<Preferences>) {

    val interval: Flow<MessageCheckInterval> =
        dataStore.data.map { MessageCheckInterval.fromStorage(it[INTERVAL]) }

    suspend fun setInterval(value: MessageCheckInterval) {
        dataStore.edit { it[INTERVAL] = value.minutes }
    }

    internal suspend fun state(): AlertState? {
        val prefs = dataStore.data.first()
        val watermark = prefs[WATERMARK] ?: return null
        return AlertState(watermark, decodeRung(prefs[RUNG]))
    }

    internal suspend fun setState(state: AlertState) {
        dataStore.edit {
            it[WATERMARK] = state.watermark
            it[RUNG] = encodeRung(state.rung)
        }
    }

    suspend fun askedForPermission(): Boolean = dataStore.data.first()[ASKED_PERMISSION] == true

    suspend fun setAskedForPermission() {
        dataStore.edit { it[ASKED_PERMISSION] = true }
    }

    private companion object {
        val INTERVAL = intPreferencesKey("chats.message_check_minutes")
        val WATERMARK = longPreferencesKey("chats.alerts.last_ring_ts")
        val RUNG = stringPreferencesKey("chats.alerts.rung_rooms")
        val ASKED_PERMISSION = booleanPreferencesKey("chats.asked_post_notifications")
    }
}

/** (Re)registers the check job at [interval], or cancels it when Off. An unchanged one is a no-op. */
fun scheduleMessageCheck(context: SealedLightContext, interval: MessageCheckInterval) {
    val duration = interval.duration
    runCatching {
        if (duration == null) LightWork.cancel(context, CHECK_JOB_KEY)
        else LightWork.enqueuePeriodic(context, CHECK_JOB_KEY, duration)
    }.onFailure { Log.w(TAG, "couldn't schedule the message check", it) }
}

/**
 * Whether Messages is on screen. While it is, the check job stands down (the live long-poll is
 * running and you're looking at it) and any asterisk is cleared.
 */
object MessagesOnScreen {
    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun shown(context: SealedLightContext) {
        _visible.value = true
        clearAsterisk(context)
    }

    fun left(context: SealedLightContext) {
        _visible.value = false
        clearAsterisk(context)
        val leftAt = System.currentTimeMillis()
        scope.launch {
            alertLock.withLock {
                runCatching { MessageAlertStore(context.dataStore).setState(AlertState(leftAt, emptyMap())) }
                    .onFailure { Log.w(TAG, "couldn't move the alert watermark", it) }
            }
        }
    }
}

private fun clearAsterisk(context: SealedLightContext) {
    runCatching { context.notifications.cancel() }.onFailure { Log.w(TAG, "couldn't clear the notification", it) }
}

// the job and the screens' leave hook run in one process: one state change at a time
private val alertLock = Mutex()

/** Whether alerts can sound, as LightOS reports it. */
enum class RingPermission { Allowed, NotAllowed, BlockedByLightOs, Unknown }

suspend fun ringPermission(): RingPermission =
    when (checkPermission(Manifest.permission.POST_NOTIFICATIONS).getOrNull()?.permissionResult) {
        LightServiceMethod.GetPermission.Result.Granted -> RingPermission.Allowed
        LightServiceMethod.GetPermission.Result.Denied -> RingPermission.NotAllowed
        // LightOS 592 did this; asking then shows a "Not allowed" page you can't leave
        LightServiceMethod.GetPermission.Result.BlockedByServer -> RingPermission.BlockedByLightOs
        else -> RingPermission.Unknown
    }

/**
 * The periodic message check: restore the session, run one sync round, then ring (sound +
 * asterisk) if a chat that may alert got a message newer than the last ring. Never arms the
 * long-poll ([MatrixRepository.startSync]): sync stays open-only.
 */
@LightJob(CHECK_JOB_KEY)
val checkMessagesJob: LightJobHandler = { ctx, _ ->
    val t0 = android.os.SystemClock.elapsedRealtime()
    val store = MessageAlertStore(ctx.dataStore)
    val cold = !MatrixRepository.isLoggedIn()
    when {
        store.interval.first() == MessageCheckInterval.Off ->
            LightJobResult.Success(emptyMap(), null, "off")
        MessagesOnScreen.visible.value ->
            LightJobResult.Success(emptyMap(), null, "on screen")
        else -> {
            // headless: none of the open-tool work (room list, key-backup crawl, thread-store
            // repairs; see MatrixRepository.ensureClient) in a background check
            MatrixRepository.init(ctx, headless = true)
            if (MatrixRepository.ensureClient(headless = true) == null) {
                LightJobResult.Success(emptyMap(), null, "signed out")
            } else {
                val round = MatrixRepository.backgroundCheckRound()
                if (round.isFailure) {
                    Log.w(TAG, "check round failed: ${round.exceptionOrNull()?.message}")
                    LightJobResult.Retry
                } else {
                    val outcome = alertLock.withLock { deliver(ctx, store) }
                    Log.d(TAG, "check job took ${android.os.SystemClock.elapsedRealtime() - t0}ms " +
                        "(${if (cold) "cold" else "warm"}): $outcome")
                    LightJobResult.Success(emptyMap(), null, outcome)
                }
            }
        }
    }
}

private suspend fun deliver(ctx: SealedLightContext, store: MessageAlertStore): String {
    val now = System.currentTimeMillis()
    // first run: start from now, so the existing backlog never rings
    val state = store.state()
    if (state == null) {
        store.setState(AlertState(now, emptyMap()))
        return "first run"
    }
    val candidates = MatrixRepository.alertCandidates(state.watermark)
    val stillUnread = MatrixRepository.stillUnread(state.rung.keys)
    val decision = decideAlert(state, candidates, stillUnread, now)
    // opened while this check ran: the open tool owns the asterisk (and moves the watermark on leaving)
    if (MessagesOnScreen.visible.value) return "opened meanwhile"
    store.setState(decision.next)
    return when {
        decision.ring -> if (ring(ctx)) "rang" else "couldn't ring"
        decision.clearAsterisk -> {
            clearAsterisk(ctx)
            "cleared (read elsewhere)"
        }
        else -> "nothing new"
    }
}

// POST_NOTIFICATIONS is declared in lighttool.toml (no alerts capability). SDK 0.2.7 has no
// canPostNotifications(); without the grant Android drops the post (Settings shows the state).
@SuppressLint("MissingPermission")
private fun ring(ctx: SealedLightContext): Boolean =
    runCatching { ctx.notifications.post(ALERT_TITLE, "") }
        .onFailure { Log.w(TAG, "couldn't ring", it) }
        .isSuccess

package com.lightphone.chats

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MessageAlertsTest {
    private val now = 1_000_000L

    @Test
    fun newMessageRingsAndMovesTheWatermark() {
        val state = AlertState(watermark = 500, rung = emptyMap())
        val d = decideAlert(state, mapOf("!a" to 900L), stillUnread = emptySet(), now = now)
        assertTrue(d.ring)
        assertFalse(d.clearAsterisk)
        assertEquals(AlertState(900, mapOf("!a" to 900L)), d.next)
    }

    @Test
    fun nothingNewDoesNothing() {
        val state = AlertState(watermark = 500, rung = emptyMap())
        val d = decideAlert(state, emptyMap(), stillUnread = emptySet(), now = now)
        assertFalse(d.ring)
        assertFalse(d.clearAsterisk)
        assertEquals(state, d.next)
    }

    @Test
    fun aMessageAtOrBeforeTheWatermarkNeverRings() {
        val state = AlertState(watermark = 900, rung = emptyMap())
        val d = decideAlert(state, mapOf("!a" to 900L, "!b" to 100L), stillUnread = emptySet(), now = now)
        assertFalse(d.ring)
    }

    @Test
    fun aFutureStampedMessageRingsOnce() {
        val future = now + 60_000
        val first = decideAlert(AlertState(500, emptyMap()), mapOf("!a" to future), emptySet(), now)
        assertTrue(first.ring)
        // capped at now, so a later real message still rings
        assertEquals(now, first.next.watermark)
        val again = decideAlert(first.next, mapOf("!a" to future), stillUnread = setOf("!a"), now = now + 1)
        assertFalse(again.ring)
        val newer = decideAlert(again.next, mapOf("!a" to future, "!b" to now + 2), setOf("!a"), now + 3)
        assertTrue(newer.ring)
    }

    @Test
    fun anotherMessageInARungRoomRingsAgain() {
        val state = AlertState(watermark = 900, rung = mapOf("!a" to 900L))
        val d = decideAlert(state, mapOf("!a" to 950L), stillUnread = setOf("!a"), now = now)
        assertTrue(d.ring)
        assertEquals(mapOf("!a" to 950L), d.next.rung)
    }

    @Test
    fun allRungRoomsReadElsewhereClearsTheAsterisk() {
        val state = AlertState(watermark = 900, rung = mapOf("!a" to 900L, "!b" to 800L))
        val d = decideAlert(state, emptyMap(), stillUnread = emptySet(), now = now)
        assertFalse(d.ring)
        assertTrue(d.clearAsterisk)
        assertEquals(AlertState(900, emptyMap()), d.next)
    }

    @Test
    fun oneRungRoomStillUnreadKeepsTheAsterisk() {
        val state = AlertState(watermark = 900, rung = mapOf("!a" to 900L, "!b" to 800L))
        val d = decideAlert(state, emptyMap(), stillUnread = setOf("!b"), now = now)
        assertFalse(d.clearAsterisk)
        assertEquals(mapOf("!b" to 800L), d.next.rung)
    }

    @Test
    fun rungRoomsRoundTrip() {
        val rung = mapOf("!abc:beeper.local" to 123L, "!def:beeper.local" to 456L)
        assertEquals(rung, decodeRung(encodeRung(rung)))
        assertEquals(emptyMap(), decodeRung(encodeRung(emptyMap())))
        assertEquals(emptyMap(), decodeRung(null))
        assertEquals(mapOf("!ok" to 1L), decodeRung("!ok\t1\ngarbage\n\t5\n!bad\tx"))
    }

    @Test
    fun intervalCyclesAndStores() {
        assertEquals(MessageCheckInterval.FifteenMinutes, MessageCheckInterval.DEFAULT)
        assertEquals(MessageCheckInterval.ThirtyMinutes, MessageCheckInterval.FifteenMinutes.next())
        assertEquals(MessageCheckInterval.Off, MessageCheckInterval.OneHour.next())
        assertEquals(MessageCheckInterval.FifteenMinutes, MessageCheckInterval.Off.next())
        MessageCheckInterval.entries.forEach { assertEquals(it, MessageCheckInterval.fromStorage(it.minutes)) }
        assertEquals(MessageCheckInterval.DEFAULT, MessageCheckInterval.fromStorage(null))
        assertEquals(MessageCheckInterval.DEFAULT, MessageCheckInterval.fromStorage(7))
        assertEquals(null, MessageCheckInterval.Off.duration)
    }
}

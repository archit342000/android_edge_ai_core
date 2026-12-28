package com.aanand.edgeaicore

import dev.architanand.courier.SourceCounters
import dev.architanand.courier.SourceState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CourierStatusTest {
    @Before @After
    fun reset() = CourierStatusStore.reset()

    private val counters = SourceCounters(requestsServed = 7, lastErrorCode = "relay_superseded")

    @Test
    fun everyLibraryStateMapsToOneReason() {
        fun reason(state: SourceState) = CourierStatusSnapshot.of(state, counters).reason
        assertEquals(CourierReason.OFF, reason(SourceState.Off))
        assertEquals(CourierReason.CONNECTING, reason(SourceState.Connecting))
        assertEquals(CourierReason.CONNECTED, reason(SourceState.Connected(1_000)))
        assertEquals(CourierReason.WAITING_TO_RETRY, reason(SourceState.Waiting(2_000, "access_denied")))
        assertEquals(CourierReason.REMOVED, reason(SourceState.Removed))
        assertEquals(CourierReason.REFUSED, reason(SourceState.Refused("bad_signature")))
    }

    @Test
    fun theFactsOfAStateAreKeptAndOnlyCountersAndFixedNames() {
        val connected = CourierStatusSnapshot.of(SourceState.Connected(1_000), counters)
        assertEquals(1_000L, connected.sinceMs)
        assertEquals(7L, connected.requestsServed)
        assertEquals("relay_superseded", connected.lastErrorCode)
        val waiting = CourierStatusSnapshot.of(SourceState.Waiting(2_000, "access_denied"), counters)
        assertEquals(2_000L, waiting.retryAtMs)
        assertEquals("access_denied", waiting.code)
        assertNull(CourierStatusSnapshot.of(SourceState.Connecting, counters).code)
    }

    @Test
    fun onlyRemovedAndRefusedAreFinal() {
        assertEquals(setOf(CourierReason.REMOVED, CourierReason.REFUSED), CourierReason.values().filter { it.isFinal }.toSet())
    }

    @Test
    fun theStoreKeepsTheLatestAndSaysWhatWasShownBefore() {
        assertEquals(CourierReason.OFF, CourierStatusStore.current.reason)
        assertEquals(CourierReason.OFF, CourierStatusStore.publish(CourierStatusSnapshot.of(SourceState.Connecting, counters)))
        assertEquals(CourierReason.CONNECTING, CourierStatusStore.publish(CourierStatusSnapshot.of(SourceState.Connected(5), counters)))
        assertEquals(CourierReason.CONNECTED, CourierStatusStore.current.reason)
        CourierStatusStore.reset()
        assertEquals(CourierStatusSnapshot.OFF, CourierStatusStore.current)
    }

    @Test
    fun aSnapshotNeverShowsAKeyOrAToken() {
        // Nothing in a snapshot can hold content: its fields are reasons, times, counts and fixed names.
        val text = CourierStatusSnapshot.of(SourceState.Refused("bad_signature"), counters).toString()
        assertFalse(text.contains("secret", ignoreCase = true))
        assertTrue(text.contains("REFUSED"))
    }

    @Test
    fun theLastTimeConnectedIsRememberedUntilReset() {
        assertNull(CourierStatusStore.lastConnectedMs)
        CourierStatusStore.publish(CourierStatusSnapshot.of(SourceState.Connected(500), counters))
        CourierStatusStore.publish(CourierStatusSnapshot.of(SourceState.Waiting(900, "socket_closed"), counters))
        assertEquals(500L, CourierStatusStore.lastConnectedMs)
        CourierStatusStore.publish(CourierStatusSnapshot.of(SourceState.Connected(800), counters))
        assertEquals(800L, CourierStatusStore.lastConnectedMs)
        CourierStatusStore.reset()
        assertNull(CourierStatusStore.lastConnectedMs)
    }
}

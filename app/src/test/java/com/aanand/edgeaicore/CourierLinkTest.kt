package com.aanand.edgeaicore

import dev.architanand.courier.SourceCounters
import dev.architanand.courier.SourceListener
import dev.architanand.courier.SourceState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CourierLinkTest {
    private class FakeHandle : CourierSourceHandle {
        var stopped = 0
        var network = 0
        override fun stop() { stopped++ }
        override fun onNetworkAvailable() { network++ }
    }

    private class FakeFactory : CourierSourceFactory {
        var keys = true
        var failWith: Exception? = null
        val handles = mutableListOf<FakeHandle>()
        val listeners = mutableListOf<SourceListener>()
        override fun hasKeys() = keys
        override fun start(listener: SourceListener): CourierSourceHandle {
            failWith?.let { throw it }
            listeners += listener
            return FakeHandle().also { handles += it }
        }
    }

    private class FakeNetwork : NetworkWatcher {
        var watching = 0
        var unwatched = 0
        var callback: (() -> Unit)? = null
        override fun watch(onAvailable: () -> Unit) { watching++; callback = onAvailable }
        override fun unwatch() { unwatched++; callback = null }
    }

    /** The persisted hold; shared by every link made in a test, as the prefs are across a restart of the process. */
    private class FakeHold : CourierHoldStore {
        var held: CourierStatusSnapshot? = null
        override fun get() = held
        override fun save(held: CourierStatusSnapshot) { this.held = held }
    }

    private var setting = true
    private val hold = FakeHold()
    private val factory = FakeFactory()
    private val network = FakeNetwork()
    private val seen = mutableListOf<Pair<CourierReason, CourierReason>>()
    private var link = newLink()

    private val retries = mutableListOf<Long>()
    private val cancelledRetries = mutableListOf<Int>()
    private var now = 1_000_000L

    private fun newLink() = CourierLink(
        { setting }, factory, network, hold, switchOff = { setting = false },
        scheduleRetry = { delay -> retries += delay; val id = retries.size - 1; { cancelledRetries += id } }, clock = { now },
    ) { before, after -> seen += before to after.reason }

    @Before @After
    fun reset() = CourierStatusStore.reset()

    private fun report(index: Int, state: SourceState, requests: Long = 0) =
        factory.listeners[index].onChange(state, SourceCounters(requestsServed = requests))

    @Test
    fun doesNotStartWithTheSettingOffAndSaysOff() {
        setting = false
        link.apply(listenerUp = true, modelReady = true)
        assertTrue(factory.handles.isEmpty())
        assertEquals(CourierReason.OFF, CourierStatusStore.current.reason)
    }

    @Test
    fun doesNotStartWithoutKeysEvenWhenOn() {
        factory.keys = false
        link.apply(listenerUp = true, modelReady = true)
        assertTrue(factory.handles.isEmpty())
        assertEquals(CourierReason.OFF, CourierStatusStore.current.reason)
    }

    @Test
    fun waitsForTheServerUntilTheListenerIsUpAndAModelIsReady() {
        link.apply(listenerUp = false, modelReady = false)
        assertEquals(CourierReason.WAITING_FOR_SERVER, CourierStatusStore.current.reason)
        link.apply(listenerUp = true, modelReady = false)
        assertTrue(factory.handles.isEmpty())
        link.apply(listenerUp = true, modelReady = true)
        assertEquals(1, factory.handles.size)
        assertTrue(link.running)
    }

    @Test
    fun startsOnceAndKeepsTheLinkOnLaterChecks() {
        link.apply(true, true)
        link.apply(true, true)
        link.apply(true, true)
        assertEquals(1, factory.handles.size)
        assertEquals(0, factory.handles[0].stopped)
        assertEquals(1, network.watching)
    }

    @Test
    fun stopsWhenNoModelIsReadyAndWaitsForTheServer() {
        link.apply(true, true)
        link.apply(true, false)
        assertEquals(1, factory.handles[0].stopped)
        assertFalse(link.running)
        assertEquals(CourierReason.WAITING_FOR_SERVER, CourierStatusStore.current.reason)
        assertEquals(1, network.unwatched)
    }

    @Test
    fun stopsWhenTheSettingTurnsOffAndStartsAgainWhenOn() {
        link.apply(true, true)
        setting = false
        link.apply(true, true)
        assertEquals(1, factory.handles[0].stopped)
        assertEquals(CourierReason.OFF, CourierStatusStore.current.reason)
        setting = true
        link.apply(true, true)
        assertEquals(2, factory.handles.size)
    }

    @Test
    fun shutdownStopsTheLinkAndShowsOff() {
        link.apply(true, true)
        link.shutdown()
        assertEquals(1, factory.handles[0].stopped)
        assertFalse(link.running)
        assertEquals(CourierReason.OFF, CourierStatusStore.current.reason)
    }

    @Test
    fun thePersonRestartsARunningLinkButAnAutomaticCheckDoesNot() {
        link.apply(true, true)
        link.apply(true, true, fromPerson = false)
        assertEquals(1, factory.handles.size)
        link.apply(true, true, fromPerson = true)
        assertEquals(1, factory.handles[0].stopped)
        assertEquals(2, factory.handles.size)
    }

    @Test
    fun theLibrarysStatesReachTheStore() {
        link.apply(true, true)
        report(0, SourceState.Connecting)
        assertEquals(CourierReason.CONNECTING, CourierStatusStore.current.reason)
        report(0, SourceState.Connected(10), requests = 3)
        assertEquals(CourierReason.CONNECTED, CourierStatusStore.current.reason)
        assertEquals(3L, CourierStatusStore.current.requestsServed)
        report(0, SourceState.Waiting(20, "relay_superseded"))
        assertEquals("relay_superseded", CourierStatusStore.current.code)
        assertTrue(seen.contains(CourierReason.CONNECTING to CourierReason.CONNECTED))
    }

    @Test
    fun aLateReportFromAStoppedLinkIsDropped() {
        link.apply(true, true)
        link.apply(true, false)
        report(0, SourceState.Connected(10))
        assertEquals(CourierReason.WAITING_FOR_SERVER, CourierStatusStore.current.reason)
        // and from a link that a restart replaced
        link.apply(true, true)
        link.apply(true, true, fromPerson = true)
        report(1, SourceState.Connected(11))
        assertEquals(CourierReason.WAITING_FOR_SERVER, CourierStatusStore.current.reason)
        report(2, SourceState.Connecting)
        assertEquals(CourierReason.CONNECTING, CourierStatusStore.current.reason)
    }

    @Test
    fun aFinalStateIsHeldAndSwitchesTheSettingOff() {
        link.apply(true, true)
        report(0, SourceState.Refused("bad_signature"))
        assertEquals(CourierReason.REFUSED, CourierStatusStore.current.reason)
        assertEquals(CourierReason.REFUSED, hold.held!!.reason)
        assertEquals("bad_signature", hold.held!!.code)
        assertFalse("Courier is switched off", setting)
        // the service then stops the link; nothing starts it again while held
        link.apply(true, true)
        assertFalse(link.running)
        assertEquals(1, factory.handles.size)
        assertEquals(CourierReason.REFUSED, CourierStatusStore.current.reason)
    }

    @Test
    fun aRefusedPhoneIsNotRetriedWhenTheModelIsUnloadedAndLoadedAgain() {
        link.apply(true, true)
        report(0, SourceState.Refused("bad_signature"))
        link.apply(true, false)
        assertEquals(CourierReason.REFUSED, CourierStatusStore.current.reason)
        link.apply(true, true)
        link.shutdown()
        link.apply(true, true)
        assertEquals(1, factory.handles.size)
        assertEquals(CourierReason.REFUSED, CourierStatusStore.current.reason)
        // even a person's apply does not end the hold: the screen clears it
        link.apply(true, true, fromPerson = true)
        assertEquals(1, factory.handles.size)
    }

    @Test
    fun refusedThenPairAgainLeavesCourierOffUntilTheSwitchIsTurnedOn() {
        link.apply(true, true)
        report(0, SourceState.Refused("bad_signature"))
        assertFalse(setting)
        // pair again: the screen clears the hold and sends an apply; the switch is still off
        hold.held = null
        link.apply(true, true, fromPerson = true)
        assertEquals(1, factory.handles.size)
        assertFalse(link.running)
        assertEquals(CourierReason.OFF, CourierStatusStore.current.reason)
        // the person turns the switch on
        setting = true
        link.apply(true, true, fromPerson = true)
        assertEquals(2, factory.handles.size)
        assertTrue(link.running)
    }

    @Test
    fun removedThenAProcessRestartIsStillHeldWithTheSettingOffAndNoLink() {
        link.apply(true, true)
        report(0, SourceState.Removed)
        link.shutdown()
        // a new process: the in-memory status is gone, the prefs (setting, hold) remain
        CourierStatusStore.reset()
        link = newLink()
        assertFalse(setting)
        link.apply(true, true)
        assertTrue(factory.handles.size == 1 && !link.running)
        assertEquals(CourierReason.REMOVED, CourierStatusStore.current.reason)
        // even with the switch on, the hold keeps the link stopped
        setting = true
        link.apply(true, true)
        assertEquals(1, factory.handles.size)
        assertEquals(CourierReason.REMOVED, CourierStatusStore.current.reason)
    }

    @Test
    fun keysThatCannotBeOpenedAreHeldAsRefusedWithAFixedCodeAndSwitchCourierOff() {
        factory.failWith = CourierKeysUnreadableException(java.io.IOException("secret detail that must not be shown"))
        link.apply(true, true)
        assertEquals(CourierReason.REFUSED, CourierStatusStore.current.reason)
        assertEquals(CourierStatusSnapshot.CODE_KEYS_UNREADABLE, CourierStatusStore.current.code)
        assertEquals(CourierStatusSnapshot.CODE_KEYS_UNREADABLE, hold.held!!.code)
        assertFalse(CourierStatusStore.current.toString().contains("secret"))
        assertFalse(setting)
        assertFalse(link.running)
    }

    @Test
    fun aTransientStartFailureRetriesWithABackoffAndNeverHolds() {
        factory.failWith = java.io.IOException("disk busy")
        link.apply(true, true)
        assertEquals(CourierReason.WAITING_TO_RETRY, CourierStatusStore.current.reason)
        assertEquals(CourierLink.CODE_START_FAILED, CourierStatusStore.current.code)
        assertEquals(now + 1_000, CourierStatusStore.current.retryAtMs)
        assertEquals(null, hold.held)
        assertTrue("the setting stays on", setting)
        link.apply(true, true)
        link.apply(true, true)
        assertEquals(listOf(1_000L, 2_000L, 4_000L), retries)
        // the disk is back: the retry starts the link and the backoff starts over
        factory.failWith = null
        link.apply(true, true)
        assertTrue(link.running)
        link.apply(true, false)
        factory.failWith = java.io.IOException("disk busy")
        link.apply(true, true)
        assertEquals(1_000L, retries.last())
    }

    @Test
    fun aPendingRetryIsCancelledWhenTheLinkStopsOrStarts() {
        factory.failWith = java.io.IOException("disk busy")
        link.apply(true, true)
        assertEquals(emptyList<Int>(), cancelledRetries)
        // the models went: the waiting retry is cancelled, so no retry time stays shown that will not happen
        link.apply(true, false)
        assertEquals(listOf(0), cancelledRetries)
        assertEquals(CourierReason.WAITING_FOR_SERVER, CourierStatusStore.current.reason)
        // a retry pending, then a model-change apply starts the link: that retry is cancelled too
        link.apply(true, true)
        assertEquals(2, retries.size)
        factory.failWith = null
        link.apply(true, true)
        assertEquals(listOf(0, 1), cancelledRetries)
        assertTrue(link.running)
    }

    @Test
    fun onlyOneRetryIsPendingAtATime() {
        factory.failWith = java.io.IOException("x")
        link.apply(true, true)
        link.apply(true, true)
        link.apply(true, true)
        // each new start cancels the one before it
        assertEquals(listOf(0, 1), cancelledRetries)
        assertEquals(3, retries.size)
    }

    @Test
    fun theBackoffStartsOverWhenThePersonSwitchesCourierOffAndOn() {
        factory.failWith = java.io.IOException("x")
        link.apply(true, true)
        link.apply(true, true)
        link.apply(true, true)
        assertEquals(listOf(1_000L, 2_000L, 4_000L), retries)
        setting = false
        link.apply(true, true, fromPerson = true)
        setting = true
        link.apply(true, true, fromPerson = true)
        assertEquals(1_000L, retries.last())
    }

    @Test
    fun theBackoffStopsAtThirtySeconds() {
        factory.failWith = java.io.IOException("x")
        repeat(10) { link.apply(true, true) }
        assertEquals(30_000L, retries.max())
    }

    @Test
    fun afterTheHoldIsClearedALaterModelLoadStartsTheLinkOnceTheSwitchIsOn() {
        link.apply(true, true)
        report(0, SourceState.Refused("bad_signature"))
        link.apply(true, false)
        hold.held = null
        setting = true
        link.apply(true, false, fromPerson = true)
        assertEquals(CourierReason.WAITING_FOR_SERVER, CourierStatusStore.current.reason)
        link.apply(true, true)
        assertEquals(2, factory.handles.size)
        assertTrue(link.running)
    }

    @Test
    fun aNetworkChangeReachesTheRunningLinkOnly() {
        link.apply(true, true)
        network.callback!!.invoke()
        assertEquals(1, factory.handles[0].network)
        link.apply(true, false)
        assertEquals(null, network.callback)
    }
}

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

    private var setting = true
    private val factory = FakeFactory()
    private val network = FakeNetwork()
    private val seen = mutableListOf<Pair<CourierReason, CourierReason>>()
    private val link = CourierLink({ setting }, factory, network) { before, now -> seen += before to now.reason }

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
    fun aFinalStateStaysUntilThePersonActs() {
        link.apply(true, true)
        report(0, SourceState.Refused("bad_signature"))
        assertEquals(CourierReason.REFUSED, CourierStatusStore.current.reason)
        // model changes and other automatic checks leave the final state alone and do not start a second link
        link.apply(true, true)
        link.apply(true, true)
        assertEquals(1, factory.handles.size)
        assertEquals(CourierReason.REFUSED, CourierStatusStore.current.reason)
        // pairing again (the app's own screen) starts the link once more
        link.apply(true, true, fromPerson = true)
        assertEquals(2, factory.handles.size)
    }

    @Test
    fun aRefusedPhoneIsNotRetriedWhenTheModelIsUnloadedAndLoadedAgain() {
        link.apply(true, true)
        report(0, SourceState.Refused("bad_signature"))
        // the model is unloaded: an automatic stop keeps the final state
        link.apply(true, false)
        assertFalse(link.running)
        assertEquals(CourierReason.REFUSED, CourierStatusStore.current.reason)
        assertEquals("bad_signature", CourierStatusStore.current.code)
        // loaded again: no second link, still refused
        link.apply(true, true)
        assertEquals(1, factory.handles.size)
        assertEquals(CourierReason.REFUSED, CourierStatusStore.current.reason)
        // the service going away and a new instance starting (shutdown, then apply) changes nothing either
        link.shutdown()
        assertEquals(CourierReason.REFUSED, CourierStatusStore.current.reason)
        link.apply(true, true)
        assertEquals(1, factory.handles.size)
        // the person acting ends it
        link.apply(true, true, fromPerson = true)
        assertEquals(2, factory.handles.size)
    }

    @Test
    fun aPersonApplyWithNoModelEndsTheFinalStateSoTheNextLoadStartsTheLink() {
        link.apply(true, true)
        report(0, SourceState.Refused("bad_signature"))
        link.apply(true, false)
        assertEquals(CourierReason.REFUSED, CourierStatusStore.current.reason)
        // re-pair or Try now while no model is ready
        link.apply(true, false, fromPerson = true)
        assertEquals(CourierReason.WAITING_FOR_SERVER, CourierStatusStore.current.reason)
        // the model loads: the link starts
        link.apply(true, true)
        assertEquals(2, factory.handles.size)
        assertTrue(link.running)
    }

    @Test
    fun aRemovedPhoneStaysRemovedAcrossAnAutomaticStopButTheSettingOffClearsIt() {
        link.apply(true, true)
        report(0, SourceState.Removed)
        link.apply(false, false)
        assertEquals(CourierReason.REMOVED, CourierStatusStore.current.reason)
        setting = false
        link.apply(true, true)
        assertEquals(CourierReason.OFF, CourierStatusStore.current.reason)
    }

    @Test
    fun keysThatCannotBeOpenedShowRefusedWithAFixedCodeAndAreNotRetriedAutomatically() {
        factory.failWith = java.io.IOException("secret detail that must not be shown")
        link.apply(true, true)
        assertEquals(CourierReason.REFUSED, CourierStatusStore.current.reason)
        assertEquals(CourierStatusSnapshot.CODE_KEYS_UNREADABLE, CourierStatusStore.current.code)
        assertFalse(CourierStatusStore.current.toString().contains("secret"))
        assertFalse(link.running)
        factory.failWith = null
        link.apply(true, true)
        assertTrue(factory.handles.isEmpty())
        link.apply(true, true, fromPerson = true)
        assertEquals(1, factory.handles.size)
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

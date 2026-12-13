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

/**
 * Drives the REAL reactions the service uses ([CourierStatusReactions]) with a real [CourierLink], the recheck running the link's
 * `apply` as the service's listener queue would, and counts the calls: a hold must not start a loop of re-checks and broadcasts.
 */
class CourierStatusReactionsTest {
    private class Handle : CourierSourceHandle {
        override fun stop() = Unit
        override fun onNetworkAvailable() = Unit
    }

    private class Factory : CourierSourceFactory {
        val listeners = mutableListOf<SourceListener>()
        override fun hasKeys() = true
        override fun start(listener: SourceListener): CourierSourceHandle { listeners += listener; return Handle() }
    }

    private class Network : NetworkWatcher {
        override fun watch(onAvailable: () -> Unit) = Unit
        override fun unwatch() = Unit
    }

    private class Hold : CourierHoldStore {
        var held: CourierStatusSnapshot? = null
        override fun get() = held
        override fun save(held: CourierStatusSnapshot) { this.held = held }
    }

    private var setting = true
    private val hold = Hold()
    private val factory = Factory()
    private var announces = 0
    private var rechecks = 0
    private var notifications = 0
    private var applies = 0
    private lateinit var link: CourierLink

    @Before @After
    fun reset() = CourierStatusStore.reset()

    private fun newLink() {
        val reactions = CourierStatusReactions(
            announce = { announces++ },
            recheck = { rechecks++; check(rechecks < 50) { "a loop of re-checks" }; apply() },
            refreshNotification = { notifications++ },
        )
        link = CourierLink({ setting }, factory, Network(), hold, switchOff = { setting = false }, onStatus = reactions::onStatus)
    }

    private fun apply(fromPerson: Boolean = false) {
        applies++
        link.apply(listenerUp = true, modelReady = true, fromPerson = fromPerson)
    }

    @Test
    fun aRunningLinkThatIsRefusedStopsOnceAndThenSaysNothingMore() {
        newLink()
        apply()
        factory.listeners[0].onChange(SourceState.Connected(1), SourceCounters())
        factory.listeners[0].onChange(SourceState.Refused("bad_signature"), SourceCounters(requestsServed = 3))
        assertEquals(1, rechecks)
        assertFalse(link.running)
        val announced = announces
        val notified = notifications
        // a model change, a network change, an unload and a shutdown after the hold: nothing is said and nothing is re-checked
        repeat(20) { apply() }
        link.shutdown()
        repeat(20) { apply() }
        assertEquals(1, rechecks)
        assertEquals(announced, announces)
        assertEquals(notified, notifications)
        assertEquals(CourierReason.REFUSED, CourierStatusStore.current.reason)
        assertFalse(setting)
        assertTrue(applies < 50)
    }

    @Test
    fun aServiceStartWithAPersistedHoldSaysItOnceAndStaysQuiet() {
        hold.held = CourierStatusSnapshot(CourierReason.REMOVED)
        setting = false
        newLink()
        apply()
        assertEquals(CourierReason.REMOVED, CourierStatusStore.current.reason)
        // OFF to REMOVED is one change: one recheck, which finds the status unchanged and says nothing
        assertEquals(1, rechecks)
        assertEquals(1, announces)
        repeat(30) { apply() }
        link.shutdown()
        repeat(30) { apply() }
        assertEquals(1, rechecks)
        assertEquals(1, announces)
        assertEquals(0, factory.listeners.size)
    }
}

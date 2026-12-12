package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList

class ContextProbeStoreTest {
    @Before
    fun reset() = ContextProbeStore.reset()

    private fun result(requested: Int) = ContextProbeResult(requested, requested, ProbeOutcome.LOADED)

    @Test
    fun aProbeNeedsAReadyServerWithNoStartLoading() {
        assertEquals(ProbeOutcome.REFUSED_NO_MODEL, ContextProbeStore.refusalFor(ServerStatus.OFF, false))
        assertEquals(ProbeOutcome.REFUSED_NO_MODEL, ContextProbeStore.refusalFor(ServerStatus.STARTING, false))
        assertEquals(ProbeOutcome.REFUSED_BUSY, ContextProbeStore.refusalFor(ServerStatus.STARTING, true))
        assertEquals(ProbeOutcome.REFUSED_NO_MODEL, ContextProbeStore.refusalFor(ServerStatus.ERROR, false))
        assertEquals(ProbeOutcome.REFUSED_BUSY, ContextProbeStore.refusalFor(ServerStatus.READY, true))
        assertNull(ContextProbeStore.refusalFor(ServerStatus.READY, false))
    }

    @Test
    fun aSecondClaimWhileOneRunsIsRefused() {
        val token = ContextProbeStore.tryBegin(4096)
        assertNotNull(token)
        assertEquals(4096, ContextProbeStore.running)
        assertNull(ContextProbeStore.tryBegin(8192))
        assertEquals(4096, ContextProbeStore.running)
    }

    @Test
    fun twoThreadsRacingToClaimGetExactlyOneToken() {
        val start = CountDownLatch(1)
        val tokens = CopyOnWriteArrayList<Long?>()
        val threads = List(8) { Thread { start.await(); tokens.add(ContextProbeStore.tryBegin(1)) } }
        threads.forEach { it.start() }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(1, tokens.count { it != null })
    }

    @Test
    fun finishStoresTheResultAndFreesTheSlot() {
        val token = requireNotNull(ContextProbeStore.tryBegin(4096))
        assertTrue(ContextProbeStore.owns(token))
        ContextProbeStore.finish(token, result(4096))
        assertNull(ContextProbeStore.running)
        assertEquals(4096, ContextProbeStore.last?.requested)
        assertFalse(ContextProbeStore.owns(token))
    }

    @Test
    fun abandonFreesTheSlotWithoutAResult() {
        val token = requireNotNull(ContextProbeStore.tryBegin(4096))
        ContextProbeStore.abandon(token)
        assertNull(ContextProbeStore.running)
        assertNull(ContextProbeStore.last)
    }

    @Test
    fun anOldOrForeignTokenCanNeverTouchANewerProbe() {
        val first = requireNotNull(ContextProbeStore.tryBegin(1))
        ContextProbeStore.finish(first, result(1))
        val second = requireNotNull(ContextProbeStore.tryBegin(2))
        assertTrue(second != first)
        ContextProbeStore.finish(first, result(99))
        ContextProbeStore.abandon(first)
        ContextProbeStore.finish(12345L, result(98))
        assertEquals(2, ContextProbeStore.running)
        assertEquals(1, ContextProbeStore.last?.requested)
        assertTrue(ContextProbeStore.owns(second))
    }

    @Test
    fun aKilledProbeFoundAfterARestartIsStoredAndTheSlotIsClear() {
        ContextProbeStore.recordKilled(ContextProbeResult.killed(131072))
        assertEquals(ProbeOutcome.KILLED, ContextProbeStore.last?.outcome)
        assertNull(ContextProbeStore.running)
        assertNotNull(ContextProbeStore.tryBegin(1))
    }
}

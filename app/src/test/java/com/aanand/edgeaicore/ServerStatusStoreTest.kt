package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ServerStatusStoreTest {
    private val first = Any()
    private val second = Any()
    private val reading = ContextReading("gemma", 4096, false, 2048, 2048)

    @Before
    fun reset() {
        ServerStatusStore.stop()
    }

    @Test
    fun aPublishFromAReporterThatIsNotCurrentIsDropped() {
        ServerStatusStore.begin(first)
        assertFalse(ServerStatusStore.publish(second, StatusReason.RUNNING, "ready"))
        assertEquals(ServerStatusSnapshot.OFF, ServerStatusStore.current)
    }

    @Test
    fun aPublishAfterBeginIsStored() {
        ServerStatusStore.begin(first)
        assertTrue(ServerStatusStore.publish(first, StatusReason.LOADING_MODEL, "loading"))
        assertEquals(ServerStatusSnapshot(StatusReason.LOADING_MODEL, "loading"), ServerStatusStore.current)
    }

    @Test
    fun aLatePublishAfterStopLeavesOff() {
        ServerStatusStore.begin(first)
        ServerStatusStore.publish(first, StatusReason.LOADING_MODEL, "loading")
        ServerStatusStore.stop()
        assertFalse(ServerStatusStore.publish(first, StatusReason.RUNNING, "loaded"))
        assertEquals(ServerStatusSnapshot.OFF, ServerStatusStore.current)
    }

    @Test
    fun beginAgainBySameReporterKeepsItsLaterPublishes() {
        ServerStatusStore.begin(first)
        ServerStatusStore.publish(first, StatusReason.LOADING_MODEL, "loading")
        ServerStatusStore.begin(first)
        assertTrue(ServerStatusStore.publish(first, StatusReason.RUNNING, "loaded"))
        assertEquals(ServerStatus.READY, ServerStatusStore.current.kind)
    }

    @Test
    fun aNewReporterTakesOverAndTheOldOneIsIgnored() {
        ServerStatusStore.begin(first)
        ServerStatusStore.stop()
        ServerStatusStore.begin(second)
        assertTrue(ServerStatusStore.publish(second, StatusReason.LOADING_MODEL, "loading"))
        assertFalse(ServerStatusStore.publish(first, StatusReason.LOAD_FAILED, "old failure"))
        assertFalse(ServerStatusStore.end(first))
        assertEquals(ServerStatusSnapshot(StatusReason.LOADING_MODEL, "loading"), ServerStatusStore.current)
    }

    @Test
    fun endTurnsStartingOrReadyIntoOffAndClearsTheReporter() {
        for (reason in StatusReason.entries.filter { it.kind == ServerStatus.STARTING || it.kind == ServerStatus.READY }) {
            ServerStatusStore.begin(first)
            ServerStatusStore.publish(first, reason, "x")
            assertTrue(ServerStatusStore.end(first))
            assertEquals(ServerStatusSnapshot.OFF, ServerStatusStore.current)
            assertFalse("reporter cleared", ServerStatusStore.publish(first, StatusReason.RUNNING, "late"))
        }
    }

    @Test
    fun endLeavesAnError() {
        ServerStatusStore.begin(first)
        ServerStatusStore.publish(first, StatusReason.LOAD_FAILED, "failed")
        assertFalse(ServerStatusStore.end(first))
        assertEquals(ServerStatusSnapshot(StatusReason.LOAD_FAILED, "failed"), ServerStatusStore.current)
        assertFalse(ServerStatusStore.publish(first, StatusReason.RUNNING, "late"))
    }

    @Test
    fun endIgnoresAReporterThatIsNotCurrent() {
        ServerStatusStore.begin(first)
        ServerStatusStore.publish(first, StatusReason.RUNNING, "loaded")
        assertFalse(ServerStatusStore.end(second))
        assertEquals(ServerStatus.READY, ServerStatusStore.current.kind)
    }

    @Test
    fun aReadyPublishCarriesItsContextAndALaterPublishClearsIt() {
        ServerStatusStore.begin(first)
        assertTrue(ServerStatusStore.publish(first, StatusReason.RUNNING, "ready", reading))
        assertEquals(reading, ServerStatusStore.current.context)
        ServerStatusStore.publish(first, StatusReason.LOADING_MODEL, "loading")
        assertNull(ServerStatusStore.current.context)
    }

    @Test
    fun stopAndEndClearTheContext() {
        ServerStatusStore.begin(first)
        ServerStatusStore.publish(first, StatusReason.RUNNING, "ready", reading)
        ServerStatusStore.stop()
        assertNull(ServerStatusStore.current.context)
        ServerStatusStore.begin(first)
        ServerStatusStore.publish(first, StatusReason.RUNNING, "ready", reading)
        assertTrue(ServerStatusStore.end(first))
        assertNull(ServerStatusStore.current.context)
    }

    @Test
    fun aContextFromAReporterThatIsNotCurrentIsNotStored() {
        ServerStatusStore.begin(first)
        assertFalse(ServerStatusStore.publish(second, StatusReason.RUNNING, "ready", reading))
        assertNull(ServerStatusStore.current.context)
    }

    @Test
    fun theReasonIsStoredAndGivesTheKind() {
        ServerStatusStore.begin(first)
        assertTrue(ServerStatusStore.publish(first, StatusReason.PORT_IN_USE, "port", reading))
        assertEquals(StatusReason.PORT_IN_USE, ServerStatusStore.current.reason)
        assertEquals(ServerStatus.ERROR, ServerStatusStore.current.kind)
        assertEquals(reading, ServerStatusStore.current.context)
    }

    @Test
    fun endGivesStoppedAndKeepsANoModelOffAndAnErrorWithTheirReasons() {
        ServerStatusStore.begin(first)
        ServerStatusStore.publish(first, StatusReason.RUNNING, "ready", reading)
        assertTrue(ServerStatusStore.end(first))
        assertEquals(StatusReason.STOPPED, ServerStatusStore.current.reason)
        for (reason in listOf(StatusReason.NO_MODEL, StatusReason.PORT_IN_USE, StatusReason.MODEL_MISSING)) {
            ServerStatusStore.begin(first)
            ServerStatusStore.publish(first, reason, "x")
            assertFalse(ServerStatusStore.end(first))
            assertEquals(ServerStatusSnapshot(reason, "x"), ServerStatusStore.current)
        }
    }

    @Test
    fun theRunningContextStaysThroughARestartForTheNetworkAndBackToReady() {
        ServerStatusStore.begin(first)
        ServerStatusStore.publish(first, StatusReason.RUNNING, "ready", reading)
        ServerStatusStore.publish(first, StatusReason.RESTARTING_FOR_NETWORK, "restarting", reading)
        assertEquals(ServerStatusSnapshot(StatusReason.RESTARTING_FOR_NETWORK, "restarting", reading), ServerStatusStore.current)
        assertTrue(ServerStatusStore.publishIfStill(first, StatusReason.RESTARTING_FOR_NETWORK, StatusReason.RUNNING, "ready", reading))
        assertEquals(ServerStatusSnapshot(StatusReason.RUNNING, "ready", reading), ServerStatusStore.current)
    }

    @Test
    fun publishIfStillStoresOnlyWhileTheExpectedReasonIsCurrentAndOnlyForTheReporter() {
        ServerStatusStore.begin(first)
        ServerStatusStore.publish(first, StatusReason.LOADING_MODEL, "loading")
        assertFalse(ServerStatusStore.publishIfStill(first, StatusReason.RESTARTING_FOR_NETWORK, StatusReason.RUNNING, "ready", reading))
        assertEquals(ServerStatusSnapshot(StatusReason.LOADING_MODEL, "loading"), ServerStatusStore.current)
        assertFalse(ServerStatusStore.publishIfStill(second, StatusReason.LOADING_MODEL, StatusReason.RUNNING, "ready"))
        assertEquals(StatusReason.LOADING_MODEL, ServerStatusStore.current.reason)
        assertTrue(ServerStatusStore.publishIfStill(first, StatusReason.LOADING_MODEL, StatusReason.RUNNING, "ready"))
        assertEquals(StatusReason.RUNNING, ServerStatusStore.current.reason)
    }

    @Test
    fun aPublishCarriesThePerModelStatesAndTheNextPublishReplacesThem() {
        val owner = Any()
        ServerStatusStore.begin(owner)
        val lines = listOf(
            ModelLine("chat", EntryKind.CHAT, EntryState.READY),
            ModelLine("embed", EntryKind.EMBEDDING, EntryState.FAILED, "short of memory")
        )
        assertTrue(ServerStatusStore.publish(owner, StatusReason.RUNNING, "up", null, lines))
        assertEquals(lines, ServerStatusStore.current.models)
        assertEquals(ServerStatus.READY, ServerStatusStore.current.kind)
        assertTrue(ServerStatusStore.publishIfStill(owner, StatusReason.RUNNING, StatusReason.RESTARTING_FOR_NETWORK, "r", null, lines.take(1)))
        assertEquals(lines.take(1), ServerStatusStore.current.models)
        assertTrue(ServerStatusStore.publish(owner, StatusReason.STOPPED, ""))
        assertTrue(ServerStatusStore.current.models.isEmpty())
        ServerStatusStore.stop()
    }
}

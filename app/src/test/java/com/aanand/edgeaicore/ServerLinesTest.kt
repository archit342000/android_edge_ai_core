package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerLinesTest {
    private val reading = ContextReading("gemma", 4096, false, 2048, 2048)

    private fun line(shown: ServerStatus, reason: StatusReason, context: ContextReading? = null, model: Boolean = true, copying: Boolean = false) =
        ServerLines.hero(shown, ServerStatusSnapshot(reason, "detail", context), model, copying)

    @Test
    fun theHeroLineFollowsTheState() {
        val running = reading.copy(runs = RunsWith("GPU", null, "GPU", "CPU"))
        assertEquals(HeroLine.RUNNING_ON, line(ServerStatus.READY, StatusReason.RUNNING, running))
        assertEquals(HeroLine.NONE, line(ServerStatus.READY, StatusReason.RUNNING, reading))
        assertEquals(HeroLine.STEP, line(ServerStatus.STARTING, StatusReason.RESTARTING_FOR_NETWORK, reading))
        assertEquals(HeroLine.TRIED, line(ServerStatus.ERROR, StatusReason.LOAD_FAILED))
        assertEquals(HeroLine.TRIED, line(ServerStatus.ERROR, StatusReason.MODEL_MISSING))
        assertEquals(HeroLine.NONE, line(ServerStatus.ERROR, StatusReason.MODEL_MISSING, model = false))
        assertEquals(HeroLine.PORT_MODEL_KEPT, line(ServerStatus.ERROR, StatusReason.PORT_IN_USE, reading))
        assertEquals(HeroLine.TRIED, line(ServerStatus.ERROR, StatusReason.PORT_IN_USE))
    }

    @Test
    fun theNoModelLineGoesOnceAModelIsSelected() {
        assertEquals(HeroLine.NO_MODEL, line(ServerStatus.OFF, StatusReason.NO_MODEL, model = false))
        assertEquals(HeroLine.START_TO_USE, line(ServerStatus.OFF, StatusReason.NO_MODEL, model = true))
    }

    @Test
    fun aPendingActionThatChangesTheKindHidesTheLine() {
        assertEquals(HeroLine.NONE, line(ServerStatus.STARTING, StatusReason.NO_MODEL, model = false))
        assertEquals(HeroLine.NONE, line(ServerStatus.OFF, StatusReason.PORT_IN_USE, reading))
    }

    @Test
    fun theNetworkSwitchOnlySavesWhenNoListenerIsUp() {
        fun saves(kind: ServerStatus, reason: StatusReason, pending: PendingAction = PendingAction.NONE) =
            ServerLines.networkSavesOnly(kind, reason, pending)
        assertTrue(saves(ServerStatus.OFF, StatusReason.STOPPED))
        assertTrue(saves(ServerStatus.READY, StatusReason.RUNNING, PendingAction.STOP))
        assertTrue(saves(ServerStatus.ERROR, StatusReason.LOAD_FAILED))
        assertFalse(saves(ServerStatus.STARTING, StatusReason.LOADING_MODEL))
        assertFalse(saves(ServerStatus.ERROR, StatusReason.PORT_IN_USE))
        assertFalse(saves(ServerStatus.READY, StatusReason.RUNNING))
        assertFalse(saves(ServerStatus.STARTING, StatusReason.RESTARTING_FOR_NETWORK))
    }

    @Test
    fun theRunLineSaysWhyOrWhatTheServerIsFor() {
        fun run(shown: ServerStatus, reason: StatusReason, model: Boolean = true, copying: Boolean = false, net: Boolean = false) =
            ServerLines.run(shown, ServerStatusSnapshot(reason, "d"), model, copying, net)
        assertEquals(RunLine.SELECT_MODEL_FIRST, run(ServerStatus.OFF, StatusReason.NO_MODEL, model = false))
        assertEquals(RunLine.WAIT_FOR_COPY, run(ServerStatus.OFF, StatusReason.STOPPED, copying = true))
        assertEquals(RunLine.STARTING, run(ServerStatus.STARTING, StatusReason.LOADING_MODEL))
        assertEquals(RunLine.RESTARTING, run(ServerStatus.STARTING, StatusReason.RESTARTING_FOR_NETWORK))
        assertEquals(RunLine.PHONE_AND_NETWORK, run(ServerStatus.READY, StatusReason.RUNNING, net = true))
        assertEquals(RunLine.PHONE_ONLY, run(ServerStatus.READY, StatusReason.RUNNING))
    }
}

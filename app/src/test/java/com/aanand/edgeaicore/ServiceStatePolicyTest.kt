package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceStatePolicyTest {
    private val reading = ContextReading("gemma", 4096, false, 2048, 2048)
    private val running = ServerStatusSnapshot(StatusReason.RUNNING, "Running on CPU", reading)

    @Test
    fun aModelInTheIntentAlwaysLoads() {
        for (probeKilled in listOf(false, true)) for (crash in listOf(false, true)) for (saved in listOf(false, true)) {
            assertEquals(StartPlan.LOAD, ServiceStatePolicy.start(true, probeKilled, crash, saved))
        }
    }

    @Test
    fun withoutAnIntentModelAKilledProbeComesFirstThenACrashLoopThenTheSavedModel() {
        for (crash in listOf(false, true)) for (saved in listOf(false, true)) {
            assertEquals(StartPlan.PROBE_KILLED, ServiceStatePolicy.start(false, true, crash, saved))
        }
        for (saved in listOf(false, true)) assertEquals(StartPlan.CRASH_LOOP, ServiceStatePolicy.start(false, false, true, saved))
        assertEquals(StartPlan.RESTORE, ServiceStatePolicy.start(false, false, false, true))
    }

    @Test
    fun aStickyRestartWithNoSavedModelIsNoModelAndStopsBeforeAnythingListens() {
        // A sticky restart has a null intent: no model in it, and here nothing saved and no flags.
        val plan = ServiceStatePolicy.start(intentModel = false, probeKilled = false, crashLoop = false, savedModel = false)
        assertEquals(StartPlan.NO_MODEL, plan)
        assertTrue(plan.stops)
        assertEquals(StatusReason.NO_MODEL, plan.stopReason)
        assertEquals(ServerStatus.OFF, plan.stopReason?.kind)
    }

    @Test
    fun theKeepLoadedSetDecidesTheStartPlanWithNoModelInTheIntent() {
        // Any entry to load restores; none is no model; the order of the other reasons is as with one saved model.
        assertEquals(StartPlan.RESTORE, ServiceStatePolicy.start(false, false, false, keepLoaded = 1))
        assertEquals(StartPlan.RESTORE, ServiceStatePolicy.start(false, false, false, keepLoaded = 3))
        assertEquals(StartPlan.NO_MODEL, ServiceStatePolicy.start(false, false, false, keepLoaded = 0))
        assertEquals(StartPlan.PROBE_KILLED, ServiceStatePolicy.start(false, true, true, keepLoaded = 2))
        assertEquals(StartPlan.CRASH_LOOP, ServiceStatePolicy.start(false, false, true, keepLoaded = 0))
        assertEquals(StartPlan.LOAD, ServiceStatePolicy.start(true, true, true, keepLoaded = 0))
    }

    @Test
    fun onlyTheLoadingPlansKeepTheService() {
        assertFalse(StartPlan.LOAD.stops)
        assertFalse(StartPlan.RESTORE.stops)
        assertEquals(StatusReason.CRASH_LOOP, StartPlan.CRASH_LOOP.stopReason)
        assertEquals(StatusReason.PROBE_KILLED, StartPlan.PROBE_KILLED.stopReason)
        assertEquals(ServerStatus.ERROR, StartPlan.CRASH_LOOP.stopReason?.kind)
    }

    @Test
    fun aRebindOverARunningModelShowsRestartingWithTheSameContext() {
        for (action in listOf(BindAction.START, BindAction.RESTART)) {
            val s = ServiceStatePolicy.rebindRestarting(action, running, running, modelSettled = true, detail = "restarting")
            assertEquals(ServerStatusSnapshot(StatusReason.RESTARTING_FOR_NETWORK, "restarting", reading), s)
        }
        val afterPortFailure = ServerStatusSnapshot(StatusReason.PORT_IN_USE, "port", reading)
        val restarting = ServerStatusSnapshot(StatusReason.RESTARTING_FOR_NETWORK, "r", reading)
        assertEquals(restarting, ServiceStatePolicy.rebindRestarting(BindAction.START, running, afterPortFailure, true, "r"))
        val kept = ServerStatusSnapshot(StatusReason.UNSUPPORTED_MODEL_KEPT, "kept", reading)
        assertEquals(restarting, ServiceStatePolicy.rebindRestarting(BindAction.RESTART, running, kept, true, "r"))
    }

    @Test
    fun aRebindIsSilentWhenNothingChangesNothingRanOrTheModelIsNotSettled() {
        assertNull(ServiceStatePolicy.rebindRestarting(BindAction.NONE, running, running, true, "r"))
        assertNull(ServiceStatePolicy.rebindRestarting(BindAction.RESTART, null, running, true, "r"))
        assertNull(ServiceStatePolicy.rebindRestarting(BindAction.RESTART, running, running, false, "r"))
    }

    @Test
    fun aRebindIsSilentOverAStartsLineOrAFailureOtherThanThePort() {
        for (reason in StatusReason.entries.filter { it.kind != ServerStatus.READY && it != StatusReason.PORT_IN_USE }) {
            val current = ServerStatusSnapshot(reason, "x", reading)
            assertNull(reason.name, ServiceStatePolicy.rebindRestarting(BindAction.RESTART, running, current, true, "r"))
        }
    }

    @Test
    fun anyBindFailureIsPortInUseWithTheContextOnlyWhileAModelIsKept() {
        assertEquals(ServerStatusSnapshot(StatusReason.PORT_IN_USE, "port", reading), ServiceStatePolicy.bindFailure(true, reading, "port"))
        assertEquals(ServerStatusSnapshot(StatusReason.PORT_IN_USE, "port"), ServiceStatePolicy.bindFailure(false, reading, "port"))
        assertEquals(ServerStatusSnapshot(StatusReason.PORT_IN_USE, "port"), ServiceStatePolicy.bindFailure(true, null, "port"))
    }

    @Test
    fun theRunningStatusSurvivesEverythingButAFailureOtherThanThePort() {
        val dropped = setOf(
            StatusReason.LOAD_FAILED, StatusReason.VERIFICATION_FAILED, StatusReason.CRASH_LOOP, StatusReason.MODEL_MISSING,
            StatusReason.UNSUPPORTED_MODEL, StatusReason.PROBE_KILLED,
        )
        for (reason in StatusReason.entries) assertEquals(reason.name, reason !in dropped, ServiceStatePolicy.keepsRunning(reason))
        assertTrue(ServiceStatePolicy.keepsRunning(StatusReason.PORT_IN_USE))
        assertTrue(ServiceStatePolicy.keepsRunning(StatusReason.UNSUPPORTED_MODEL_KEPT))
    }

    @Test
    fun aFailureStopsTheServiceUnlessAModelIsInUseAndAMissingFileAlwaysStopsIt() {
        val keepAModelInUse = listOf(
            StatusReason.PORT_IN_USE, StatusReason.LOAD_FAILED, StatusReason.VERIFICATION_FAILED, StatusReason.UNSUPPORTED_MODEL,
            StatusReason.CRASH_LOOP, StatusReason.PROBE_KILLED,
        )
        for (reason in keepAModelInUse) {
            assertTrue(reason.name, ServiceStatePolicy.staysUpAfterFailure(reason, modelInUse = true))
            assertFalse(reason.name, ServiceStatePolicy.staysUpAfterFailure(reason, modelInUse = false))
        }
        assertFalse(ServiceStatePolicy.staysUpAfterFailure(StatusReason.MODEL_MISSING, modelInUse = true))
        assertFalse(ServiceStatePolicy.staysUpAfterFailure(StatusReason.MODEL_MISSING, modelInUse = false))
    }

    @Test
    fun aFailureStopsTheServiceOnlyWhileItIsStillTheStatus() {
        val failed = ServerStatusSnapshot(StatusReason.LOAD_FAILED, "failed")
        assertTrue(ServiceStatePolicy.stopsAfterFailure(StatusReason.LOAD_FAILED, failed, modelInUse = false))
        // A later start (for example Try again) has published its own line: the new start is not stopped.
        val later = ServerStatusSnapshot(StatusReason.LOADING_MODEL, "Loading")
        assertFalse(ServiceStatePolicy.stopsAfterFailure(StatusReason.LOAD_FAILED, later, modelInUse = false))
        assertFalse(ServiceStatePolicy.stopsAfterFailure(StatusReason.LOAD_FAILED, failed, modelInUse = true))
        val missing = ServerStatusSnapshot(StatusReason.MODEL_MISSING, "missing")
        assertTrue(ServiceStatePolicy.stopsAfterFailure(StatusReason.MODEL_MISSING, missing, modelInUse = true))
        val port = ServerStatusSnapshot(StatusReason.PORT_IN_USE, "port")
        assertTrue(ServiceStatePolicy.stopsAfterFailure(StatusReason.PORT_IN_USE, port, modelInUse = false))
        assertFalse(ServiceStatePolicy.stopsAfterFailure(StatusReason.PORT_IN_USE, port, modelInUse = true))
    }
}

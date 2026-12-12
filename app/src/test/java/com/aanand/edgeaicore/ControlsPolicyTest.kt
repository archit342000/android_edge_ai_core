package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlsPolicyTest {
    private fun state(
        kind: ServerStatus = ServerStatus.OFF,
        pending: PendingAction = PendingAction.NONE,
        model: Boolean = true,
        token: Boolean = true,
        busy: Set<BusyTask> = emptySet(),
    ) = ControlsPolicy.compute(
        // The kind is what these tests vary; the first reason of that kind stands in for it (OFF: STOPPED, ERROR: PORT_IN_USE).
        ControlsState(ServerStatusSnapshot(StatusReason.entries.first { it.kind == kind }, "detail"), pending, model, token, busy)
    )

    @Test
    fun offWithAModelLetsTheServerStart() {
        val c = state(ServerStatus.OFF)
        assertFalse(c.switchChecked)
        assertTrue(c.switchEnabled)
        assertNull(c.switchReason)
        assertEquals(OffReason.START_SERVER_FIRST, c.testsReason)
        assertTrue(c.tests.values.none { it.enabled })
        assertFalse(c.working)
        assertNull(c.errorAction)
    }

    @Test
    fun offWithoutAModelSaysSelectAModelFirst() {
        val c = state(ServerStatus.OFF, model = false)
        assertFalse(c.switchEnabled)
        assertEquals(OffReason.SELECT_MODEL_FIRST, c.switchReason)
    }

    @Test
    fun startingIsCheckedSwitchedOffWithoutAReasonAndWorking() {
        val c = state(ServerStatus.STARTING)
        assertTrue(c.switchChecked)
        assertFalse(c.switchEnabled)
        assertNull(c.switchReason)
        assertTrue(c.working)
        assertEquals(OffReason.START_SERVER_FIRST, c.testsReason)
    }

    @Test
    fun readyEnablesTheSwitchAndEveryTest() {
        val c = state(ServerStatus.READY)
        assertTrue(c.switchChecked)
        assertTrue(c.switchEnabled)
        assertNull(c.testsReason)
        assertTrue(c.tests.values.all { it.enabled && !it.busy })
        assertFalse(c.working)
    }

    @Test
    fun anErrorOffersTryAgainWithAModelAndSelectModelWithout() {
        val withModel = state(ServerStatus.ERROR)
        assertEquals(ErrorAction.TRY_AGAIN, withModel.errorAction)
        assertTrue(withModel.switchEnabled)
        assertFalse(withModel.switchChecked)
        val noModel = state(ServerStatus.ERROR, model = false)
        assertEquals(ErrorAction.SELECT_MODEL, noModel.errorAction)
        assertEquals(OffReason.SELECT_MODEL_FIRST, noModel.switchReason)
    }

    @Test
    fun theErrorActionWaitsForAModelCopy() {
        assertTrue(state(ServerStatus.ERROR).errorActionEnabled)
        val copying = state(ServerStatus.ERROR, busy = setOf(BusyTask.MODEL_COPY))
        assertEquals(ErrorAction.TRY_AGAIN, copying.errorAction)
        assertFalse(copying.errorActionEnabled)
        assertFalse(state(ServerStatus.ERROR, model = false, busy = setOf(BusyTask.MODEL_COPY)).errorActionEnabled)
    }

    @Test
    fun aPendingStartReadsAsStartingWhateverIsStored() {
        val c = state(ServerStatus.ERROR, pending = PendingAction.START)
        assertEquals(ServerStatus.STARTING, c.kind)
        assertTrue(c.switchChecked)
        assertFalse(c.switchEnabled)
        assertNull(c.errorAction)
    }

    @Test
    fun aPendingStopReadsAsOff() {
        val c = state(ServerStatus.READY, pending = PendingAction.STOP)
        assertEquals(ServerStatus.OFF, c.kind)
        assertFalse(c.switchChecked)
        assertTrue(c.tests.values.none { it.enabled })
    }

    @Test
    fun aBusyTestIsBusyAndSwitchedOffWhileTheOthersStayUsable() {
        val c = state(ServerStatus.READY, busy = setOf(BusyTask.TEST_VISION))
        assertEquals(ControlState(enabled = false, busy = true), c.tests[BusyTask.TEST_VISION])
        assertEquals(ControlState(enabled = true, busy = false), c.tests[BusyTask.TEST_INFERENCE])
        assertTrue(c.working)
    }

    @Test
    fun aBusyTestStopsBeingUsableWhenTheServerStops() {
        val c = state(ServerStatus.OFF, busy = setOf(BusyTask.TEST_AUDIO))
        assertFalse(c.tests.getValue(BusyTask.TEST_AUDIO).enabled)
        assertEquals(OffReason.START_SERVER_FIRST, c.testsReason)
    }

    @Test
    fun aModelCopyKeepsTheSwitchOffAndSelectModelBusy() {
        val c = state(ServerStatus.OFF, model = false, busy = setOf(BusyTask.MODEL_COPY))
        assertFalse(c.switchEnabled)
        assertEquals(OffReason.WAIT_FOR_COPY, c.switchReason)
        assertEquals(ControlState(enabled = false, busy = true), c.selectModel)
        assertTrue(c.working)
    }

    @Test
    fun backupAndRestoreAreBusyOnlyThemselves() {
        val c = state(busy = setOf(BusyTask.BACKUP))
        assertEquals(ControlState(enabled = false, busy = true), c.backup)
        assertEquals(ControlState(enabled = true, busy = false), c.restore)
        val r = state(busy = setOf(BusyTask.RESTORE))
        assertEquals(ControlState(enabled = false, busy = true), r.restore)
    }

    @Test
    fun withoutATokenCopyAndDeleteSayGenerateOneFirst() {
        val c = state(token = false)
        assertFalse(c.copyToken.enabled)
        assertFalse(c.deleteToken.enabled)
        assertEquals(OffReason.GENERATE_TOKEN_FIRST, c.tokenReason)
        val t = state(token = true)
        assertTrue(t.copyToken.enabled && t.deleteToken.enabled)
        assertNull(t.tokenReason)
    }

    @Test
    fun withATokenGeneratingReplacesItAndAsksFirstWithNoneItJustGenerates() {
        assertEquals(TokenAction.REPLACE, ControlsPolicy.tokenAction(tokenExists = true))
        assertEquals(TokenAction.GENERATE, ControlsPolicy.tokenAction(tokenExists = false))
    }

    @Test
    fun withoutATokenItsControlsHideAndBackUpIsOffForThatReason() {
        val c = state(token = false)
        assertFalse(c.tokenControlsShown)
        assertEquals(ControlState(enabled = false, busy = false), c.backup)
        assertEquals(OffReason.GENERATE_TOKEN_FIRST, c.tokenReason)
        assertEquals(ControlState(enabled = true, busy = false), c.restore)
        val t = state(token = true)
        assertTrue(t.tokenControlsShown)
        assertEquals(ControlState(enabled = true, busy = false), t.backup)
        // The token deleted while a backup runs: it stays busy until it ends.
        assertTrue(state(token = false, busy = setOf(BusyTask.BACKUP)).backup.busy)
    }

    @Test
    fun theProbeIsEnabledWhenReadyAndNothingIsBusy() {
        val c = state(ServerStatus.READY)
        assertEquals(ControlState(enabled = true), c.tests.getValue(BusyTask.PROBE_CONTEXT))
    }

    @Test
    fun whileTheProbeRunsItIsBusyAndTheOtherTestsAreOff() {
        val c = state(ServerStatus.READY, busy = setOf(BusyTask.PROBE_CONTEXT))
        assertEquals(ControlState(enabled = false, busy = true), c.tests.getValue(BusyTask.PROBE_CONTEXT))
        ControlsPolicy.TESTS.forEach { assertFalse(c.tests.getValue(it).enabled) }
        assertTrue(c.working)
    }

    @Test
    fun aBusyTestKeepsTheProbeOffButTheOtherTestsStayUsable() {
        val c = state(ServerStatus.READY, busy = setOf(BusyTask.TEST_VISION))
        assertFalse(c.tests.getValue(BusyTask.PROBE_CONTEXT).enabled)
        assertTrue(c.tests.getValue(BusyTask.TEST_INFERENCE).enabled)
    }

    @Test
    fun theProbeIsOffUnlessTheServerIsReadyAndAPendingStopSwitchesItOff() {
        assertFalse(state(ServerStatus.OFF).tests.getValue(BusyTask.PROBE_CONTEXT).enabled)
        assertEquals(OffReason.START_SERVER_FIRST, state(ServerStatus.STARTING).testsReason)
        assertFalse(state(ServerStatus.READY, pending = PendingAction.STOP).tests.getValue(BusyTask.PROBE_CONTEXT).enabled)
    }

    private val reading = ContextReading("gemma", 4096, false, 2048, 2048)
    private fun serverState(
        reason: StatusReason, model: Boolean = true, pending: PendingAction = PendingAction.NONE, busy: Set<BusyTask> = emptySet(),
        replaced: Boolean = false, allowNetwork: Boolean = false, context: ContextReading? = null,
    ) = ControlsPolicy.compute(
        ControlsState(ServerStatusSnapshot(reason, "detail", context), pending, model, true, busy, allowNetwork, replaced)
    )

    @Test
    fun noModelIsOffWithSelectModelAsTheMainButtonAndNoModelBox() {
        val c = serverState(StatusReason.NO_MODEL, model = false)
        assertTrue(c.selectModelAsMain)
        assertFalse(c.showModelBox)
        assertNull(c.errorAction)
        assertEquals(RunLine.SELECT_MODEL_FIRST, c.run)
        assertEquals(HeroLine.NO_MODEL, c.hero)
        assertNull(c.failedModel)
    }

    @Test
    fun aModelBeingCopiedShowsTheBoxAndMakesRunServerWait() {
        val c = serverState(StatusReason.STOPPED, model = false, busy = setOf(BusyTask.MODEL_COPY))
        assertFalse(c.selectModelAsMain)
        assertTrue(c.showModelBox)
        assertEquals(RunLine.WAIT_FOR_COPY, c.run)
        assertEquals(HeroLine.COPYING, c.hero)
        assertTrue(c.working)
    }

    @Test
    fun startingIsOnAndWaitingAndARestartMakesBothSwitchesWait() {
        val starting = serverState(StatusReason.LOADING_MODEL)
        assertTrue(starting.switchChecked)
        assertFalse(starting.switchEnabled)
        assertEquals(RunLine.STARTING, starting.run)
        assertTrue(starting.networkEnabled)
        val restarting = serverState(StatusReason.RESTARTING_FOR_NETWORK, context = reading)
        assertFalse(restarting.switchEnabled)
        assertFalse(restarting.networkEnabled)
        assertEquals(RunLine.RESTARTING, restarting.run)
    }

    @Test
    fun offWithAModelSaysWhatTurningItOnDoes() {
        val c = serverState(StatusReason.STOPPED)
        assertEquals(HeroLine.START_TO_USE, c.hero)
        assertEquals(RunLine.PHONE_ONLY, c.run)
        assertTrue(c.showModelBox)
    }

    @Test
    fun readyWithTheNetworkOnSaysSoInTheRunLine() {
        assertEquals(RunLine.PHONE_AND_NETWORK, serverState(StatusReason.RUNNING, allowNetwork = true, context = reading).run)
        assertEquals(RunLine.PHONE_ONLY, serverState(StatusReason.RUNNING, context = reading).run)
    }

    @Test
    fun aFileFaultOffersSelectModelUntilAnotherFileIsPicked() {
        for (reason in listOf(StatusReason.MODEL_MISSING, StatusReason.UNSUPPORTED_MODEL)) {
            assertEquals(ErrorAction.SELECT_MODEL, serverState(reason).errorAction)
            assertEquals(ErrorAction.TRY_AGAIN, serverState(reason, replaced = true).errorAction)
            assertEquals(ErrorAction.SELECT_MODEL, serverState(reason, model = false).errorAction)
        }
        for (reason in listOf(StatusReason.LOAD_FAILED, StatusReason.VERIFICATION_FAILED, StatusReason.PORT_IN_USE)) {
            assertEquals(ErrorAction.TRY_AGAIN, serverState(reason).errorAction)
        }
        // Port in use keeps its own words (server-port), never the amber notice.
        assertNull(serverState(StatusReason.PORT_IN_USE).failedModel)
        // Follows server-failed: no Backend row any more; the rows (each saying why) are the box, and the line says none could load.
        assertTrue(serverState(StatusReason.LOAD_FAILED).showModelBox)
        assertEquals(HeroLine.NONE_LOADED, serverState(StatusReason.LOAD_FAILED).hero)
    }

    private fun line(id: String, state: EntryState, needed: Long? = null) =
        ModelLine(id, EntryKind.CHAT, state, null, null, needed, keepLoaded = true)

    @Test
    fun aFailedModelBesideAReadyOneIsAnAmberNoticeWithTryAgain() {
        val models = listOf(line("a", EntryState.READY), line("b", EntryState.FAILED, needed = 5L))
        val c = ControlsPolicy.compute(ControlsState(ServerStatusSnapshot(StatusReason.RUNNING, "d", reading, models), PendingAction.NONE, true, true, emptySet(), models = models))
        assertEquals("b", c.failedModel?.id)
        assertEquals(ServerStatus.READY, c.kind)
        assertNull(c.errorAction)
        // Nothing serves: the failure is the red notice, not the amber one.
        val none = listOf(line("a", EntryState.FAILED), line("b", EntryState.FAILED))
        val bad = ControlsPolicy.compute(ControlsState(ServerStatusSnapshot(StatusReason.LOAD_FAILED, "d", null, none), PendingAction.NONE, true, true, emptySet(), models = none))
        assertNull(bad.failedModel)
        assertEquals(ErrorAction.TRY_AGAIN, bad.errorAction)
    }

    @Test
    fun aKeptModelAfterARejectedFileIsReadyWithAnAmberNoticeAndNoAction() {
        val c = serverState(StatusReason.UNSUPPORTED_MODEL_KEPT, context = reading)
        assertTrue(c.keptNotice)
        assertNull(c.errorAction)
        assertFalse(serverState(StatusReason.RUNNING, context = reading).keptNotice)
    }

    @Test
    fun whileASizeIsTriedTheTestsSayWaitForItAndTheProbeHasNoLineOfItsOwn() {
        val c = state(ServerStatus.READY, busy = setOf(BusyTask.PROBE_CONTEXT))
        assertEquals(OffReason.WAIT_FOR_PROBE, c.testsReason)
        assertNull(c.probeReason)
    }

    @Test
    fun whileATestRunsTheProbeSaysWaitForItAndTheTestsHaveNoLine() {
        for (task in ControlsPolicy.TESTS) {
            val c = state(ServerStatus.READY, busy = setOf(task))
            assertEquals(task.name, OffReason.WAIT_FOR_TEST, c.probeReason)
            assertNull(task.name, c.testsReason)
        }
    }

    @Test
    fun withTheServerNotReadyOneLineAboveTheTestsSpeaksForBoth() {
        for (busy in listOf(emptySet(), setOf(BusyTask.TEST_INFERENCE), setOf(BusyTask.PROBE_CONTEXT))) {
            for (kind in listOf(ServerStatus.OFF, ServerStatus.STARTING, ServerStatus.ERROR)) {
                val c = state(kind, busy = busy)
                assertEquals("$kind $busy", OffReason.START_SERVER_FIRST, c.testsReason)
                assertNull("$kind $busy", c.probeReason)
            }
        }
        assertNull(state(ServerStatus.READY, pending = PendingAction.STOP, busy = setOf(BusyTask.TEST_LOAD)).probeReason)
    }

    @Test
    fun readyAndIdleHasNoReasonLine() {
        val c = state(ServerStatus.READY)
        assertNull(c.testsReason)
        assertNull(c.probeReason)
    }
}

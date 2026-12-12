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
    private fun line(shown: ServerStatus, reason: StatusReason, context: ContextReading? = null, model: Boolean = true) =
        ControlsPolicy.statusLine(shown, ServerStatusSnapshot(reason, "detail", context), model)

    @Test
    fun theStatusLineIsTheDetailExceptForAnErrorWhoseNoticeCarriesIt() {
        assertEquals(StatusLine.DETAIL, line(ServerStatus.READY, StatusReason.RUNNING, reading))
        assertEquals(StatusLine.DETAIL, line(ServerStatus.STARTING, StatusReason.RESTARTING_FOR_NETWORK, reading))
        assertEquals(StatusLine.DETAIL, line(ServerStatus.READY, StatusReason.UNSUPPORTED_MODEL_KEPT, reading))
        assertEquals(StatusLine.NONE, line(ServerStatus.ERROR, StatusReason.LOAD_FAILED))
        assertEquals(StatusLine.NONE, line(ServerStatus.ERROR, StatusReason.PORT_IN_USE))
    }

    @Test
    fun portInUseWithTheModelKeptSaysWhatStillHolds() {
        assertEquals(StatusLine.PORT_MODEL_KEPT, line(ServerStatus.ERROR, StatusReason.PORT_IN_USE, reading))
    }

    @Test
    fun theNoModelLineGoesOnceAModelIsSelected() {
        assertEquals(StatusLine.DETAIL, line(ServerStatus.OFF, StatusReason.NO_MODEL, model = false))
        assertEquals(StatusLine.NONE, line(ServerStatus.OFF, StatusReason.NO_MODEL, model = true))
        assertEquals(StatusLine.DETAIL, line(ServerStatus.OFF, StatusReason.STOPPED, model = true))
    }

    @Test
    fun aPendingActionThatChangesTheKindHidesTheLine() {
        assertEquals(StatusLine.NONE, line(ServerStatus.STARTING, StatusReason.NO_MODEL, model = false))
        assertEquals(StatusLine.NONE, line(ServerStatus.OFF, StatusReason.PORT_IN_USE, reading))
    }
}

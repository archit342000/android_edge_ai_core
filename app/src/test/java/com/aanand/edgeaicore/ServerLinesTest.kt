package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The copying lines went with the Server tab's copying state (AEAC-62, following the screen `server-off`: copying is on the Models tab). */
class ServerLinesTest {
    private val reading = ContextReading("gemma", 4096, false, 2048, 2048)

    private fun m(id: String, state: EntryState, needed: Long? = null, kept: Boolean = true) =
        ModelLine(id, EntryKind.CHAT, state, null, null, needed, keepLoaded = kept)
    private val ready2 = listOf(m("a", EntryState.READY), m("b", EntryState.READY))

    private fun line(
        shown: ServerStatus, reason: StatusReason, context: ContextReading? = null, model: Boolean = true,
        models: List<ModelLine> = emptyList(),
    ) = ServerLines.hero(shown, ServerStatusSnapshot(reason, "detail", context), model, models)

    /** Follows `server`: the count replaces "Running on GPU" and the single model; `server-failed` and `server-port` say it for several models. */
    @Test
    fun theHeroLineFollowsTheState() {
        assertEquals(HeroLine.MODELS, line(ServerStatus.READY, StatusReason.RUNNING, reading, models = ready2))
        assertEquals(HeroLine.NONE, line(ServerStatus.READY, StatusReason.RUNNING, reading))
        assertEquals(HeroLine.STEP, line(ServerStatus.STARTING, StatusReason.RESTARTING_FOR_NETWORK, reading))
        assertEquals(HeroLine.NONE_LOADED, line(ServerStatus.ERROR, StatusReason.LOAD_FAILED))
        assertEquals(HeroLine.NONE_LOADED, line(ServerStatus.ERROR, StatusReason.MODEL_MISSING))
        assertEquals(HeroLine.NONE, line(ServerStatus.ERROR, StatusReason.MODEL_MISSING, model = false))
        assertEquals(HeroLine.PORT_MODELS_KEPT, line(ServerStatus.ERROR, StatusReason.PORT_IN_USE, reading))
        assertEquals(HeroLine.PORT_MODELS_KEPT, line(ServerStatus.ERROR, StatusReason.PORT_IN_USE, models = ready2))
        assertEquals(HeroLine.NONE, line(ServerStatus.ERROR, StatusReason.PORT_IN_USE))
    }

    @Test
    fun theCountLinesFollowWhatIsReadyLoadingOrFailed() {
        assertEquals(ModelCount(CountLine.ALL_READY, 2, 0, 2), ServerLines.count(ready2))
        assertEquals(ModelCount(CountLine.ALL_READY, 1, 0, 1), ServerLines.count(listOf(m("a", EntryState.READY))))
        assertEquals(ModelCount(CountLine.SOME_LOADING, 1, 1, 2), ServerLines.count(listOf(m("a", EntryState.READY), m("b", EntryState.LOADING))))
        assertEquals(ModelCount(CountLine.SOME_FAILED, 1, 0, 2), ServerLines.count(listOf(m("a", EntryState.READY), m("b", EntryState.FAILED))))
        assertEquals(CountLine.SOME_LOADING, ServerLines.count(listOf(m("a", EntryState.READY), m("b", EntryState.LOADING), m("c", EntryState.FAILED)))?.line)
        // A model added while the server is Ready is not ready yet: "1 of 2".
        assertEquals(ModelCount(CountLine.SOME_FAILED, 1, 0, 2), ServerLines.count(listOf(m("a", EntryState.READY), m("b", EntryState.UNLOADED))))
        assertEquals(null, ServerLines.count(listOf(m("a", EntryState.LOADING), m("b", EntryState.FAILED))))
    }

    @Test
    fun aRowSaysWhereItsModelStands() {
        assertEquals(ServerRowState.READY_ON, ServerLines.rowState(m("a", EntryState.READY), ServerStatus.READY))
        assertEquals(ServerRowState.LOADING_ON, ServerLines.rowState(m("a", EntryState.LOADING), ServerStatus.STARTING))
        assertEquals(ServerRowState.WAITING, ServerLines.rowState(m("a", EntryState.UNLOADED), ServerStatus.STARTING))
        assertEquals(ServerRowState.LOADS_ON_START, ServerLines.rowState(m("a", EntryState.UNLOADED), ServerStatus.OFF))
        assertEquals(ServerRowState.NOT_LOADED, ServerLines.rowState(m("a", EntryState.UNLOADED), ServerStatus.READY))
        assertEquals(ServerRowState.NOT_ENOUGH_MEMORY, ServerLines.rowState(m("a", EntryState.FAILED, needed = 9L), ServerStatus.ERROR))
        assertEquals(ServerRowState.FAILED_ON, ServerLines.rowState(m("a", EntryState.FAILED), ServerStatus.ERROR))
    }

    @Test
    fun theBoxListsOnlyModelsKeptLoadedFromTheRegistryWhileOffAndFromTheStatusOtherwise() {
        val registry = listOf(m("a", EntryState.UNLOADED), m("b", EntryState.UNLOADED, kept = false))
        assertEquals(listOf("a"), ServerLines.kept(ServerStatusSnapshot.OFF, registry).map { it.id })
        val live = ServerStatusSnapshot(StatusReason.RUNNING, "d", null, ready2 + m("c", EntryState.READY, kept = false))
        assertEquals(listOf("a", "b"), ServerLines.kept(live, registry).map { it.id })
        assertEquals(listOf("a"), ServerLines.kept(ServerStatusSnapshot(StatusReason.LOADING_MODEL, "d"), registry).map { it.id })
    }

    @Test
    fun aFailedModelBesideAReadyOneIsNamedOnlyWhileTheServerIsReady() {
        val models = listOf(m("a", EntryState.READY), m("b", EntryState.FAILED))
        assertEquals("b", ServerLines.failedModel(ServerStatus.READY, models)?.id)
        assertEquals(null, ServerLines.failedModel(ServerStatus.ERROR, models))
        assertEquals(null, ServerLines.failedModel(ServerStatus.READY, listOf(m("b", EntryState.FAILED))))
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
        fun run(shown: ServerStatus, reason: StatusReason, model: Boolean = true, net: Boolean = false) =
            ServerLines.run(shown, ServerStatusSnapshot(reason, "d"), model, net)
        assertEquals(RunLine.ADD_MODEL_FIRST, run(ServerStatus.OFF, StatusReason.NO_MODEL, model = false))
        assertEquals(RunLine.STARTING, run(ServerStatus.STARTING, StatusReason.LOADING_MODEL))
        assertEquals(RunLine.RESTARTING, run(ServerStatus.STARTING, StatusReason.RESTARTING_FOR_NETWORK))
        assertEquals(RunLine.PHONE_AND_NETWORK, run(ServerStatus.READY, StatusReason.RUNNING, net = true))
        assertEquals(RunLine.PHONE_ONLY, run(ServerStatus.READY, StatusReason.RUNNING))
    }

    private fun failed(id: String, memory: Boolean, reason: String = "r") =
        ModelLine(id, EntryKind.CHAT, EntryState.FAILED, reason, null, if (memory) 5L else null, keepLoaded = true)

    /** Follows `server-failed` and `server-partfail`. */
    @Test
    fun severalFailuresSayOneSharedReasonOrPointToTheRows() {
        val ok = m("ok", EntryState.READY)
        val e = ServerStatus.ERROR; val r = ServerStatus.READY
        assertEquals(FailureWords.NONE_MEMORY, ServerLines.failureWords(e, StatusReason.LOAD_FAILED, listOf(failed("a", true), failed("b", true))))
        assertEquals(FailureWords.NONE_OTHER, ServerLines.failureWords(e, StatusReason.LOAD_FAILED, listOf(failed("a", false), failed("b", false))))
        assertEquals(FailureWords.NONE_DIFFER, ServerLines.failureWords(e, StatusReason.LOAD_FAILED, listOf(failed("a", true), failed("b", false))))
        assertEquals(FailureWords.NONE_DIFFER, ServerLines.failureWords(e, StatusReason.LOAD_FAILED, listOf(failed("a", false, "x"), failed("b", false, "y"))))
        // A single failure with nothing serving, a file fault and a taken port keep the service's own line.
        assertEquals(null, ServerLines.failureWords(e, StatusReason.LOAD_FAILED, listOf(failed("a", true))))
        assertEquals(null, ServerLines.failureWords(e, StatusReason.MODEL_MISSING, listOf(failed("a", true), failed("b", true))))
        assertEquals(null, ServerLines.failureWords(e, StatusReason.PORT_IN_USE, listOf(ok)))
        // While another model serves: one keeps "<id> couldn't load", several share a reason or point to the rows.
        assertEquals(FailureWords.ONE_MEMORY, ServerLines.failureWords(r, StatusReason.RUNNING, listOf(ok, failed("a", true))))
        assertEquals(FailureWords.ONE_OTHER, ServerLines.failureWords(r, StatusReason.RUNNING, listOf(ok, failed("a", false))))
        assertEquals(FailureWords.SOME_MEMORY, ServerLines.failureWords(r, StatusReason.RUNNING, listOf(ok, failed("a", true), failed("b", true))))
        assertEquals(FailureWords.SOME_DIFFER, ServerLines.failureWords(r, StatusReason.RUNNING, listOf(ok, failed("a", true), failed("b", false))))
        assertEquals(null, ServerLines.failureWords(r, StatusReason.RUNNING, listOf(ok)))
        // Not a load failure with nothing serving; failed while the shown kind is not Ready; no stored reason; a model not kept.
        assertEquals(null, ServerLines.failureWords(e, StatusReason.PORT_IN_USE, listOf(failed("a", true), failed("b", true))))
        assertEquals(null, ServerLines.failureWords(e, StatusReason.RUNNING, listOf(ok, failed("a", true))))
        val noReason = ModelLine("n", EntryKind.CHAT, EntryState.FAILED, null, null, null, keepLoaded = true)
        assertEquals(FailureWords.NONE_DIFFER, ServerLines.failureWords(e, StatusReason.LOAD_FAILED, listOf(noReason, noReason.copy(id = "m"))))
    }
}

package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which model Tests and logs tests, which tests show, which are off and why (hand-off screens `tests`, `tests-embedding`, `tests-pick`). */
class TestsPolicyTest {
    private fun entry(id: String, kind: EntryKind = EntryKind.CHAT, state: EntryState = EntryState.READY, inputs: InputModes = InputModes()) =
        ModelEntry(id = id, kind = kind, path = "/files/$id", sizeBytes = 1_000, inputs = inputs, state = state)

    private val chat = entry("gemma", inputs = InputModes(image = true, audio = true))
    private val small = entry("qwen", state = EntryState.UNLOADED)
    private val embedding = entry("embed", EntryKind.EMBEDDING, inputs = InputModes(image = true, audio = true))
    private val all = listOf(chat, small, embedding)

    private fun controls(model: ModelEntry?, entries: List<ModelEntry> = all, busy: Set<BusyTask> = emptySet(), kind: ServerStatus = ServerStatus.READY) =
        ControlsPolicy.compute(
            ControlsState(
                ServerStatusSnapshot(StatusReason.entries.first { it.kind == kind }, "detail"), PendingAction.NONE, true, true, busy,
                testModel = TestsPolicy.model(entries, model),
            )
        )

    @Test
    fun theStoredChoiceWinsWhileItIsListed() {
        assertEquals("qwen", TestsPolicy.choose(all, "qwen")?.id)
    }

    @Test
    fun aGoneChoiceFallsBackToTheFirstReadyChatModelThenAnyReadyThenTheFirst() {
        assertEquals("gemma", TestsPolicy.choose(all, "removed")?.id)
        assertEquals("embed", TestsPolicy.choose(listOf(small, embedding), null)?.id)
        assertEquals("qwen", TestsPolicy.choose(listOf(small), null)?.id)
        assertNull(TestsPolicy.choose(emptyList(), "x"))
    }

    @Test
    fun anOptionEndsInReadyLoadingOrNotLoaded() {
        assertEquals(OptionState.READY, TestsPolicy.optionState(EntryState.READY))
        assertEquals(OptionState.LOADING, TestsPolicy.optionState(EntryState.LOADING))
        assertEquals(OptionState.NOT_LOADED, TestsPolicy.optionState(EntryState.UNLOADED))
        assertEquals(OptionState.NOT_LOADED, TestsPolicy.optionState(EntryState.FAILED))
    }

    @Test
    fun theProbeTargetIsTheFirstReadyChatModel() {
        val second = entry("second")
        val list = listOf(chat, second, embedding)
        assertTrue(TestsPolicy.model(list, chat)!!.probeTarget)
        assertFalse(TestsPolicy.model(list, second)!!.probeTarget)
        assertFalse(TestsPolicy.model(list, embedding)!!.probeTarget)
    }

    @Test
    fun aChatModelWithEveryInputHasAllSixChatTestsAndTrySize() {
        val c = controls(chat)
        assertFalse(c.embeddingTests)
        assertTrue(c.probeShown)
        for (task in TestsPolicy.CHAT_TESTS) assertTrue(task.name, c.tests.getValue(task).enabled)
        assertTrue(c.tests.getValue(BusyTask.PROBE_CONTEXT).enabled)
        assertNull(c.testsReason)
        assertNull(c.probeReason)
    }

    @Test
    fun aTextOnlyChatModelSwitchesVisionAndAudioOffAndSaysWhy() {
        val c = controls(entry("text"))
        assertFalse(c.tests.getValue(BusyTask.TEST_VISION).enabled)
        assertFalse(c.tests.getValue(BusyTask.TEST_AUDIO).enabled)
        assertTrue(c.tests.getValue(BusyTask.TEST_INFERENCE).enabled)
        assertTrue(c.tests.getValue(BusyTask.TEST_HEALTH).enabled)
        assertEquals(OffReason.TEXT_ONLY, c.testsReason)
    }

    @Test
    fun theReasonNamesWhatTheModelTakes() {
        assertEquals(OffReason.TEXT_AND_IMAGES, controls(entry("a", inputs = InputModes(image = true))).testsReason)
        assertEquals(OffReason.TEXT_AND_SOUND, controls(entry("a", inputs = InputModes(audio = true))).testsReason)
    }

    @Test
    fun anEmbeddingModelShowsItsOwnGridWithoutTrySize() {
        val c = controls(embedding)
        assertTrue(c.embeddingTests)
        assertFalse(c.probeShown)
        for (task in TestsPolicy.EMBEDDING_TESTS) assertTrue(task.name, c.tests.getValue(task).enabled)
        assertFalse(c.tests.getValue(BusyTask.TEST_INFERENCE).enabled)
        assertFalse(c.tests.getValue(BusyTask.PROBE_CONTEXT).enabled)
        assertNull(c.testsReason)
    }

    @Test
    fun aTextOnlyEmbeddingModelCannotEmbedImagesOrAudio() {
        val c = controls(entry("e", EntryKind.EMBEDDING))
        assertTrue(c.tests.getValue(BusyTask.TEST_EMBED_TEXT).enabled)
        assertFalse(c.tests.getValue(BusyTask.TEST_EMBED_IMAGE).enabled)
        assertFalse(c.tests.getValue(BusyTask.TEST_EMBED_AUDIO).enabled)
        assertTrue(c.tests.getValue(BusyTask.TEST_LIST_MODELS).enabled)
        assertEquals(OffReason.TEXT_ONLY, c.testsReason)
    }

    @Test
    fun aModelThatIsNotLoadedCanBeChosenAndItsTestsAreOffWithTheReason() {
        for (model in listOf(small, entry("e", EntryKind.EMBEDDING, EntryState.LOADING), entry("f", state = EntryState.FAILED))) {
            val c = controls(model, all + model)
            assertTrue(model.id, TestsPolicy.CHAT_TESTS.plus(TestsPolicy.EMBEDDING_TESTS).none { c.tests.getValue(it).enabled })
            assertFalse(c.tests.getValue(BusyTask.PROBE_CONTEXT).enabled)
            assertEquals(if (model.state == EntryState.LOADING) OffReason.LOADING_MODEL else OffReason.LOAD_MODEL_FIRST, c.testsReason)
        }
    }

    @Test
    fun theServerBeingOffComesFirst() {
        val c = controls(small, kind = ServerStatus.OFF)
        assertEquals(OffReason.START_SERVER_FIRST, c.testsReason)
        assertTrue(c.tests.values.none { it.enabled })
    }

    @Test
    fun aSizeBeingTriedSwitchesTheTestsOffAndSaysSoBeforeWhatTheModelCannotTake() {
        val c = controls(entry("text"), busy = setOf(BusyTask.PROBE_CONTEXT))
        assertEquals(OffReason.WAIT_FOR_PROBE, c.testsReason)
        assertTrue(c.tests.getValue(BusyTask.PROBE_CONTEXT).busy)
        assertTrue(TestsPolicy.CHAT_TESTS.none { c.tests.getValue(it).enabled })
    }

    @Test
    fun aRunningEmbeddingTestMakesTrySizeWaitAndShowsTheScreenBusy() {
        val chatWithEmbedding = controls(chat, busy = setOf(BusyTask.TEST_EMBED_TEXT))
        assertFalse(chatWithEmbedding.tests.getValue(BusyTask.PROBE_CONTEXT).enabled)
        assertTrue(chatWithEmbedding.working)
        assertEquals(OffReason.WAIT_FOR_TEST, chatWithEmbedding.probeReason)
    }

    @Test
    fun trySizeWorksOnTheFirstReadyChatModelOnly() {
        val second = entry("second")
        val c = controls(second, listOf(chat, second))
        assertFalse(c.tests.getValue(BusyTask.PROBE_CONTEXT).enabled)
        assertEquals(OffReason.PROBE_FIRST_CHAT_ONLY, c.probeReason)
        assertTrue(c.tests.getValue(BusyTask.TEST_INFERENCE).enabled)
    }

    @Test
    fun onlyOneAudioTestRunsAtATime() {
        val recording = controls(embedding, busy = setOf(BusyTask.TEST_EMBED_AUDIO))
        assertTrue(recording.tests.getValue(BusyTask.TEST_EMBED_AUDIO).busy)
        val chatRecording = controls(chat, busy = setOf(BusyTask.TEST_EMBED_AUDIO))
        assertFalse(chatRecording.tests.getValue(BusyTask.TEST_AUDIO).enabled)
    }

    @Test
    fun withNoModelKnownEveryTestFollowsTheServerAsBefore() {
        val c = ControlsPolicy.compute(ControlsState(ServerStatusSnapshot(StatusReason.entries.first { it.kind == ServerStatus.READY }, "d"), PendingAction.NONE, true, true, emptySet()))
        assertTrue(c.tests.values.all { it.enabled })
        assertTrue(c.probeShown)
        assertFalse(c.embeddingTests)
    }

    @Test
    fun eachAudioTestHasItsOwnRecordingLength() {
        assertEquals(5, TestsPolicy.audioSeconds(embedding = false))
        assertEquals(3, TestsPolicy.audioSeconds(embedding = true))
    }

    @Test
    fun theWorkingDotsStayOffTheReadingScreen() {
        fun dots(reading: Boolean, busy: Set<BusyTask>, kind: ServerStatus = ServerStatus.READY) = ControlsPolicy.compute(
            ControlsState(ServerStatusSnapshot(StatusReason.entries.first { it.kind == kind }, "d"), PendingAction.NONE, true, true, busy, readingScreen = reading)
        )
        assertTrue(dots(false, setOf(BusyTask.TEST_INFERENCE)).workingDots)
        assertFalse(dots(true, setOf(BusyTask.TEST_INFERENCE)).workingDots)
        assertTrue(dots(true, setOf(BusyTask.TEST_INFERENCE)).working)
        assertTrue(dots(false, emptySet(), ServerStatus.STARTING).workingDots)
        assertFalse(dots(false, emptySet()).workingDots)
    }
}

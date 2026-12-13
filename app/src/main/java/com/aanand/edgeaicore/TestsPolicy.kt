package com.aanand.edgeaicore

/**
 * The model Tests and logs runs its tests against, as the policy sees it: what it is, where it stands and what it takes.
 * [probeTarget] is true when the service's context probe would try this model (the first ready chat model).
 */
data class TestModel(val id: String, val kind: EntryKind, val state: EntryState, val inputs: InputModes, val probeTarget: Boolean)

/**
 * Which model Tests and logs tests, which tests that model's kind has, which of them the model can take and why the rest are off
 * (hand-off screens `tests`, `tests-embedding`, `tests-pick`). Plain Kotlin; [ControlsPolicy] turns it into control states.
 */
object TestsPolicy {
    /** How long Test audio records, and Embed audio: the recorder and the microphone card both read these. */
    const val CHAT_AUDIO_SECONDS = 5
    const val EMBED_AUDIO_SECONDS = 3

    /** The seconds the recording for [embedding] (Embed audio) or for the chat test lasts. */
    fun audioSeconds(embedding: Boolean): Int = if (embedding) EMBED_AUDIO_SECONDS else CHAT_AUDIO_SECONDS

    /** The chat model's six tests, in the order of the grid. */
    val CHAT_TESTS = listOf(
        BusyTask.TEST_INFERENCE, BusyTask.TEST_MULTI_TURN, BusyTask.TEST_VISION, BusyTask.TEST_AUDIO, BusyTask.TEST_HEALTH, BusyTask.TEST_LOAD,
    )

    /** The embedding model's six tests, in the order of its grid (Check health and Check load are the same tasks as the chat model's). */
    val EMBEDDING_TESTS = listOf(
        BusyTask.TEST_EMBED_TEXT, BusyTask.TEST_EMBED_IMAGE, BusyTask.TEST_EMBED_AUDIO, BusyTask.TEST_HEALTH, BusyTask.TEST_LOAD, BusyTask.TEST_LIST_MODELS,
    )

    /**
     * The model to test: the one stored if it is still listed, else the first ready chat model, else the first ready model, else the
     * first listed, else none. A stored choice that is gone is not written over here: it simply stops applying.
     */
    fun choose(entries: List<ModelEntry>, storedId: String?): ModelEntry? =
        entries.firstOrNull { it.id == storedId }
            ?: entries.firstOrNull { it.kind == EntryKind.CHAT && it.state == EntryState.READY }
            ?: entries.firstOrNull { it.state == EntryState.READY }
            ?: entries.firstOrNull()

    /** [chosen] as the policy sees it among [entries]; null for none. */
    fun model(entries: List<ModelEntry>, chosen: ModelEntry?): TestModel? = chosen?.let { entry ->
        val target = entries.firstOrNull { it.kind == EntryKind.CHAT && it.state == EntryState.READY }
        TestModel(entry.id, entry.kind, entry.state, entry.inputs, probeTarget = target != null && target.id == entry.id)
    }

    /** The state an option of the drop-down ends in: a failed model is not loaded. */
    fun optionState(state: EntryState): OptionState = when (state) {
        EntryState.READY -> OptionState.READY
        EntryState.LOADING -> OptionState.LOADING
        EntryState.UNLOADED, EntryState.FAILED -> OptionState.NOT_LOADED
    }

    /** The tests the grid of [kind] shows. */
    fun testsOf(kind: EntryKind): List<BusyTask> = if (kind == EntryKind.EMBEDDING) EMBEDDING_TESTS else CHAT_TESTS

    /**
     * Whether [model] can take [task]: the test is in its kind's grid and the input it sends is one the model accepts. With no model
     * (nothing is known) every test counts as takeable, as before the model choice existed.
     */
    fun canTake(model: TestModel?, task: BusyTask): Boolean {
        if (model == null) return true
        if (task !in testsOf(model.kind)) return false
        return when (task) {
            BusyTask.TEST_VISION, BusyTask.TEST_EMBED_IMAGE -> model.inputs.image
            BusyTask.TEST_AUDIO, BusyTask.TEST_EMBED_AUDIO -> model.inputs.audio
            else -> true
        }
    }

    /** The line above the grid for what [model] cannot take, or null when it takes everything its kind has. */
    fun limitReason(model: TestModel?): OffReason? {
        if (model == null) return null
        return when {
            !model.inputs.image && !model.inputs.audio -> OffReason.TEXT_ONLY
            !model.inputs.audio -> OffReason.TEXT_AND_IMAGES
            !model.inputs.image -> OffReason.TEXT_AND_SOUND
            else -> null
        }
    }
}

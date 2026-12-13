package com.aanand.edgeaicore

/** What the person asked for that the service has not answered yet. */
enum class PendingAction { NONE, START, STOP }

/** Work started from the UI that keeps its control busy until it ends. */
enum class BusyTask {
    TEST_INFERENCE, TEST_VISION, TEST_AUDIO, TEST_MULTI_TURN, TEST_HEALTH, TEST_LOAD, PROBE_CONTEXT, BACKUP, RESTORE,
    /** The embedding model's own tests (AEAC-65). */
    TEST_EMBED_TEXT, TEST_EMBED_IMAGE, TEST_EMBED_AUDIO, TEST_LIST_MODELS,
}

/** Why a control is switched off, when the person can change it (rule book 7.1). */
enum class OffReason {
    ADD_MODEL_FIRST, START_SERVER_FIRST, GENERATE_TOKEN_FIRST, WAIT_FOR_PROBE, WAIT_FOR_TEST,
    /** The model to test is added but not loaded. */
    LOAD_MODEL_FIRST,
    /** The model to test is loading now. */
    LOADING_MODEL,
    /** What the model to test cannot take (hand-off screen tests-embedding). */
    TEXT_ONLY, TEXT_AND_IMAGES, TEXT_AND_SOUND,
    /** Try this size works on the first chat model only (the service probes that one). */
    PROBE_FIRST_CHAT_ONLY,
}

/**
 * What pressing a generate button does: [GENERATE] makes the first token; [REPLACE] ends the one there for a new one, so it asks
 * first (rule book 7.11: only what cannot be undone asks).
 */
enum class TokenAction { GENERATE, REPLACE }

/** The one action of the error strip. */
enum class ErrorAction { TRY_AGAIN, ADD_MODEL }

/** Everything the activity's controls depend on. */
data class ControlsState(
    val status: ServerStatusSnapshot,
    val pending: PendingAction,
    val modelSelected: Boolean,
    val tokenExists: Boolean,
    val busy: Set<BusyTask>,
    /** The stored Allow other devices setting. */
    val allowNetwork: Boolean = false,
    /** A model was added since the status that failed: its action is Try again, not Add model. */
    val replacedSinceFailure: Boolean = false,
    /** The models kept loaded with their states ([ServerLines.kept]). */
    val models: List<ModelLine> = emptyList(),
    /** The model the tests run against ([TestsPolicy.model]); null keeps every diagnostics test on while the server is ready. */
    val testModel: TestModel? = null,
    /** Tests and logs is open: the tab is a reading screen, whose status line has the pulsing light but no working dots (hand-off `tests-trying`). */
    val readingScreen: Boolean = false,
)

/** One pressable control: whether it can be pressed, and whether it is showing its busy state. */
data class ControlState(val enabled: Boolean, val busy: Boolean = false)

/** What every control shows. `MainActivity.render` computes it once and hands it to each tab; nothing else sets these. */
data class Controls(
    val kind: ServerStatus,
    val switchChecked: Boolean,
    val switchEnabled: Boolean,
    val switchReason: OffReason?,
    val tests: Map<BusyTask, ControlState>,
    /** Which grid shows: the embedding model's tests, or the chat tests. */
    val embeddingTests: Boolean,
    /** Whether Try this size shows (a chat model, or none known). */
    val probeShown: Boolean,
    /** The one line above the tests; with the server off or a size being tried it speaks for the probe too. */
    val testsReason: OffReason?,
    /** The line above trying a size, only while a test keeps it waiting (the other tests stay usable then). */
    val probeReason: OffReason?,
    val copyToken: ControlState,
    val deleteToken: ControlState,
    /** With a token: the secret box, Copy, Generate and Delete show; without one, the none-yet block shows instead. */
    val tokenControlsShown: Boolean,
    /** Why Back up is off (no token yet), shown under the backup buttons; null when it is on. */
    val tokenReason: OffReason?,
    val backup: ControlState,
    val restore: ControlState,
    val working: Boolean,
    /** Whether the three working dots show beside the light: while [working], except on the reading screen. */
    val workingDots: Boolean,
    val errorAction: ErrorAction?,
    /** The line under the headline (`ServerLines.hero`) and the second line of Run server (`ServerLines.run`). */
    val hero: HeroLine,
    val run: RunLine,
    /** No model: Add model (which opens the Models tab) is the one Main button in the top block, and the model box is not shown. */
    val addModelAsMain: Boolean,
    val showModelBox: Boolean,
    /** The kept model whose failure the amber notice names while another serves (with Try again); null when none failed. */
    val failedModel: ModelLine?,
    /** False while the server restarts for the network setting: the switch waits in the off look. */
    val networkEnabled: Boolean,
    /** An amber notice with no action: a file was rejected and the model that was running still runs. */
    val keptNotice: Boolean,
)

/** Decides every control's state from [ControlsState]. Plain Kotlin, no Android calls. */
object ControlsPolicy {
    /** The failures a different file fixes. */
    private val FILE_FAULTS = setOf(StatusReason.MODEL_MISSING, StatusReason.UNSUPPORTED_MODEL)

    /** What the generate button does: with a token there, a new one ends the old (it asks first); with none, it just makes one. */
    fun tokenAction(tokenExists: Boolean): TokenAction = if (tokenExists) TokenAction.REPLACE else TokenAction.GENERATE

    /** Every diagnostics test: the six chat tests and the embedding model's own four (Check health and Check load are shared). */
    val TESTS = (TestsPolicy.CHAT_TESTS + TestsPolicy.EMBEDDING_TESTS).distinct()

    fun compute(state: ControlsState): Controls {
        val kind = when (state.pending) {
            PendingAction.START -> ServerStatus.STARTING
            PendingAction.STOP -> ServerStatus.OFF
            PendingAction.NONE -> state.status.kind
        }
        val offOrError = kind == ServerStatus.OFF || kind == ServerStatus.ERROR
        val switchEnabled = kind == ServerStatus.READY || (offOrError && state.modelSelected)
        val switchReason = when {
            !offOrError || switchEnabled -> null
            else -> OffReason.ADD_MODEL_FIRST
        }
        val ready = kind == ServerStatus.READY
        val testBusy = TESTS.any { it in state.busy }
        val probeBusy = BusyTask.PROBE_CONTEXT in state.busy
        val model = state.testModel
        val audioBusy = BusyTask.TEST_AUDIO in state.busy || BusyTask.TEST_EMBED_AUDIO in state.busy
        val modelLoaded = model == null || model.state == EntryState.READY
        val probeOnModel = model == null || (model.kind == EntryKind.CHAT && model.probeTarget)
        return Controls(
            kind = kind,
            switchChecked = kind == ServerStatus.STARTING || ready,
            switchEnabled = switchEnabled,
            switchReason = switchReason,
            // The probe is refused while a request runs, so it waits for every test; and it empties the engine, so they wait for it.
            tests = TESTS.associateWith {
                val audio = it == BusyTask.TEST_AUDIO || it == BusyTask.TEST_EMBED_AUDIO
                ControlState(
                    enabled = ready && modelLoaded && TestsPolicy.canTake(model, it) && !probeBusy && it !in state.busy && !(audio && audioBusy),
                    busy = it in state.busy,
                )
            } + (BusyTask.PROBE_CONTEXT to ControlState(enabled = ready && modelLoaded && probeOnModel && !probeBusy && !testBusy, busy = probeBusy)),
            embeddingTests = model?.kind == EntryKind.EMBEDDING,
            probeShown = model == null || model.kind == EntryKind.CHAT,
            testsReason = when {
                !ready -> OffReason.START_SERVER_FIRST
                !modelLoaded -> if (model?.state == EntryState.LOADING) OffReason.LOADING_MODEL else OffReason.LOAD_MODEL_FIRST
                probeBusy -> OffReason.WAIT_FOR_PROBE
                else -> TestsPolicy.limitReason(model)
            },
            probeReason = when {
                ready && modelLoaded && !probeOnModel && !probeBusy -> OffReason.PROBE_FIRST_CHAT_ONLY
                ready && testBusy && !probeBusy -> OffReason.WAIT_FOR_TEST
                else -> null
            },
            copyToken = ControlState(enabled = state.tokenExists),
            deleteToken = ControlState(enabled = state.tokenExists),
            tokenControlsShown = state.tokenExists,
            tokenReason = if (state.tokenExists) null else OffReason.GENERATE_TOKEN_FIRST,
            backup = ControlState(enabled = state.tokenExists && BusyTask.BACKUP !in state.busy, busy = BusyTask.BACKUP in state.busy),
            restore = ControlState(enabled = BusyTask.RESTORE !in state.busy, busy = BusyTask.RESTORE in state.busy),
            working = kind == ServerStatus.STARTING || testBusy || probeBusy,
            workingDots = (kind == ServerStatus.STARTING || testBusy || probeBusy) && !state.readingScreen,
            errorAction = when {
                kind != ServerStatus.ERROR -> null
                !state.modelSelected -> ErrorAction.ADD_MODEL
                // A missing or unusable file is fixed by another model, until one has been added.
                state.status.reason in FILE_FAULTS && !state.replacedSinceFailure -> ErrorAction.ADD_MODEL
                else -> ErrorAction.TRY_AGAIN
            },
            hero = ServerLines.hero(kind, state.status, state.modelSelected, state.models),
            run = ServerLines.run(kind, state.status, state.modelSelected, state.allowNetwork),
            addModelAsMain = !state.modelSelected,
            showModelBox = state.modelSelected,
            failedModel = ServerLines.failedModel(kind, state.models),
            networkEnabled = state.status.reason != StatusReason.RESTARTING_FOR_NETWORK,
            keptNotice = kind == ServerStatus.READY && state.status.reason == StatusReason.UNSUPPORTED_MODEL_KEPT,
        )
    }
}

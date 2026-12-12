package com.aanand.edgeaicore

/** What the person asked for that the service has not answered yet. */
enum class PendingAction { NONE, START, STOP }

/** Work started from the UI that keeps its control busy until it ends. */
enum class BusyTask { MODEL_COPY, TEST_INFERENCE, TEST_VISION, TEST_AUDIO, TEST_MULTI_TURN, TEST_HEALTH, TEST_LOAD, PROBE_CONTEXT, BACKUP, RESTORE }

/** Why a control is switched off, when the person can change it (rule book 7.1). */
enum class OffReason { SELECT_MODEL_FIRST, WAIT_FOR_COPY, START_SERVER_FIRST, GENERATE_TOKEN_FIRST, WAIT_FOR_PROBE, WAIT_FOR_TEST }

/**
 * What pressing a generate button does: [GENERATE] makes the first token; [REPLACE] ends the one there for a new one, so it asks
 * first (rule book 7.11: only what cannot be undone asks).
 */
enum class TokenAction { GENERATE, REPLACE }

/** The one action of the error strip. */
enum class ErrorAction { TRY_AGAIN, SELECT_MODEL }

/** Everything the activity's controls depend on. */
data class ControlsState(
    val status: ServerStatusSnapshot,
    val pending: PendingAction,
    val modelSelected: Boolean,
    val tokenExists: Boolean,
    val busy: Set<BusyTask>,
    /** The stored Allow other devices setting. */
    val allowNetwork: Boolean = false,
    /** A file was picked since the status that failed: its action is Try again, not Select model. */
    val replacedSinceFailure: Boolean = false,
    /** The models kept loaded with their states ([ServerLines.kept]). */
    val models: List<ModelLine> = emptyList(),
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
    /** The one line above the tests; with the server off or a size being tried it speaks for the probe too. */
    val testsReason: OffReason?,
    /** The line above trying a size, only while a test keeps it waiting (the other tests stay usable then). */
    val probeReason: OffReason?,
    val selectModel: ControlState,
    val copyToken: ControlState,
    val deleteToken: ControlState,
    /** With a token: the secret box, Copy, Generate and Delete show; without one, the none-yet block shows instead. */
    val tokenControlsShown: Boolean,
    /** Why Back up is off (no token yet), shown under the backup buttons; null when it is on. */
    val tokenReason: OffReason?,
    val backup: ControlState,
    val restore: ControlState,
    val working: Boolean,
    val errorAction: ErrorAction?,
    /** False while a model copy runs: neither action may start until the file is complete. */
    val errorActionEnabled: Boolean,
    /** The line under the headline (`ServerLines.hero`) and the second line of Run server (`ServerLines.run`). */
    val hero: HeroLine,
    val run: RunLine,
    /** No model and none being copied: Select model is the one Main button in the top block, and the model box is not shown. */
    val selectModelAsMain: Boolean,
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

    /** The six diagnostics tests. */
    val TESTS = listOf(
        BusyTask.TEST_INFERENCE, BusyTask.TEST_MULTI_TURN, BusyTask.TEST_VISION, BusyTask.TEST_AUDIO, BusyTask.TEST_HEALTH, BusyTask.TEST_LOAD,
    )

    fun compute(state: ControlsState): Controls {
        val kind = when (state.pending) {
            PendingAction.START -> ServerStatus.STARTING
            PendingAction.STOP -> ServerStatus.OFF
            PendingAction.NONE -> state.status.kind
        }
        val copying = BusyTask.MODEL_COPY in state.busy
        val offOrError = kind == ServerStatus.OFF || kind == ServerStatus.ERROR
        val switchEnabled = kind == ServerStatus.READY || (offOrError && state.modelSelected && !copying)
        val switchReason = when {
            !offOrError || switchEnabled -> null
            copying -> OffReason.WAIT_FOR_COPY
            else -> OffReason.SELECT_MODEL_FIRST
        }
        val ready = kind == ServerStatus.READY
        val testBusy = TESTS.any { it in state.busy }
        val probeBusy = BusyTask.PROBE_CONTEXT in state.busy
        return Controls(
            kind = kind,
            switchChecked = kind == ServerStatus.STARTING || ready,
            switchEnabled = switchEnabled,
            switchReason = switchReason,
            // The probe is refused while a request runs, so it waits for every test; and it empties the engine, so they wait for it.
            tests = TESTS.associateWith { ControlState(enabled = ready && !probeBusy && it !in state.busy, busy = it in state.busy) } +
                (BusyTask.PROBE_CONTEXT to ControlState(enabled = ready && !probeBusy && !testBusy, busy = probeBusy)),
            testsReason = when {
                !ready -> OffReason.START_SERVER_FIRST
                probeBusy -> OffReason.WAIT_FOR_PROBE
                else -> null
            },
            probeReason = if (ready && testBusy && !probeBusy) OffReason.WAIT_FOR_TEST else null,
            selectModel = ControlState(enabled = !copying, busy = copying),
            copyToken = ControlState(enabled = state.tokenExists),
            deleteToken = ControlState(enabled = state.tokenExists),
            tokenControlsShown = state.tokenExists,
            tokenReason = if (state.tokenExists) null else OffReason.GENERATE_TOKEN_FIRST,
            backup = ControlState(enabled = state.tokenExists && BusyTask.BACKUP !in state.busy, busy = BusyTask.BACKUP in state.busy),
            restore = ControlState(enabled = BusyTask.RESTORE !in state.busy, busy = BusyTask.RESTORE in state.busy),
            working = kind == ServerStatus.STARTING || testBusy || probeBusy || copying,
            errorAction = when {
                kind != ServerStatus.ERROR -> null
                !state.modelSelected -> ErrorAction.SELECT_MODEL
                // A missing or unusable file is fixed by another file, until one has been picked.
                state.status.reason in FILE_FAULTS && !state.replacedSinceFailure -> ErrorAction.SELECT_MODEL
                else -> ErrorAction.TRY_AGAIN
            },
            errorActionEnabled = !copying,
            hero = ServerLines.hero(kind, state.status, state.modelSelected, copying, state.models),
            run = ServerLines.run(kind, state.status, state.modelSelected, copying, state.allowNetwork),
            selectModelAsMain = !state.modelSelected && !copying,
            showModelBox = state.modelSelected || copying,
            failedModel = ServerLines.failedModel(kind, state.models),
            networkEnabled = state.status.reason != StatusReason.RESTARTING_FOR_NETWORK,
            keptNotice = kind == ServerStatus.READY && state.status.reason == StatusReason.UNSUPPORTED_MODEL_KEPT,
        )
    }
}

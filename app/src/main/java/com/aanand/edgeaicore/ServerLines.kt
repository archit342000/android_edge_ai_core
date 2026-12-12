package com.aanand.edgeaicore

/** The line under the headline on the Server tab. Which words each stands for is `ServerTab`'s mapping to strings. */
enum class HeroLine {
    NONE,
    /** "Running on GPU": what the ready model runs on. */
    RUNNING_ON,
    /** "Start the server to let apps use the model.": off with a model. */
    START_TO_USE,
    /** "No model yet. Select one to start the server." */
    NO_MODEL,
    /** "Copying the model…" */
    COPYING,
    /** The service's own step ("Loading gemma…", "Restarting to apply the network setting…"). */
    STEP,
    /** What was tried when the start failed: "gemma-4-e4b.litertlm on NPU". */
    TRIED,
    /** "The model is loaded, but nothing can reach it." */
    PORT_MODEL_KEPT,
}

/** The second line of the Run server row. */
enum class RunLine { SELECT_MODEL_FIRST, WAIT_FOR_COPY, STARTING, RESTARTING, PHONE_ONLY, PHONE_AND_NETWORK }

/** Decides the Server tab's lines and the network switch's rules from the state. Plain Kotlin, no Android calls. */
object ServerLines {

    /**
     * The line under the headline for the [shown] kind (which a pending action may override). A failure's words are in its
     * notice, so the line says what was tried, or for port in use with the model kept what still holds.
     */
    fun hero(shown: ServerStatus, status: ServerStatusSnapshot, modelSelected: Boolean, copying: Boolean): HeroLine = when {
        copying && (shown == ServerStatus.OFF || shown == ServerStatus.ERROR) -> HeroLine.COPYING
        shown != status.kind -> HeroLine.NONE
        status.reason == StatusReason.PORT_IN_USE && status.context != null -> HeroLine.PORT_MODEL_KEPT
        shown == ServerStatus.ERROR -> if (modelSelected) HeroLine.TRIED else HeroLine.NONE
        shown == ServerStatus.OFF -> if (modelSelected) HeroLine.START_TO_USE else HeroLine.NO_MODEL
        shown == ServerStatus.STARTING -> HeroLine.STEP
        else -> if (status.context?.runs != null) HeroLine.RUNNING_ON else HeroLine.NONE
    }

    /** The second line of the Run server row. */
    fun run(
        shown: ServerStatus, status: ServerStatusSnapshot, modelSelected: Boolean, copying: Boolean, allowNetwork: Boolean,
    ): RunLine = when {
        copying && shown != ServerStatus.READY -> RunLine.WAIT_FOR_COPY
        !modelSelected && (shown == ServerStatus.OFF || shown == ServerStatus.ERROR) -> RunLine.SELECT_MODEL_FIRST
        shown == ServerStatus.STARTING ->
            if (status.reason == StatusReason.RESTARTING_FOR_NETWORK) RunLine.RESTARTING else RunLine.STARTING
        shown == ServerStatus.READY && allowNetwork -> RunLine.PHONE_AND_NETWORK
        else -> RunLine.PHONE_ONLY
    }

    /** Whether the network switch only saves the setting: no listener is up to rebind (stopped, stopping, or down after a failure). */
    fun networkSavesOnly(kind: ServerStatus, reason: StatusReason, pending: PendingAction): Boolean = when {
        pending == PendingAction.STOP -> true
        kind == ServerStatus.OFF -> true
        kind == ServerStatus.ERROR -> reason != StatusReason.PORT_IN_USE
        else -> false
    }
}

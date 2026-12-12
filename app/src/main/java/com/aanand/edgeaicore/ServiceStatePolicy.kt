package com.aanand.edgeaicore

/**
 * How a start command (not a stop, network or probe command) begins. A plan with a [stopReason] publishes that reason and
 * ends the service before anything listens; the others load a model.
 */
enum class StartPlan(val stopReason: StatusReason?) {
    /** The intent names a model. */
    LOAD(null),
    /** No model in the intent: the saved one is loaded again (a sticky restart, say). */
    RESTORE(null),
    NO_MODEL(StatusReason.NO_MODEL),
    CRASH_LOOP(StatusReason.CRASH_LOOP),
    PROBE_KILLED(StatusReason.PROBE_KILLED);

    val stops: Boolean get() = stopReason != null
}

/**
 * What `InferenceService` publishes, and whether it stays up, as the server starts, rebinds or fails. Plain Kotlin, no
 * Android calls; the service applies it.
 */
object ServiceStatePolicy {
    /**
     * The plan for a start command, in this order: a model in the intent loads; else a process that died during a context
     * probe, else a crash loop, else a saved model restores, else there is no model. The same for every way the service is
     * started (the Run server switch, a sticky restart's null intent, another app's intent with no extras).
     */
    fun start(intentModel: Boolean, probeKilled: Boolean, crashLoop: Boolean, savedModel: Boolean): StartPlan = when {
        intentModel -> StartPlan.LOAD
        probeKilled -> StartPlan.PROBE_KILLED
        crashLoop -> StartPlan.CRASH_LOOP
        savedModel -> StartPlan.RESTORE
        else -> StartPlan.NO_MODEL
    }

    /**
     * [start] for the keep-loaded set: [keepLoaded] is how many entries the service loads on its own (the entries with
     * `keepLoaded` set, minus one a crash loop put aside, see [crashLoop]). The same order of reasons; a saved model is any
     * entry to load.
     *
     * @param crashLoop true when the previous start died loading and no other entry is left to load
     */
    fun start(intentModel: Boolean, probeKilled: Boolean, crashLoop: Boolean, keepLoaded: Int): StartPlan =
        start(intentModel, probeKilled, crashLoop, savedModel = keepLoaded > 0)

    /**
     * The status to show while the listener restarts for the network setting, carrying the running model's context, or null
     * when the rebind stays silent: nothing changes ([action] NONE), no running status is remembered, the model is not settled
     * (loading or probing), or the [current] status is neither ready nor port in use (a start has published its own line,
     * or another failure is shown).
     */
    fun rebindRestarting(
        action: BindAction, running: ServerStatusSnapshot?, current: ServerStatusSnapshot, modelSettled: Boolean, detail: String,
    ): ServerStatusSnapshot? {
        if (action == BindAction.NONE || running == null || !modelSettled) return null
        if (current.kind != ServerStatus.READY && current.reason != StatusReason.PORT_IN_USE) return null
        return ServerStatusSnapshot(StatusReason.RESTARTING_FOR_NETWORK, detail, running.context)
    }

    /**
     * The status of any failed bind: port in use, with the running model's context while a model is kept (loaded, or put
     * aside by a context probe that will restore it).
     */
    fun bindFailure(modelKept: Boolean, runningContext: ContextReading?, detail: String): ServerStatusSnapshot =
        ServerStatusSnapshot(StatusReason.PORT_IN_USE, detail, runningContext.takeIf { modelKept })

    /**
     * Whether the remembered running status (the one a rebind returns to) survives a publish of [reason]: every publish but a
     * failure other than the port, after which the model that ran is no longer the one to come back to.
     */
    fun keepsRunning(reason: StatusReason): Boolean = reason.kind != ServerStatus.ERROR || reason == StatusReason.PORT_IN_USE

    /**
     * Whether the service stays up after a failure with [reason]: only while a model is loaded, loading or probed. A missing
     * model file always stops it (its saved path names the missing file, so nothing may restart from it).
     */
    fun staysUpAfterFailure(reason: StatusReason, modelInUse: Boolean): Boolean = reason != StatusReason.MODEL_MISSING && modelInUse

    /**
     * Whether the service stops after publishing [failure]: the [current] status's reason is still [failure] (the status has
     * not moved on to a later start's line) and [staysUpAfterFailure] does not keep it.
     */
    fun stopsAfterFailure(failure: StatusReason, current: ServerStatusSnapshot, modelInUse: Boolean): Boolean =
        current.reason == failure && !staysUpAfterFailure(failure, modelInUse)
}

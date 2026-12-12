package com.aanand.edgeaicore

/** The line under the headline on the Server tab. Which words each stands for is `ServerTab`'s mapping to strings. */
enum class HeroLine {
    NONE,
    /** The count of the models kept loaded ("2 models ready", see [ServerLines.count]); with Tests and logs open it ends the status line too. */
    MODELS,
    /** "Start the server to let apps use your models.": off with models. */
    START_TO_USE,
    /** "No models yet. Add one to start the server." */
    NO_MODEL,
    /** "Copying the model…" */
    COPYING,
    /** The service's own step ("Loading gemma…", "Restarting to apply the network setting…"). */
    STEP,
    /** "No model could load": the start failed and every kept model failed. */
    NONE_LOADED,
    /** "The models are loaded, but nothing can reach them." */
    PORT_MODELS_KEPT,
}

/** How the count under Ready reads: all ready, some still loading, or some failed (the rest ready). */
enum class CountLine { ALL_READY, SOME_LOADING, SOME_FAILED }

/** The count under Ready: [ready] of [total] models kept loaded, [loading] of them still loading. */
data class ModelCount(val line: CountLine, val ready: Int, val loading: Int, val total: Int)

/**
 * The words of a failure notice that names several models (hand-off screens server-failed and server-partfail). One failed model
 * while another serves keeps "<id> couldn't load: <reason>" ([ONE_MEMORY], [ONE_OTHER]); several that failed for one reason say it
 * once, without "the model"; several with different reasons point to the rows, which each say why.
 */
enum class FailureWords { ONE_MEMORY, ONE_OTHER, SOME_MEMORY, SOME_OTHER, SOME_DIFFER, NONE_MEMORY, NONE_OTHER, NONE_DIFFER }

/** Where a model's row on the Server tab says it stands; [ServerTab] maps each to its words. */
enum class RowState { READY_ON, LOADING_ON, WAITING, LOADS_ON_START, NOT_LOADED, NOT_ENOUGH_MEMORY, FAILED_ON }

/** The second line of the Run server row. */
enum class RunLine { SELECT_MODEL_FIRST, WAIT_FOR_COPY, STARTING, RESTARTING, PHONE_ONLY, PHONE_AND_NETWORK }

/** Decides the Server tab's lines and the network switch's rules from the state. Plain Kotlin, no Android calls. */
object ServerLines {

    /**
     * The models the Server tab lists: those kept loaded. With the server off (or no status models yet) they come from the
     * registry's [registry] lines; otherwise from the [status] the service published, which carries each one's live state.
     */
    fun kept(status: ServerStatusSnapshot, registry: List<ModelLine>): List<ModelLine> =
        (if (status.kind == ServerStatus.OFF || status.models.isEmpty()) registry else status.models).filter { it.keepLoaded }

    /** The count under Ready for the kept [models], or null while none is ready. */
    fun count(models: List<ModelLine>): ModelCount? {
        val ready = models.count { it.state == EntryState.READY }
        if (ready == 0) return null
        val loading = models.count { it.state == EntryState.LOADING }
        // Failed, and added after the server started (not loaded), both leave a model that does not answer.
        val failed = models.count { it.state == EntryState.FAILED || it.state == EntryState.UNLOADED }
        val line = when {
            loading > 0 -> CountLine.SOME_LOADING
            failed > 0 -> CountLine.SOME_FAILED
            else -> CountLine.ALL_READY
        }
        return ModelCount(line, ready, loading, models.size)
    }

    /**
     * The words for the models that failed among the kept [models] while the server shows [shown] with status [reason], or null when
     * the notice keeps the service's own line: no model failed, a single failure with nothing serving, or a failure that is not a
     * load failure (the file is missing, the port is taken). Models "fail for the same reason" when all ran short of memory, or all
     * have the same stored reason.
     */
    fun failureWords(shown: ServerStatus, reason: StatusReason, models: List<ModelLine>): FailureWords? {
        val failed = models.filter { it.state == EntryState.FAILED }
        if (failed.isEmpty()) return null
        val serving = models.any { it.state == EntryState.READY }
        if (serving && shown != ServerStatus.READY) return null
        if (!serving && (shown != ServerStatus.ERROR || reason != StatusReason.LOAD_FAILED || failed.size < 2)) return null
        val memory = failed.all { it.neededBytes != null }
        val same = memory || (failed.none { it.neededBytes != null } && failed.all { it.reason != null } && failed.map { it.reason }.distinct().size == 1)
        return when {
            serving && failed.size == 1 -> if (memory) FailureWords.ONE_MEMORY else FailureWords.ONE_OTHER
            serving -> if (!same) FailureWords.SOME_DIFFER else if (memory) FailureWords.SOME_MEMORY else FailureWords.SOME_OTHER
            else -> if (!same) FailureWords.NONE_DIFFER else if (memory) FailureWords.NONE_MEMORY else FailureWords.NONE_OTHER
        }
    }

    /** Where [line]'s row says it stands while the server shows [shown]. */
    fun rowState(line: ModelLine, shown: ServerStatus): RowState = when (line.state) {
        EntryState.READY -> RowState.READY_ON
        EntryState.LOADING -> RowState.LOADING_ON
        EntryState.FAILED -> if (line.neededBytes != null) RowState.NOT_ENOUGH_MEMORY else RowState.FAILED_ON
        EntryState.UNLOADED -> when (shown) {
            ServerStatus.STARTING -> RowState.WAITING
            ServerStatus.READY -> RowState.NOT_LOADED
            else -> RowState.LOADS_ON_START
        }
    }

    /** The kept model whose failure the amber notice names: the server is ready (another model serves) and this one failed. */
    fun failedModel(shown: ServerStatus, models: List<ModelLine>): ModelLine? =
        if (shown == ServerStatus.READY && models.any { it.state == EntryState.READY }) models.firstOrNull { it.state == EntryState.FAILED } else null

    /**
     * The line under the headline for the [shown] kind (which a pending action may override). A failure's words are in its
     * notice, so the line says that no model could load, or for port in use with the models kept what still holds. [models]
     * are the kept models ([kept]).
     */
    fun hero(
        shown: ServerStatus, status: ServerStatusSnapshot, modelSelected: Boolean, copying: Boolean, models: List<ModelLine> = emptyList(),
    ): HeroLine = when {
        copying && (shown == ServerStatus.OFF || shown == ServerStatus.ERROR) -> HeroLine.COPYING
        shown != status.kind -> HeroLine.NONE
        status.reason == StatusReason.PORT_IN_USE && (status.context != null || models.any { it.state == EntryState.READY }) -> HeroLine.PORT_MODELS_KEPT
        // Port in use with nothing loaded (the bind failed before the load): the notice says it, the line has nothing to add.
        status.reason == StatusReason.PORT_IN_USE -> HeroLine.NONE
        shown == ServerStatus.ERROR -> if (modelSelected) HeroLine.NONE_LOADED else HeroLine.NONE
        shown == ServerStatus.OFF -> if (modelSelected) HeroLine.START_TO_USE else HeroLine.NO_MODEL
        shown == ServerStatus.STARTING -> HeroLine.STEP
        else -> if (count(models) != null) HeroLine.MODELS else HeroLine.NONE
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

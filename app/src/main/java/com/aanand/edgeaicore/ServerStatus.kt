package com.aanand.edgeaicore

/** The kind of state the server is in. The order matches the levels of `res/drawable/status_light.xml`. */
enum class ServerStatus { OFF, STARTING, READY, ERROR }

/**
 * Why the server is in its state: what the UI switches on, never the detail words. Each reason belongs to one [kind], so a
 * status's kind and reason cannot disagree.
 */
enum class StatusReason(val kind: ServerStatus) {
    /** Off after a stop, or before anything started. */
    STOPPED(ServerStatus.OFF),
    /** Started with no model to load: the service stopped itself. */
    NO_MODEL(ServerStatus.OFF),
    LOADING_MODEL(ServerStatus.STARTING),
    INITIALIZING(ServerStatus.STARTING),
    VERIFYING(ServerStatus.STARTING),
    GPU_FALLBACK(ServerStatus.STARTING),
    /** The listener restarts for the network setting; the model stays loaded. */
    RESTARTING_FOR_NETWORK(ServerStatus.STARTING),
    RUNNING(ServerStatus.READY),
    /** A new file was rejected and the model that was running still runs: a warning until the next change of state. */
    UNSUPPORTED_MODEL_KEPT(ServerStatus.READY),
    /** The listener could not bind (any bind failure); a loaded model stays. */
    PORT_IN_USE(ServerStatus.ERROR),
    LOAD_FAILED(ServerStatus.ERROR),
    VERIFICATION_FAILED(ServerStatus.ERROR),
    CRASH_LOOP(ServerStatus.ERROR),
    MODEL_MISSING(ServerStatus.ERROR),
    UNSUPPORTED_MODEL(ServerStatus.ERROR),
    PROBE_KILLED(ServerStatus.ERROR),
}

/** One model's state as the server status reports it (the notification and the Server tab read these). */
data class ModelLine(
    val id: String, val kind: EntryKind, val state: EntryState, val reason: String? = null,
    /** With [neededBytes]: set when a load was refused because memory is short. */
    val freeBytes: Long? = null, val neededBytes: Long? = null,
    /** Whether the service loads it on start (the Server tab lists only these). */
    val keepLoaded: Boolean = false, val sizeBytes: Long = 0,
    /** The backend it runs on (the one in use once loaded), else the one chosen. */
    val backend: String = ModelEntry.DEFAULT_BACKEND
) {
    companion object {
        /** [activeBackend] is the backend the loaded engine really runs on (it may differ from the chosen one after a GPU fallback). */
        fun of(entry: ModelEntry, activeBackend: String? = null) = ModelLine(
            entry.id, entry.kind, entry.state, entry.failureReason, entry.refusedFreeBytes, entry.refusedNeededBytes,
            entry.keepLoaded, entry.sizeBytes, activeBackend ?: entry.backend
        )
    }
}

/**
 * A server status: its [reason] (and from it the [kind], which decides what the UI allows), a [detail] line shown to the
 * person, while a model is running or kept the [context] of that model, and the [models] with their own states. The server
 * is READY when its listener is up and at least one model is READY.
 */
data class ServerStatusSnapshot(
    val reason: StatusReason,
    val detail: String,
    val context: ContextReading? = null,
    /** The state of every model the server holds (empty when none is added), beside the server's own state. */
    val models: List<ModelLine> = emptyList()
) {
    val kind: ServerStatus get() = reason.kind

    companion object {
        val OFF = ServerStatusSnapshot(StatusReason.STOPPED, "")
    }
}

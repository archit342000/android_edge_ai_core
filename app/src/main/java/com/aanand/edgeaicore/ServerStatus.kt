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

/**
 * A server status: its [reason] (and from it the [kind], which decides what the UI allows), a [detail] line shown to the
 * person and, while a model is running or kept, the [context] of that model.
 */
data class ServerStatusSnapshot(val reason: StatusReason, val detail: String, val context: ContextReading? = null) {
    val kind: ServerStatus get() = reason.kind

    companion object {
        val OFF = ServerStatusSnapshot(StatusReason.STOPPED, "")
    }
}

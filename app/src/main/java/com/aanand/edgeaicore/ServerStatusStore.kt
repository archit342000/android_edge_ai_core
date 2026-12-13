package com.aanand.edgeaicore

/**
 * The one place the server's status is kept. `InferenceService` reports into it and `MainActivity` reads it on every status
 * broadcast and in `onResume`, so a status reached while the activity was in the background is not lost.
 *
 * Only the current reporter (the service instance that handled the latest start) may change the status, which keeps a model
 * load that finishes after a stop, or a late report from an old instance, from overwriting a newer state. All calls are
 * thread-safe; the service reports from its IO coroutines.
 */
object ServerStatusStore {
    private val lock = Any()
    private var reporter: Any? = null
    private var snapshot = ServerStatusSnapshot.OFF

    /** The latest stored status. */
    val current: ServerStatusSnapshot
        get() = synchronized(lock) { snapshot }

    /** Makes [reporter] the instance allowed to report. Called for every start that is not a stop. */
    fun begin(reporter: Any) {
        synchronized(lock) { this.reporter = reporter }
    }

    /**
     * Stores the status (and the running model's [context], if any) if [reporter] is the current one; returns whether it
     * was stored. A publish replaces the whole snapshot, so a status without a context clears the previous one.
     */
    fun publish(
        reporter: Any, reason: StatusReason, detail: String, context: ContextReading? = null, models: List<ModelLine> = emptyList(),
    ): Boolean = synchronized(lock) {
        if (this.reporter !== reporter) return false
        snapshot = ServerStatusSnapshot(reason, detail, context, models)
        true
    }

    /**
     * As [publish], but only while the current status's reason is still [expected], checked and stored in one step: a status
     * published by someone else in between is never overwritten.
     */
    fun publishIfStill(
        reporter: Any, expected: StatusReason, reason: StatusReason, detail: String, context: ContextReading? = null,
        models: List<ModelLine> = emptyList(),
    ): Boolean =
        synchronized(lock) {
            if (this.reporter !== reporter || snapshot.reason != expected) return false
            snapshot = ServerStatusSnapshot(reason, detail, context, models)
            true
        }

    /** A stop was asked for: nobody may report until the next start, and the server is off. */
    fun stop() {
        synchronized(lock) {
            reporter = null
            snapshot = ServerStatusSnapshot.OFF
        }
    }

    /**
     * [reporter] is being destroyed. For the current reporter, a starting or ready status becomes off; an off or error
     * status stays with its reason (no model, a failure); any other reporter is ignored. Returns whether off was stored.
     */
    fun end(reporter: Any): Boolean = synchronized(lock) {
        if (this.reporter !== reporter) return false
        this.reporter = null
        if (snapshot.kind == ServerStatus.STARTING || snapshot.kind == ServerStatus.READY) {
            snapshot = ServerStatusSnapshot.OFF
            true
        } else {
            false
        }
    }
}

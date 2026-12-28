package com.aanand.edgeaicore

/**
 * The one place a context probe is kept: whether one runs and the last result. The activity claims the slot when its button
 * is pressed (so the button is busy at once) and the service finishes it; a claim token keeps a stale or foreign run from
 * touching a newer probe. Thread-safe.
 */
object ContextProbeStore {
    private val lock = Any()
    private val random = java.security.SecureRandom()
    private var claim: Long? = null
    private var claimedSize: Int? = null
    private var latest: ContextProbeResult? = null

    /** The size being probed, or null when no probe runs. */
    val running: Int? get() = synchronized(lock) { claimedSize }

    /** The last result, or null. */
    val last: ContextProbeResult? get() = synchronized(lock) { latest }

    /** Why a probe cannot start now, or null: a probe needs a READY server with no start loading (a start loading is busy). */
    fun refusalFor(kind: ServerStatus, loading: Boolean): ProbeOutcome? = when {
        loading -> ProbeOutcome.REFUSED_BUSY
        kind != ServerStatus.READY -> ProbeOutcome.REFUSED_NO_MODEL
        else -> null
    }

    /** Claims the single slot for a probe of [requested] tokens; returns its token, or null when one already runs. */
    fun tryBegin(requested: Int): Long? = synchronized(lock) {
        if (claim != null) return null
        // Unguessable: the service is exported in debug builds, so a foreign intent must not be able to name the claim.
        claim = (random.nextLong() ushr 1).coerceAtLeast(1L)
        claimedSize = requested
        claim
    }

    /** True when [token] is the current claim. */
    fun owns(token: Long): Boolean = synchronized(lock) { claim == token }

    /** Stores [result] and frees the slot, if [token] is the current claim; otherwise does nothing. */
    fun finish(token: Long, result: ContextProbeResult) {
        synchronized(lock) {
            if (claim != token) return
            latest = result
            claim = null
            claimedSize = null
        }
    }

    /** Frees the slot without a result, if [token] is the current claim. */
    fun abandon(token: Long) {
        synchronized(lock) {
            if (claim != token) return
            claim = null
            claimedSize = null
        }
    }

    /** Stores a result found after a restart, when nothing can be running (the process is new). */
    fun recordKilled(result: ContextProbeResult) {
        synchronized(lock) {
            latest = result
            claim = null
            claimedSize = null
        }
    }

    /** Forgets everything; tests only. */
    internal fun reset() {
        synchronized(lock) {
            claim = null
            claimedSize = null
            latest = null
        }
    }
}

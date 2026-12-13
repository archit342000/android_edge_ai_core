package com.aanand.edgeaicore

import dev.architanand.courier.SourceCounters
import dev.architanand.courier.SourceState

/**
 * Why the Courier link is in its state: what the UI switches on, never the words. [WAITING_FOR_SERVER] is the app's own
 * (Courier is on and no model can answer); the others follow the library's [SourceState].
 */
enum class CourierReason {
    /** Not running: the setting is off, nothing is paired, or the server is stopped. */
    OFF,
    CONNECTING,
    CONNECTED,
    /** Between sockets; [CourierStatusSnapshot.retryAtMs] says when the next try is and [CourierStatusSnapshot.code] why. */
    WAITING_TO_RETRY,
    /** The setting is on and keys exist, but the listener is not up or no model is ready; clears by itself. */
    WAITING_FOR_SERVER,
    /** The roster no longer lists this phone: final until the person pairs again. */
    REMOVED,
    /** The gateway refused this phone (or its keys cannot be opened): final until the person pairs again. */
    REFUSED;

    /** Final until the person acts ([CourierPolicy]). */
    val isFinal: Boolean get() = this == REMOVED || this == REFUSED
}

/**
 * The link's state as the UI reads it. Fixed names and counts only: never a request, a key or a token. [code] is a fixed
 * name from the library (`relay_superseded`, `access_denied`) or `keys_unreadable`.
 */
data class CourierStatusSnapshot(
    val reason: CourierReason,
    val sinceMs: Long? = null,
    val retryAtMs: Long? = null,
    val code: String? = null,
    val requestsServed: Long = 0,
    val lastErrorCode: String? = null,
) {
    companion object {
        val OFF = CourierStatusSnapshot(CourierReason.OFF)
        val WAITING_FOR_SERVER = CourierStatusSnapshot(CourierReason.WAITING_FOR_SERVER)

        /** Fixed code of a record that cannot be opened (the Keystore key is gone): pair again. */
        const val CODE_KEYS_UNREADABLE = "keys_unreadable"

        /** The library's typed state, one for one. */
        fun of(state: SourceState, counters: SourceCounters): CourierStatusSnapshot {
            val counts = CourierStatusSnapshot(CourierReason.OFF, requestsServed = counters.requestsServed, lastErrorCode = counters.lastErrorCode)
            return when (state) {
                SourceState.Off -> counts
                SourceState.Connecting -> counts.copy(reason = CourierReason.CONNECTING)
                is SourceState.Connected -> counts.copy(reason = CourierReason.CONNECTED, sinceMs = state.since)
                is SourceState.Waiting -> counts.copy(reason = CourierReason.WAITING_TO_RETRY, retryAtMs = state.retryAt, code = state.reason)
                SourceState.Removed -> counts.copy(reason = CourierReason.REMOVED)
                is SourceState.Refused -> counts.copy(reason = CourierReason.REFUSED, code = state.reason)
            }
        }

        fun keysUnreadable() = CourierStatusSnapshot(CourierReason.REFUSED, code = CODE_KEYS_UNREADABLE)
    }
}

/**
 * The one place the Courier link's state is kept, as [ServerStatusStore] is for the server. [CourierLink] reports into it
 * and the UI reads it (on the update broadcast and in `onResume`). Thread-safe: the library reports from its own thread.
 */
object CourierStatusStore {
    private val lock = Any()
    private var snapshot = CourierStatusSnapshot.OFF
    private var connectedAt: Long? = null

    val current: CourierStatusSnapshot
        get() = synchronized(lock) { snapshot }

    /** When the link was last seen Connected in this process (for the page's "Last connected"); null if never. */
    val lastConnectedMs: Long?
        get() = synchronized(lock) { connectedAt }

    /** Stores [next]; returns the reason that was shown before. */
    fun publish(next: CourierStatusSnapshot): CourierReason = synchronized(lock) {
        val before = snapshot.reason
        snapshot = next
        if (next.reason == CourierReason.CONNECTED) connectedAt = next.sinceMs
        before
    }

    /**
     * What the screen shows: the held final state when there is one (also in a process where no service has run yet), else the
     * link's current state. AEAC-72 reads this, not [current] alone.
     */
    fun shown(context: android.content.Context): CourierStatusSnapshot = CourierSetting.hold(context) ?: current

    /** Back to off (a new process, or a test). */
    fun reset() {
        synchronized(lock) {
            snapshot = CourierStatusSnapshot.OFF
            connectedAt = null
        }
    }
}

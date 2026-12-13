package com.aanand.edgeaicore

import android.util.Log
import dev.architanand.courier.SourceListener

/** A running source, as [CourierLink] needs it (the library's `RelaySource` in the app). */
interface CourierSourceHandle {
    fun stop()
    fun onNetworkAvailable()
}

/** Makes sources. [hasKeys] is cheap (no decryption); [start] opens the keys and starts the link, and may throw. */
interface CourierSourceFactory {
    // start() throws CourierKeysUnreadableException when the saved record cannot be opened (held until the person pairs again);
    // any other exception is transient (an I/O failure) and is retried with a backoff.
    fun hasKeys(): Boolean
    fun start(listener: SourceListener): CourierSourceHandle
}

/** Tells the link when the device's network changed or came back; watched only while the link runs. */
interface NetworkWatcher {
    fun watch(onAvailable: () -> Unit)
    fun unwatch()
}

/** The saved source record cannot be opened (the Keystore key is gone, or the record is damaged): pair again. Not a transient failure. */
class CourierKeysUnreadableException(cause: Throwable? = null) : Exception("the saved source record cannot be opened", cause)

/**
 * The final-state hold ([CourierReason.REMOVED] or [CourierReason.REFUSED]), kept in the app's own prefs so it survives an
 * automatic stop and a restart of the process. Held, the link never starts and the status shows the held reason until the
 * person acts ([CourierSetting.clearHold]: pair again, replace, forget). Separate from the switch ([CourierSetting]).
 */
interface CourierHoldStore {
    /** The held final status, or null when nothing is held. */
    fun get(): CourierStatusSnapshot?
    fun save(held: CourierStatusSnapshot)
}

/**
 * The Courier link, owned by `InferenceService`. [apply] and [shutdown] are called only on the service's listener queue
 * (after the server bind, never on the main thread), so they never overlap; the library reports from its own thread through
 * the listener, which only copies the state into [CourierStatusStore] and returns.
 *
 * What runs when is [CourierPolicy]. When the library reaches a final state (removed, refused), or the keys cannot be opened,
 * the link stores the hold ([holdStore]) and switches the setting off through [switchOff] (it never switches it on); only the
 * person ends the hold. Nothing here logs a key, a token, a request or an answer: states and fixed codes only.
 */
class CourierLink(
    private val setting: () -> Boolean,
    private val factory: CourierSourceFactory,
    private val network: NetworkWatcher,
    private val holdStore: CourierHoldStore,
    /**
     * Asks for another [apply] after the delay (a transient start failure) and returns what cancels that ask. The service posts it to
     * its own scope. The link keeps one at most and cancels it when it stops or starts, so a retry time shown is a real one.
     */
    private val scheduleRetry: (delayMs: Long) -> (() -> Unit) = { {} },
    private val clock: () -> Long = System::currentTimeMillis,
    /** Writes the setting OFF (never on). Must return at once: it runs on the library's thread. */
    private val switchOff: () -> Unit,
    /** Called after each stored change, with the reason shown before it; may be called from the library's thread, so it must return at once. */
    private val onStatus: (before: CourierReason, now: CourierStatusSnapshot) -> Unit = { _, _ -> },
) {
    private val lock = Any()
    private var handle: CourierSourceHandle? = null

    /** Which start the listener belongs to; a report from an older one (a late callback after a stop) is dropped. */
    private var generation = 0

    /** The next wait after a transient start failure: doubles from 1 s to 30 s, back to 1 s after a start that worked. */
    private var retryDelayMs = RETRY_FIRST_MS

    /** Cancels the one pending retry, or null when none is waiting. */
    private var cancelRetry: (() -> Unit)? = null

    val running: Boolean get() = synchronized(lock) { handle != null }

    /**
     * Makes the link match the setting, the keys, the hold, the listener and the models. [fromPerson] is true for an apply the
     * app's own screen sent (a switch, a pairing, Try now): it restarts a running link. It does not end a hold; the screen
     * clears the hold ([CourierSetting.clearHold]) first.
     */
    fun apply(listenerUp: Boolean, modelReady: Boolean, fromPerson: Boolean = false) {
        val on = setting()
        val keys = factory.hasKeys()
        val held = holdStore.get()
        // the person switched Courier off: the next switch-on starts the backoff over
        if (!on) retryDelayMs = RETRY_FIRST_MS
        when (CourierPolicy.next(on, keys, listenerUp, modelReady, running, fromPerson, held != null)) {
            CourierPolicy.Action.KEEP -> Unit
            CourierPolicy.Action.STOP -> {
                stopSource()
                publishIdle(held ?: CourierPolicy.idleStatus(on, keys))
            }
            CourierPolicy.Action.START -> startSource()
            CourierPolicy.Action.RESTART -> {
                stopSource()
                startSource()
            }
        }
    }

    /** The service is going away: stops the link and shows it off, or still held. */
    fun shutdown() {
        stopSource()
        publishIdle(holdStore.get() ?: CourierStatusSnapshot.OFF)
    }

    /** The device's network changed: a link waiting for its next try connects at once. */
    private fun networkAvailable() {
        synchronized(lock) { handle }?.onNetworkAvailable()
    }

    private fun cancelPendingRetry() {
        val cancel = synchronized(lock) { cancelRetry.also { cancelRetry = null } }
        cancel?.invoke()
    }

    private fun startSource() {
        cancelPendingRetry()
        val mine: Int
        synchronized(lock) {
            generation++
            mine = generation
        }
        try {
            val started = factory.start { state, counters -> report(mine, CourierStatusSnapshot.of(state, counters)) }
            synchronized(lock) { handle = started }
            network.watch(::networkAvailable)
            retryDelayMs = RETRY_FIRST_MS
            Log.i(TAG, "Courier link started")
        } catch (e: CourierKeysUnreadableException) {
            // The record cannot be opened (for example the Keystore key was lost): held until the person pairs again.
            Log.e(TAG, "Courier link did not start: keys_unreadable")
            hold(CourierStatusSnapshot.keysUnreadable())
            publishIdle(CourierStatusSnapshot.keysUnreadable())
        } catch (e: Exception) {
            // Anything else (an I/O failure) may pass: wait and ask for another apply, never a hold.
            Log.e(TAG, "Courier link did not start: ${e.javaClass.simpleName}")
            val wait = retryDelayMs
            retryDelayMs = minOf(wait * 2, RETRY_MAX_MS)
            publishIdle(CourierStatusSnapshot(CourierReason.WAITING_TO_RETRY, retryAtMs = clock() + wait, code = CODE_START_FAILED))
            val cancel = scheduleRetry(wait)
            synchronized(lock) { cancelRetry = cancel }
        }
    }

    private fun stopSource() {
        cancelPendingRetry()
        val old: CourierSourceHandle?
        synchronized(lock) {
            old = handle
            handle = null
            // a report that is already on its way from this source is dropped
            generation++
        }
        network.unwatch()
        if (old != null) {
            old.stop()
            Log.i(TAG, "Courier link stopped")
        }
    }

    /** A final state: held across restarts and the switch goes off, so a later pairing never turns Courier on by itself. */
    private fun hold(final: CourierStatusSnapshot) {
        holdStore.save(final)
        switchOff()
    }

    private fun report(from: Int, next: CourierStatusSnapshot) {
        val before = synchronized(lock) {
            if (from != generation) return
            if (next.reason.isFinal) hold(next)
            CourierStatusStore.publish(next)
        }
        if (before != next.reason) Log.i(TAG, "Courier ${next.reason.name}${next.code?.let { " ($it)" } ?: ""}")
        onStatus(before, next)
    }

    /** Shows [next] when it differs from what is shown: an unchanged idle status says nothing, so it cannot start a loop of re-checks. */
    private fun publishIdle(next: CourierStatusSnapshot) {
        val before = synchronized(lock) {
            if (CourierStatusStore.current == next) return
            CourierStatusStore.publish(next)
        }
        if (before != next.reason) Log.i(TAG, "Courier ${next.reason.name}${next.code?.let { " ($it)" } ?: ""}")
        onStatus(before, next)
    }

    companion object {
        private const val TAG = "CourierLink"
        private const val RETRY_FIRST_MS = 1_000L
        private const val RETRY_MAX_MS = 30_000L
        const val CODE_START_FAILED = "start_failed"
    }
}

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
    fun hasKeys(): Boolean
    fun start(listener: SourceListener): CourierSourceHandle
}

/** Tells the link when the device's network changed or came back; watched only while the link runs. */
interface NetworkWatcher {
    fun watch(onAvailable: () -> Unit)
    fun unwatch()
}

/**
 * The Courier link, owned by `InferenceService`. [apply] and [shutdown] are called only on the service's listener queue
 * (after the server bind, never on the main thread), so they never overlap; the library reports from its own thread through
 * the listener, which only copies the state into [CourierStatusStore] and returns.
 *
 * What runs when is [CourierPolicy]. Nothing here logs a key, a token, a request or an answer: states and fixed codes only.
 */
class CourierLink(
    private val setting: () -> Boolean,
    private val factory: CourierSourceFactory,
    private val network: NetworkWatcher,
    /** Called after each stored change, with the reason shown before it; may be called from the library's thread, so it must return at once. */
    private val onStatus: (before: CourierReason, now: CourierStatusSnapshot) -> Unit = { _, _ -> },
) {
    private val lock = Any()
    private var handle: CourierSourceHandle? = null

    /** Which start the listener belongs to; a report from an older one (a late callback after a stop) is dropped. */
    private var generation = 0

    val running: Boolean get() = synchronized(lock) { handle != null }

    /**
     * Makes the link match the setting, the keys, the listener and the models. [fromPerson] is true for an apply the app's
     * own screen sent (a switch, a pairing, Try now): it restarts a running link and ends a final state.
     */
    fun apply(listenerUp: Boolean, modelReady: Boolean, fromPerson: Boolean = false) {
        val on = setting()
        val keys = factory.hasKeys()
        val action = CourierPolicy.next(on, keys, listenerUp, modelReady, running, fromPerson)
        when (action) {
            CourierPolicy.Action.KEEP -> Unit
            CourierPolicy.Action.STOP -> {
                stopSource()
                publishIdle(CourierPolicy.idleStatus(on, keys))
            }
            CourierPolicy.Action.START ->
                // A start that failed for good (the keys cannot be opened) is not retried at every model change.
                if (fromPerson || !CourierStatusStore.current.reason.isFinal) startSource()
            CourierPolicy.Action.RESTART -> {
                stopSource()
                startSource()
            }
        }
    }

    /** The service is going away: stops the link and shows it off. */
    fun shutdown() {
        stopSource()
        publishIdle(CourierStatusSnapshot.OFF)
    }

    /** The device's network changed: a link waiting for its next try connects at once. */
    private fun networkAvailable() {
        synchronized(lock) { handle }?.onNetworkAvailable()
    }

    private fun startSource() {
        val mine: Int
        synchronized(lock) {
            generation++
            mine = generation
        }
        try {
            val started = factory.start { state, counters -> report(mine, CourierStatusSnapshot.of(state, counters)) }
            synchronized(lock) { handle = started }
            network.watch(::networkAvailable)
            Log.i(TAG, "Courier link started")
        } catch (e: Exception) {
            // The record cannot be opened or read (for example the Keystore key was lost): the person pairs again.
            Log.e(TAG, "Courier link did not start: ${e.javaClass.simpleName}")
            publishIdle(CourierStatusSnapshot.keysUnreadable())
        }
    }

    private fun stopSource() {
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

    private fun report(from: Int, next: CourierStatusSnapshot) {
        val before = synchronized(lock) {
            if (from != generation) return
            CourierStatusStore.publish(next)
        }
        if (before != next.reason) Log.i(TAG, "Courier ${next.reason.name}${next.code?.let { " ($it)" } ?: ""}")
        onStatus(before, next)
    }

    private fun publishIdle(next: CourierStatusSnapshot) {
        val before = synchronized(lock) { CourierStatusStore.publish(next) }
        if (before != next.reason) Log.i(TAG, "Courier ${next.reason.name}${next.code?.let { " ($it)" } ?: ""}")
        onStatus(before, next)
    }

    companion object {
        private const val TAG = "CourierLink"
    }
}

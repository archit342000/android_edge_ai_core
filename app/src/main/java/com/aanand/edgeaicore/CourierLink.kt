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
    /** Writes the setting OFF (never on). Must return at once: it runs on the library's thread. */
    private val switchOff: () -> Unit,
    /** Called after each stored change, with the reason shown before it; may be called from the library's thread, so it must return at once. */
    private val onStatus: (before: CourierReason, now: CourierStatusSnapshot) -> Unit = { _, _ -> },
) {
    private val lock = Any()
    private var handle: CourierSourceHandle? = null

    /** Which start the listener belongs to; a report from an older one (a late callback after a stop) is dropped. */
    private var generation = 0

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
            // The record cannot be opened or read (for example the Keystore key was lost): held until the person pairs again.
            Log.e(TAG, "Courier link did not start: ${e.javaClass.simpleName}")
            hold(CourierStatusSnapshot.keysUnreadable())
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

    private fun publishIdle(next: CourierStatusSnapshot) {
        val before = synchronized(lock) { CourierStatusStore.publish(next) }
        if (before != next.reason) Log.i(TAG, "Courier ${next.reason.name}${next.code?.let { " ($it)" } ?: ""}")
        onStatus(before, next)
    }

    companion object {
        private const val TAG = "CourierLink"
    }
}

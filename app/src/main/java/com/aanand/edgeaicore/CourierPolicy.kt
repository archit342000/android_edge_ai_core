package com.aanand.edgeaicore

/**
 * When the Courier link runs. Plain Kotlin, decided on the service's listener queue ([CourierLink.apply]).
 *
 * The link runs only while the setting is on, keys exist, the listener is up and at least one model is ready: a link with
 * no model would advertise nothing. A final state (removed, refused) is left alone by every automatic re-check; only the
 * person acting (a pairing, the switch, Try now: an apply sent by the app's own screen) starts the link again, so a refused
 * phone does not knock on the gateway at every model change.
 */
object CourierPolicy {
    enum class Action { START, RESTART, STOP, KEEP }

    fun next(
        setting: Boolean,
        hasKeys: Boolean,
        listenerUp: Boolean,
        modelReady: Boolean,
        running: Boolean,
        fromPerson: Boolean,
    ): Action = when {
        !setting || !hasKeys || !listenerUp || !modelReady -> Action.STOP
        !running -> Action.START
        // keys may have changed (pairing again) or the person asked to try now
        fromPerson -> Action.RESTART
        else -> Action.KEEP
    }

    /** What the status says while the link is not running: waiting for the server when the person wants it on and it is paired. */
    fun idleStatus(setting: Boolean, hasKeys: Boolean): CourierStatusSnapshot =
        if (setting && hasKeys) CourierStatusSnapshot.WAITING_FOR_SERVER else CourierStatusSnapshot.OFF
}

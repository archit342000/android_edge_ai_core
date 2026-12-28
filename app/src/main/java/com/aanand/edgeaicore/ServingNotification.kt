package com.aanand.edgeaicore

import androidx.annotation.StringRes

/**
 * What the foreground notification says and does (built by `InferenceService.createNotification`). Plain Kotlin.
 *
 * It says what the Server tab's headline says, never "serving" while nothing can reach the model: Ready, Starting (the
 * model is loading, or the listener restarts) or Couldn't start (the port is taken after a rebind and nothing listens;
 * the model, if one runs, is kept). Pressing it opens the Server tab in every case.
 */
object ServingNotification {
    /**
     * The words of the notification: its [title] and the [line] under it, as resources. With a [quantity] the line is a
     * plurals resource and says that many models ("can use 2 models", "the model"); without, a string resource.
     */
    data class Look(@StringRes val title: Int, val line: Int, val quantity: Int? = null, @StringRes val courier: Int? = null)

    /**
     * The look for the status [reason] ([ServerStatusSnapshot.reason]), "Allow other devices" ([allowNetwork]) and the number
     * of [models]: those ready while serving, those kept loaded while starting. Ready (a model kept after a rejected file is
     * ready too, and the server is ready as soon as one model is) says who can use the models. Starting, restarting, and an
     * off status seen while the service has just gone foreground say the models are loading. Port in use says so. Any other
     * failure (the service keeps running only while a model is in use) says it could not start and to open the app.
     */
    fun look(reason: StatusReason, allowNetwork: Boolean, models: Int = 1, courier: CourierReason = CourierReason.OFF): Look = when {
        reason.kind == ServerStatus.READY ->
            Look(
                R.string.notification_title,
                if (allowNetwork) R.plurals.notification_content_network else R.plurals.notification_content,
                models.coerceAtLeast(1),
                courierLine(courier),
            )
        reason == StatusReason.PORT_IN_USE -> Look(R.string.notification_title_failed, R.string.notification_content_port)
        reason.kind == ServerStatus.ERROR -> Look(R.string.notification_title_failed, R.string.notification_content_failed)
        else -> Look(R.string.notification_title_starting, R.plurals.notification_content_starting, models.coerceAtLeast(1))
    }

    /**
     * The short addition to the serving line while Courier is on ("Courier is connected."), by the link's state; none while it
     * is off. One notification only: Courier never posts a second one. Only a ready server carries it.
     */
    @StringRes
    fun courierLine(reason: CourierReason): Int? = when (reason) {
        CourierReason.OFF -> null
        CourierReason.CONNECTING -> R.string.notification_courier_connecting
        CourierReason.CONNECTED -> R.string.notification_courier_connected
        CourierReason.WAITING_TO_RETRY -> R.string.notification_courier_waiting_retry
        CourierReason.WAITING_FOR_SERVER -> R.string.notification_courier_waiting_server
        CourierReason.REMOVED, CourierReason.REFUSED -> R.string.notification_courier_needs_you
    }

    /** True for the intent the notification's press sends: the activity then shows the Server tab. */
    fun opensServer(action: String?): Boolean = action == MainActivity.ACTION_SHOW_SERVER
}

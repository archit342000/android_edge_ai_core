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
    /** The words of the notification: its [title] and the [line] under it, as string resources. */
    data class Look(@StringRes val title: Int, @StringRes val line: Int)

    /**
     * The look for the status [reason] ([ServerStatusSnapshot.reason]) and "Allow other devices" ([allowNetwork]).
     * Ready (a model kept after a rejected file is ready too) says who can use the model. Starting, restarting, and an off
     * status seen while the service has just gone foreground say the model is loading. Port in use says so. Any other failure
     * (the service keeps running only while a model is in use) says it could not start and to open the app.
     */
    fun look(reason: StatusReason, allowNetwork: Boolean): Look = when {
        reason.kind == ServerStatus.READY ->
            Look(R.string.notification_title, if (allowNetwork) R.string.notification_content_network else R.string.notification_content)
        reason == StatusReason.PORT_IN_USE -> Look(R.string.notification_title_failed, R.string.notification_content_port)
        reason.kind == ServerStatus.ERROR -> Look(R.string.notification_title_failed, R.string.notification_content_failed)
        else -> Look(R.string.notification_title_starting, R.string.notification_content_starting)
    }

    /** True for the intent the notification's press sends: the activity then shows the Server tab. */
    fun opensServer(action: String?): Boolean = action == MainActivity.ACTION_SHOW_SERVER
}

package com.aanand.edgeaicore

/**
 * What the notification shown while the server serves decides (built by `InferenceService.createNotification`): the
 * line under its title, and which intent its press sends to [MainActivity]. Plain Kotlin.
 */
object ServingNotification {
    /** The line under the title: who can use the model, from "Allow other devices" ([NetworkSetting]). */
    fun lineRes(allowNetwork: Boolean): Int =
        if (allowNetwork) R.string.notification_content_network else R.string.notification_content

    /** True for the intent the notification's press sends: the activity then shows the Server tab. */
    fun opensServer(action: String?): Boolean = action == MainActivity.ACTION_SHOW_SERVER
}

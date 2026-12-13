package com.aanand.edgeaicore

import android.content.Context
import androidx.core.content.edit

/**
 * "Courier": the one stored value that lets the service open its sealed link to the owner's own gateway, in its own prefs
 * file and off by default. The activity writes it and the service reads it, as [NetworkSetting] does. It is never carried
 * in an intent: `InferenceService` is exported in debug builds, so an extra would let any app switch the link on
 * (`docs/standards/security.md`, Network). The service never writes it.
 */
object CourierSetting {
    private const val PREFS_NAME = "edge_ai_core_courier"
    private const val KEY_ON = "courier_on"

    fun get(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_ON, false)

    /** Stored with `commit` so the service reads the new value the moment it is told to apply it. */
    fun set(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit(commit = true) { putBoolean(KEY_ON, value) }
    }
}

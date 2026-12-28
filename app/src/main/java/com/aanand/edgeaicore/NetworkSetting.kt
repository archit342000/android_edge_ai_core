package com.aanand.edgeaicore

import android.content.Context
import androidx.core.content.edit

/**
 * "Allow other devices on the network": the one stored value, in its own prefs file. The activity writes it and the service
 * reads it. It is never carried in an intent, because the service is exported in debug builds and an extra would let any app widen the bind.
 */
object NetworkSetting {
    private const val PREFS_NAME = "edge_ai_core_network"
    private const val KEY_ALLOW_NETWORK = "allow_network"

    fun get(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_ALLOW_NETWORK, false)

    /** Stored with `commit` so the service reads the new value the moment it is told to rebind. */
    fun set(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit(commit = true) { putBoolean(KEY_ALLOW_NETWORK, value) }
    }
}

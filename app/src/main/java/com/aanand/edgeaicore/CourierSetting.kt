package com.aanand.edgeaicore

import android.content.Context
import androidx.core.content.edit

/**
 * "Courier": the one stored value that lets the service open its sealed link to the owner's own gateway, in its own prefs
 * file and off by default. The activity writes it and the service reads it, as [NetworkSetting] does. It is never carried
 * in an intent: `InferenceService` is exported in debug builds, so an extra would let any app switch the link on
 * (`docs/standards/security.md`, Network). The service never turns it on; it only switches it off ([switchOffFromService]).
 */
object CourierSetting {
    private const val PREFS_NAME = "edge_ai_core_courier"
    private const val KEY_ON = "courier_on"
    private const val KEY_HOLD_REASON = "hold_reason"
    private const val KEY_HOLD_CODE = "hold_code"

    fun get(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_ON, false)

    /**
     * The service switches Courier OFF when the link reaches a final state (removed, refused) or its keys cannot be opened.
     * Never on: only the app's screens turn it on ([set]). `apply` is enough, the in-memory value changes at once, and it runs on
     * the library's thread.
     */
    fun switchOffFromService(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit { putBoolean(KEY_ON, false) }
    }

    /**
     * The final-state hold ([CourierHoldStore]): removed or refused with its fixed code, or null. It is its own state, apart from the
     * switch: it survives an automatic stop and a restart of the process, and only [clearHold] ends it.
     */
    fun hold(context: Context): CourierStatusSnapshot? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val reason = prefs.getString(KEY_HOLD_REASON, null)?.let { name -> CourierReason.values().firstOrNull { it.name == name } }
        return reason?.takeIf { it.isFinal }?.let { CourierStatusSnapshot(it, code = prefs.getString(KEY_HOLD_CODE, null)) }
    }

    fun saveHold(context: Context, held: CourierStatusSnapshot) {
        require(held.reason.isFinal) { "only a final state is held" }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            putString(KEY_HOLD_REASON, held.reason.name)
            putString(KEY_HOLD_CODE, held.code)
        }
    }

    /** The person acted (pair again, replace, forget): the hold ends. It does not switch Courier on. Stored with `commit`. */
    fun clearHold(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit(commit = true) {
            remove(KEY_HOLD_REASON)
            remove(KEY_HOLD_CODE)
        }
    }

    /** Stored with `commit` so the service reads the new value the moment it is told to apply it. */
    fun set(context: Context, value: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit(commit = true) { putBoolean(KEY_ON, value) }
    }
}

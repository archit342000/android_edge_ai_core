package com.aanand.edgeaicore.debug

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import com.aanand.edgeaicore.CourierSetting
import com.aanand.edgeaicore.CourierStatusSnapshot
import com.aanand.edgeaicore.CourierStatusStore
import com.aanand.edgeaicore.InferenceService
import dev.architanand.courier.SourceBundle
import dev.architanand.courier.SourceCounters
import dev.architanand.courier.SourceState
import dev.architanand.courier.SourceKeys
import dev.architanand.courier.android.AndroidSourceKeyStore
import java.io.File

/**
 * Debug builds only (not in release): a way for the device checks and manual tests to give the Courier link its keys and
 * switch it on or off without the screens (AEAC-72 builds those). It takes NO intent extra. It reads files in the app's own
 * files directory, which only `adb shell run-as <package>` can write:
 *
 * - `courier-bundle.txt`: a `courier-source:1:` bundle (from `courier-admin source pair-phone` or `courier source-serve`).
 *   It is read, sealed into the key store, deleted, and Courier is switched on.
 * - `courier-off`: Courier is switched off and the marker deleted.
 * - `courier-state.txt` (AEAC-72, to look at the Courier page in each state without a gateway): one word, `off`, `connecting`,
 *   `connected`, `waiting`, `waitserver`, `removed`, `refused` or `unreadable`. The setting is set to match (on, except `off`) and
 *   the state is published to the status store, as the link would. The service is not asked to apply, so it does not overwrite it.
 *
 * The scanner is checked by `courier-scan.txt` in the same folder (read by the Courier page itself, in debug builds only).
 *
 * Start it with `adb shell am start -n <package>/com.aanand.edgeaicore.debug.CourierDebugActivity`, then start the server as
 * usual. The bundle text and the keys are never logged: only the outcome's fixed word.
 */
class CourierDebugActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val outcome = try {
            run()
        } catch (e: Exception) {
            // the class only: a bundle error never repeats the text, but nothing here needs its message
            Log.e(TAG, "Courier debug hook failed: ${e.javaClass.simpleName}")
            "failed"
        }
        Log.i(TAG, "Courier debug hook: $outcome")
        finish()
    }

    private fun run(): String {
        val bundleFile = File(filesDir, BUNDLE_FILE)
        val offFile = File(filesDir, OFF_FILE)
        val stateFile = File(filesDir, STATE_FILE)
        if (stateFile.isFile) return showState(stateFile)
        val outcome = when {
            bundleFile.isFile -> {
                val bundle = SourceBundle.parse(bundleFile.readText())
                AndroidSourceKeyStore.create(this).save(SourceKeys.from(bundle).encode())
                bundleFile.delete()
                CourierSetting.clearHold(this)
                CourierSetting.set(this, true)
                "imported and on"
            }
            offFile.isFile -> {
                offFile.delete()
                CourierSetting.set(this, false)
                "off"
            }
            else -> return "nothing to do"
        }
        // The same apply the app's own screen sends: the service reads the setting from its prefs, never from this intent.
        startService(Intent(this, InferenceService::class.java).setAction(InferenceService.ACTION_APPLY_COURIER))
        return outcome
    }

    /** Sets the setting and the status store to look as [file]'s word says; the page reads both. Nothing here reaches the service. */
    private fun showState(file: File): String {
        val word = file.readText().trim()
        file.delete()
        val now = System.currentTimeMillis()
        val counters = SourceCounters(requestsServed = 128)
        val snapshot = when (word) {
            "off" -> CourierStatusSnapshot.OFF
            "connecting" -> CourierStatusSnapshot.of(SourceState.Connecting, counters)
            "connected" -> CourierStatusSnapshot.of(SourceState.Connected(now - 60_000), counters)
            "waiting" -> CourierStatusSnapshot.of(SourceState.Waiting(now + 24_000, "socket_failed"), counters)
            "waitserver" -> CourierStatusSnapshot.WAITING_FOR_SERVER
            "removed" -> CourierStatusSnapshot.of(SourceState.Removed, counters)
            "refused" -> CourierStatusSnapshot.of(SourceState.Refused("access_denied"), counters)
            "unreadable" -> CourierStatusSnapshot.keysUnreadable()
            else -> return "unknown state"
        }
        // as the service does: a final state is held and the setting is switched off; any other state ends a hold
        if (snapshot.reason.isFinal) {
            CourierSetting.saveHold(this, snapshot)
            CourierSetting.set(this, false)
        } else {
            CourierSetting.clearHold(this)
            CourierSetting.set(this, word != "off")
        }
        CourierStatusStore.publish(snapshot)
        sendBroadcast(Intent(InferenceService.ACTION_COURIER_UPDATE).setPackage(packageName))
        return "state $word"
    }

    private companion object {
        const val TAG = "CourierDebug"
        const val STATE_FILE = "courier-state.txt"
        const val BUNDLE_FILE = "courier-bundle.txt"
        const val OFF_FILE = "courier-off"
    }
}

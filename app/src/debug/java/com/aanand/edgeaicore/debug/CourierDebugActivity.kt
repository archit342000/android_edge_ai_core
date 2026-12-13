package com.aanand.edgeaicore.debug

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.util.Log
import com.aanand.edgeaicore.CourierSetting
import com.aanand.edgeaicore.InferenceService
import dev.architanand.courier.SourceBundle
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

    private companion object {
        const val TAG = "CourierDebug"
        const val BUNDLE_FILE = "courier-bundle.txt"
        const val OFF_FILE = "courier-off"
    }
}

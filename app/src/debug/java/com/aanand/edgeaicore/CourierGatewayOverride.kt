package com.aanand.edgeaicore

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Debug builds only (the release source set has a version that always answers null): reads `files/courier-gateway-override.txt`,
 * one line `ws://localhost:PORT`, which the emulator harness writes, and the link then uses it instead of the bundle's gateway
 * (`SourceOptions.gatewayOverride`; the library allows a plain `ws://` only for localhost, 127.0.0.1 and [::1], reached with
 * `adb reverse`). The file is in the app's private directory, which only `adb shell run-as` can write. Not an intent extra.
 */
object CourierGatewayOverride {
    private const val TAG = "CourierGateway"
    const val FILE_NAME = "courier-gateway-override.txt"

    fun read(context: Context): String? {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.isFile) return null
        val line = file.readText().lineSequence().firstOrNull()?.trim().orEmpty()
        if (!line.startsWith("ws://") && !line.startsWith("wss://")) {
            Log.w(TAG, "Ignoring a gateway override that is not a ws:// or wss:// address")
            return null
        }
        Log.i(TAG, "Using a debug gateway override")
        return line
    }
}

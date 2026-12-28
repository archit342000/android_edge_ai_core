package com.aanand.edgeaicore

import android.content.Context

/**
 * Release builds: the gateway is always the one in the paired bundle. There is no way to point the link elsewhere (the debug
 * build's source set has the other implementation, for the emulator harness).
 */
@Suppress("UNUSED_PARAMETER")
object CourierGatewayOverride {
    fun read(context: Context): String? = null
}

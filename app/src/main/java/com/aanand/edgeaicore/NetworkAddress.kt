package com.aanand.edgeaicore

import android.util.Log
import java.net.Inet4Address
import java.net.NetworkInterface

/** One address found on an interface: the interface's [name], whether it is [up], and the address as text with whether it is IPv4 and site-local. */
data class AddressCandidate(val interfaceName: String, val up: Boolean, val address: String, val ipv4: Boolean, val siteLocal: Boolean)

/**
 * The phone's address on the network, shown on the Server tab while Allow other devices is on: the first site-local IPv4
 * on an interface that is up, Wi-Fi first, then any other (a hotspot, Ethernet). Plain Kotlin apart from [read].
 */
object NetworkAddress {
    private const val TAG = "NetworkAddress"
    private const val WIFI_PREFIX = "wlan"

    /** The address to show among [candidates], or null when none qualifies. */
    fun pick(candidates: List<AddressCandidate>): String? {
        val usable = candidates.filter { it.up && it.ipv4 && it.siteLocal }
        return (usable.firstOrNull { it.interfaceName.startsWith(WIFI_PREFIX) } ?: usable.firstOrNull())?.address
    }

    /** Reads the interfaces of this phone; blocking, so call it off the main thread. A failure is logged and read as no address. */
    fun read(): String? = try {
        val found = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().flatMap { nic ->
            val up = nic.isUp && !nic.isLoopback
            nic.inetAddresses.toList().map { a ->
                AddressCandidate(nic.name, up, a.hostAddress.orEmpty(), a is Inet4Address, a.isSiteLocalAddress)
            }
        }
        pick(found)
    } catch (e: java.net.SocketException) {
        Log.w(TAG, "Could not read the network interfaces", e)
        null
    }
}

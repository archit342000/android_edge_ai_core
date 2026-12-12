package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NetworkAddressTest {
    private fun c(name: String, address: String, up: Boolean = true, ipv4: Boolean = true, siteLocal: Boolean = true) =
        AddressCandidate(name, up, address, ipv4, siteLocal)

    @Test
    fun wifiComesFirstAmongSeveralInterfaces() {
        val found = listOf(c("rmnet0", "10.5.5.5"), c("wlan0", "192.168.1.20"), c("ap0", "192.168.43.1"))
        assertEquals("192.168.1.20", NetworkAddress.pick(found))
    }

    @Test
    fun aHotspotCountsWhenThereIsNoWifi() {
        assertEquals("192.168.43.1", NetworkAddress.pick(listOf(c("lo", "127.0.0.1", siteLocal = false), c("ap0", "192.168.43.1"))))
    }

    @Test
    fun noAddressWhenNothingQualifies() {
        assertNull(NetworkAddress.pick(emptyList()))
        assertNull(NetworkAddress.pick(listOf(c("wlan0", "8.8.8.8", siteLocal = false))))
    }

    @Test
    fun anIpv6OnlyOrDownInterfaceIsLeftOut() {
        assertNull(NetworkAddress.pick(listOf(c("wlan0", "fd00::1", ipv4 = false))))
        assertNull(NetworkAddress.pick(listOf(c("wlan0", "192.168.1.20", up = false))))
    }
}

package com.aanand.edgeaicore

import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URL
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OpenAIServerBindTest {

    private fun server() = OpenAIServer(newManager(FakeEngineFactory())) { false }

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private inline fun <T> running(server: OpenAIServer, block: () -> T): T =
        try { block() } finally { server.stop() }

    @Test
    fun hostForPicksLoopbackOrAllInterfaces() {
        assertEquals("127.0.0.1", OpenAIServer.hostFor(false))
        assertEquals("0.0.0.0", OpenAIServer.hostFor(true))
    }

    @Test
    fun defaultStartBindsLoopbackOnly() {
        val s = server()
        running(s) {
            s.start(port = 0)
            val (host, port) = s.boundAddress()!!
            assertEquals("127.0.0.1", host)
            assertTrue(port > 0)
        }
    }

    @Test
    fun allowNetworkBindsAllInterfaces() {
        val s = server()
        running(s) {
            s.start(allowNetwork = true, port = 0)
            assertEquals("0.0.0.0", s.boundAddress()!!.first)
        }
    }

    @Test
    fun loopbackRequestReachesTheServer() {
        val s = server()
        running(s) {
            s.start(port = 0)
            val port = s.boundAddress()!!.second
            val conn = URL("http://127.0.0.1:$port/health").openConnection() as HttpURLConnection
            assertEquals(401, conn.responseCode)
        }
    }

    @Test
    fun startingTwiceKeepsTheFirstListener() {
        val s = server()
        running(s) {
            s.start(port = 0)
            val first = s.boundAddress()
            s.start(allowNetwork = true, port = 0)
            assertEquals(first, s.boundAddress())
        }
    }

    @Test
    fun stopThenStartInTheOtherModeRebinds() {
        val s = server()
        running(s) {
            val port = freePort()
            s.start(port = port)
            assertEquals("127.0.0.1", s.boundAddress()!!.first)
            s.stop()
            assertNull(s.boundAddress())
            s.start(allowNetwork = true, port = port)
            assertEquals("0.0.0.0", s.boundAddress()!!.first)
        }
    }

    @Test
    fun aBusyPortFailsTheStartAndALaterStartWorks() {
        val s = server()
        running(s) {
            ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { holder ->
                try {
                    s.start(port = holder.localPort)
                    fail("start should fail while the port is held")
                } catch (e: java.net.BindException) {
                    assertNotNull(e.message)
                }
                assertNull(s.boundAddress())
            }
            s.start(port = freePort())
            assertNotNull(s.boundAddress())
        }
    }
}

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

    @Test
    fun aHeldPortFailsTheStartWithABindExceptionAndTheFailureMapsToPortInUse() {
        val s = server()
        val reading = ContextReading("gemma", 4096, false, 2048, 2048)
        running(s) {
            ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { holder ->
                val failure = try {
                    s.start(port = holder.localPort)
                    null
                } catch (e: Exception) {
                    e
                }
                assertNotNull("start should fail while the port is held", failure)
                assertTrue(
                    "a BindException is in the cause chain",
                    generateSequence(failure as Throwable?) { it.cause }.any { it is java.net.BindException },
                )
                val kept = ServiceStatePolicy.bindFailure(modelKept = true, runningContext = reading, detail = "port")
                assertEquals(StatusReason.PORT_IN_USE, kept.reason)
                assertEquals(reading, kept.context)
                val none = ServiceStatePolicy.bindFailure(modelKept = false, runningContext = reading, detail = "port")
                assertEquals(StatusReason.PORT_IN_USE, none.reason)
                assertNull(none.context)
            }
        }
    }

    @Test
    fun theResponseWriteTimeoutOutlastsAGenerationAndIsNotNettysTenSeconds() {
        // Netty's default of 10 s dropped an audio chat request whose first token came later on a CPU; the device check proves it (docs/testing-on-device.md).
        assertEquals(660, OpenAIServer.RESPONSE_WRITE_TIMEOUT_SECONDS)
    }
}

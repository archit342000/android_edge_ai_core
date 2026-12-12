package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class ServingNotificationTest {

    @Test
    fun theLineFollowsTheNetworkSetting() {
        assertEquals(R.string.notification_content, ServingNotification.lineRes(allowNetwork = false))
        assertEquals(R.string.notification_content_network, ServingNotification.lineRes(allowNetwork = true))
    }

    @Test
    fun onlyThePressOpensTheServerTab() {
        assertTrue(ServingNotification.opensServer(MainActivity.ACTION_SHOW_SERVER))
        assertFalse(ServingNotification.opensServer(null))
        assertFalse(ServingNotification.opensServer("android.intent.action.MAIN"))
        assertFalse(ServingNotification.opensServer(InferenceService.ACTION_STOP))
    }

    /** The words of the hand-off's screen "notification" (design `docs/apps/edge.md`). */
    @Test
    fun theWordsAreTheHandOffs() {
        val strings = serviceStrings()
        assertEquals("Edge AI Core is serving", strings["notification_title"])
        assertEquals("Apps on this phone can use the model.", strings["notification_content"])
        assertEquals("Apps on this phone and devices on your network can use the model.", strings["notification_content_network"])
    }

    private fun serviceStrings(): Map<String, String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(STRINGS_FILE))
        val nodes = doc.getElementsByTagName("string")
        return (0 until nodes.length).associate {
            val e = nodes.item(it) as Element
            e.getAttribute("name") to e.textContent
        }
    }

    companion object {
        /** Read from disk, relative to the module directory Gradle runs unit tests in. */
        private const val STRINGS_FILE = "src/main/res/values/strings_service.xml"
    }
}

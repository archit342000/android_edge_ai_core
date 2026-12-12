package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class ServingNotificationTest {

    private fun look(reason: StatusReason, network: Boolean = false) = ServingNotification.look(reason, network)

    @Test
    fun readyServesAndTheLineFollowsTheNetworkSetting() {
        for (reason in listOf(StatusReason.RUNNING, StatusReason.UNSUPPORTED_MODEL_KEPT)) {
            assertEquals(ServingNotification.Look(R.string.notification_title, R.string.notification_content), look(reason, false))
            assertEquals(ServingNotification.Look(R.string.notification_title, R.string.notification_content_network), look(reason, true))
        }
    }

    @Test
    fun startingAndRestartingSayTheModelIsLoadingWhateverTheNetworkSetting() {
        for (reason in StatusReason.entries.filter { it.kind == ServerStatus.STARTING }) {
            for (network in listOf(false, true)) {
                assertEquals(reason.name, ServingNotification.Look(R.string.notification_title_starting, R.string.notification_content_starting), look(reason, network))
            }
        }
    }

    @Test
    fun portInUseSaysSoAndNeverServing() {
        for (network in listOf(false, true)) {
            assertEquals(ServingNotification.Look(R.string.notification_title_failed, R.string.notification_content_port), look(StatusReason.PORT_IN_USE, network))
        }
    }

    @Test
    fun anyOtherFailureCouldNotStartAndNeverServes() {
        for (reason in StatusReason.entries.filter { it.kind == ServerStatus.ERROR && it != StatusReason.PORT_IN_USE }) {
            assertEquals(reason.name, ServingNotification.Look(R.string.notification_title_failed, R.string.notification_content_failed), look(reason))
        }
    }

    @Test
    fun aServiceJustGoneForegroundBeforeItsFirstStatusSaysStarting() {
        // The stale Off status of the last run is what the store holds when the foreground notification is first posted.
        for (reason in StatusReason.entries.filter { it.kind == ServerStatus.OFF }) {
            assertEquals(R.string.notification_title_starting, look(reason).title)
        }
    }

    @Test
    fun noStateButReadySaysServing() {
        for (reason in StatusReason.entries.filter { it.kind != ServerStatus.READY }) {
            assertFalse(reason.name, look(reason, true).title == R.string.notification_title)
        }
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
        assertEquals("Edge AI Core is starting", strings["notification_title_starting"])
        assertEquals("The model is loading.", strings["notification_content_starting"])
        assertEquals("Edge AI Core couldn’t start", strings["notification_title_failed"])
        assertEquals("Couldn’t open port 8080. Open the app to try again.", strings["notification_content_port"])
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

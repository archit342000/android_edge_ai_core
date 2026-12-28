package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The status light is chosen by `ServerStatus.ordinal`, so the enum's order must match the levels of `status_light.xml`. */
class ServerStatusTest {
    @Test
    fun eachKindLightsTheStatusLightLevelOfItsOwnColour() {
        val expected = mapOf(
            ServerStatus.OFF to "@color/console_edge_strong", // .led.off: the strong edge colour, no halo
            ServerStatus.STARTING to "@color/console_led",
            ServerStatus.READY to "@color/console_ok",
            ServerStatus.ERROR to "@color/console_bad",
        )
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/drawable/status_light.xml"))
        val levels = doc.documentElement.childNodes.let { nodes -> (0 until nodes.length).map { nodes.item(it) } }
            .filterIsInstance<Element>()
        // one level more than the kinds: 4 is the amber warn light of the Courier page
        assertEquals(ServerStatus.entries.size + 1, levels.size)
        for (kind in ServerStatus.entries) {
            val level = levels[kind.ordinal]
            assertEquals("maxLevel of $kind", kind.ordinal.toString(), level.getAttribute("android:maxLevel"))
            val solids = level.getElementsByTagName("solid")
            val dot = solids.item(solids.length - 1) as Element
            assertEquals("colour of $kind", expected[kind], dot.getAttribute("android:color"))
        }
        val warn = levels[ServerStatus.entries.size]
        assertEquals("4", warn.getAttribute("android:maxLevel"))
        assertEquals("@color/console_warn", (warn.getElementsByTagName("solid").let { it.item(it.length - 1) } as Element).getAttribute("android:color"))
    }

    @Test
    fun eachReasonBelongsToItsIntendedKind() {
        val expected = mapOf(
            StatusReason.STOPPED to ServerStatus.OFF,
            StatusReason.NO_MODEL to ServerStatus.OFF,
            StatusReason.LOADING_MODEL to ServerStatus.STARTING,
            StatusReason.INITIALIZING to ServerStatus.STARTING,
            StatusReason.VERIFYING to ServerStatus.STARTING,
            StatusReason.GPU_FALLBACK to ServerStatus.STARTING,
            StatusReason.RESTARTING_FOR_NETWORK to ServerStatus.STARTING,
            StatusReason.RUNNING to ServerStatus.READY,
            StatusReason.UNSUPPORTED_MODEL_KEPT to ServerStatus.READY,
            StatusReason.PORT_IN_USE to ServerStatus.ERROR,
            StatusReason.LOAD_FAILED to ServerStatus.ERROR,
            StatusReason.VERIFICATION_FAILED to ServerStatus.ERROR,
            StatusReason.CRASH_LOOP to ServerStatus.ERROR,
            StatusReason.MODEL_MISSING to ServerStatus.ERROR,
            StatusReason.UNSUPPORTED_MODEL to ServerStatus.ERROR,
            StatusReason.PROBE_KILLED to ServerStatus.ERROR,
        )
        assertEquals("every reason is placed", StatusReason.entries.toSet(), expected.keys)
        for ((reason, kind) in expected) {
            assertEquals(reason.name, kind, reason.kind)
            assertEquals(reason.name, kind, ServerStatusSnapshot(reason, "x").kind)
        }
        assertEquals(StatusReason.STOPPED, ServerStatusSnapshot.OFF.reason)
    }
}

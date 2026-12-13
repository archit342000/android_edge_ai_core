package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** The merged manifests (built first by the test task, `app/build.gradle.kts`): the debug hook is debug-only, the one new permission is there. */
class CourierManifestTest {
    private fun names(property: String, tag: String): List<String> {
        val file = File(requireNotNull(System.getProperty(property)) { "$property is not set" })
        assertTrue("merged manifest missing: $file", file.isFile)
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName(tag)
        return (0 until nodes.length).map { (nodes.item(it) as org.w3c.dom.Element).getAttributeNS(ANDROID_NS, "name") }
    }

    @Test
    fun theDebugHookIsInDebugBuildsOnly() {
        assertTrue(names("mergedManifestDebug", "activity").any { it.endsWith(".debug.CourierDebugActivity") })
        assertFalse(names("mergedManifestRelease", "activity").any { it.contains("CourierDebug") })
    }

    @Test
    fun theNetworkStatePermissionIsDeclared() {
        for (property in listOf("mergedManifestDebug", "mergedManifestRelease")) {
            assertTrue(names(property, "uses-permission").contains("android.permission.ACCESS_NETWORK_STATE"))
        }
    }

    @Test
    fun theServiceStillIsNotExportedInRelease() {
        // AEAC-69: the link adds no component, so the service export rule is unchanged.
        assertEquals(1, names("mergedManifestRelease", "service").count { it.endsWith(".InferenceService") })
    }

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}

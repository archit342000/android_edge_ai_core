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
    fun theGatewayOverrideExistsInDebugOnlyAndReleaseAlwaysAnswersNull() {
        val debug = File("src/debug/java/com/aanand/edgeaicore/CourierGatewayOverride.kt").readText()
        assertTrue(debug.contains("courier-gateway-override.txt"))
        val release = File("src/release/java/com/aanand/edgeaicore/CourierGatewayOverride.kt").readText()
        assertTrue(release.contains("fun read(context: Context): String? = null"))
        assertFalse("release must not read a file or a property", Regex("File\\(|getProperty|getenv|SharedPreferences|getStringExtra").containsMatchIn(release))
        // the shared code has no copy of it (a main-source copy would reach release)
        assertFalse(File("src/main/java/com/aanand/edgeaicore/CourierGatewayOverride.kt").exists())
        assertTrue(File("src/main/java/com/aanand/edgeaicore/CourierAndroid.kt").readText().contains("CourierGatewayOverride.read(context)"))
        // the library's own rule for ws:// stays in force: nothing here widens it
        assertFalse(debug.contains("10.0.2.2"))
    }

    @Test
    fun theNetworkStatePermissionIsDeclared() {
        for (property in listOf("mergedManifestDebug", "mergedManifestRelease")) {
            assertTrue(names(property, "uses-permission").contains("android.permission.ACCESS_NETWORK_STATE"))
        }
    }

    @Test
    fun noCameraPermissionIsAsked() {
        // The pairing scanner is Google's own screen (AEAC-72): the app never opens the camera, so neither build asks for it.
        for (property in listOf("mergedManifestDebug", "mergedManifestRelease")) {
            assertFalse(names(property, "uses-permission").any { it.contains("CAMERA") })
        }
    }

    @Test
    fun theCourierSettingIsLeftOutOfBackups() {
        for (name in listOf("backup_rules.xml", "data_extraction_rules.xml")) {
            val text = File("src/main/res/xml/$name").readText()
            assertTrue("$name must exclude the Courier prefs", text.contains("""path="edge_ai_core_courier.xml""""))
        }
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("@xml/backup_rules") && manifest.contains("@xml/data_extraction_rules"))
        // the file name the rules exclude is the one CourierSetting writes
        assertTrue(File("src/main/java/com/aanand/edgeaicore/CourierSetting.kt").readText().contains("\"edge_ai_core_courier\""))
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

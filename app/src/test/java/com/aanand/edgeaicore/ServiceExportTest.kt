package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * `InferenceService` is exported in debug builds only, so `scripts/device.sh` can start it from the adb shell, and is not
 * exported in release (`docs/pitfalls.md` 10, `docs/standards/security.md`). The Gradle test task builds both merged
 * manifests first and passes their paths (`app/build.gradle.kts`).
 */
class ServiceExportTest {
    private fun exportedOf(property: String): String {
        val file = File(requireNotNull(System.getProperty(property)) { "$property is not set" })
        assertTrue("merged manifest missing: $file", file.isFile)
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(file)
        val services = doc.getElementsByTagName("service")
        for (i in 0 until services.length) {
            val node = services.item(i) as org.w3c.dom.Element
            if (node.getAttributeNS(ANDROID_NS, "name").endsWith(".InferenceService")) {
                return node.getAttributeNS(ANDROID_NS, "exported")
            }
        }
        throw AssertionError("InferenceService not found in $file")
    }

    @Test
    fun releaseDoesNotExportTheService() {
        assertEquals("false", exportedOf("mergedManifestRelease"))
    }

    @Test
    fun debugExportsTheService() {
        assertEquals("true", exportedOf("mergedManifestDebug"))
    }

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}

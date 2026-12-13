package com.aanand.edgeaicore

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CourierRosterStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun nothingSavedLoadsNull() {
        assertNull(FileSourceRosterStore(File(tmp.root, "roster.json")).load())
    }

    @Test
    fun aSavedDocumentIsReadBackAfterARestartAndTheNewestWins() {
        val file = File(tmp.root, "dir/roster.json")
        FileSourceRosterStore(file).save("v1".toByteArray())
        FileSourceRosterStore(file).save("v2".toByteArray())
        assertArrayEquals("v2".toByteArray(), FileSourceRosterStore(file).load())
    }

    @Test
    fun noTemporaryFileStaysBehind() {
        val file = File(tmp.root, "roster.json")
        FileSourceRosterStore(file).save("v1".toByteArray())
        assertTrue(tmp.root.list().orEmpty().toList() == listOf("roster.json"))
    }
}

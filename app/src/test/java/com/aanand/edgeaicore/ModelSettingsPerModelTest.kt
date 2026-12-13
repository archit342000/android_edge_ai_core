package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A model's settings are fields of its own registry entry (stored by model id), and removing a model deletes only the app's own copy. */
class ModelSettingsPerModelTest {
    @get:Rule val folder = TemporaryFolder()
    private val store = MemoryRegistryStore()

    @Test
    fun settingsAreStoredPerModelId() {
        val registry = ModelRegistry(store)
        registry.add(chatEntry("a"))
        registry.add(chatEntry("b"))
        registry.update("a") { it.copy(backend = "NPU", maxNumTokens = 2048, speculative = "OFF", visionBackend = "CPU", audioBackend = "GPU") }
        val a = registry.get("a")!!
        val b = registry.get("b")!!
        assertEquals(listOf("NPU", 2048, "OFF", "CPU", "GPU"), listOf(a.backend, a.maxNumTokens, a.speculative, a.visionBackend, a.audioBackend))
        assertEquals("CPU", b.backend)
        assertNull(b.maxNumTokens)
        assertNull(b.speculative)
    }

    @Test
    fun settingsSurviveARestartOfTheRegistry() {
        ModelRegistry(store).apply {
            add(chatEntry("a"))
            update("a") { it.copy(maxNumTokens = 4096, backend = "GPU") }
        }
        val again = ModelRegistry(store).get("a")!!
        assertEquals(4096, again.maxNumTokens)
        assertEquals("GPU", again.backend)
    }

    @Test
    fun changingAGoneModelsSettingIsRefused() {
        val registry = ModelRegistry(store)
        try {
            registry.update("gone") { it.copy(backend = "CPU") }
            org.junit.Assert.fail("expected UnknownModelException")
        } catch (e: UnknownModelException) {
            assertEquals("gone", e.id)
        }
    }

    @Test
    fun removingDeletesTheAppsCopyOnly() {
        val files = folder.newFolder("files")
        val copy = java.io.File(files, "own.litertlm").apply { writeText("x") }
        val original = folder.newFile("original.litertlm")
        val registry = ModelRegistry(store)
        registry.add(chatEntry("own", path = copy.absolutePath))
        registry.add(chatEntry("orig", path = original.absolutePath))
        assertTrue(registry.remove("own").deleteOwnCopy(files))
        assertFalse(copy.exists())
        registry.remove("orig").deleteOwnCopy(files)
        assertTrue("a file outside the app's files is never touched", original.exists())
        assertTrue(registry.snapshot().isEmpty())
    }

    @Test
    fun anEntryWhoseFileIsGoneIsStillRemoved() {
        val files = folder.newFolder("files")
        val registry = ModelRegistry(store)
        registry.add(chatEntry("lost", path = java.io.File(files, "lost.litertlm").absolutePath))
        assertTrue(registry.remove("lost").deleteOwnCopy(files))
        assertNull(registry.get("lost"))
    }

    @Test
    fun aModelThatIsLoadedIsNotRemovedUntilItIsUnloaded() {
        val registry = ModelRegistry(store)
        registry.add(chatEntry("a"))
        registry.setState("a", EntryState.READY)
        try {
            registry.remove("a")
            org.junit.Assert.fail("expected ModelInUseException")
        } catch (e: ModelInUseException) {
            assertEquals("a", e.id)
        }
        registry.setState("a", EntryState.UNLOADED)
        registry.remove("a")
        assertNull(registry.get("a"))
    }
}

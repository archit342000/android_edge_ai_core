package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ModelRegistryTest {
    private val store = MemoryRegistryStore()
    private fun registry() = ModelRegistry(store)

    @Test
    fun anAddedEntryIsInTheSnapshot() {
        val registry = registry()
        registry.add(chatEntry("a"))
        registry.add(embeddingEntry("b"))
        assertEquals(listOf("a", "b"), registry.snapshot().map { it.id })
        assertEquals(EntryKind.EMBEDDING, registry.get("b")?.kind)
    }

    @Test
    fun aDuplicateIdIsRefusedAndTheExistingEntryIsUnchanged() {
        val registry = registry()
        val first = chatEntry("a", path = "/one/a.litertlm", keep = true)
        registry.add(first)
        try {
            registry.add(embeddingEntry("a", path = "/two/a.bin"))
            fail("expected DuplicateModelException")
        } catch (e: DuplicateModelException) {
            assertEquals("a", e.id)
            assertTrue(e.message!!.contains("already added"))
        }
        assertEquals(listOf(first), registry.snapshot())
        assertEquals(listOf(first), store.stored)
    }

    @Test
    fun entriesPersistAndReloadWithoutTheirRuntimeState() {
        val registry = registry()
        registry.add(chatEntry("a", keep = true))
        registry.setState("a", EntryState.READY)
        registry.add(embeddingEntry("b"))
        registry.setRefused("b", "short", 10, 20)
        val reloaded = ModelRegistry(store)
        assertEquals(listOf("a", "b"), reloaded.snapshot().map { it.id })
        assertTrue(reloaded.snapshot().all { it.state == EntryState.UNLOADED && it.failureReason == null && it.refusedFreeBytes == null })
        assertTrue(reloaded.get("a")!!.keepLoaded)
        assertEquals(4, reloaded.get("b")!!.dimension)
    }

    @Test
    fun aModelIsRemovedOnlyAfterItIsUnloaded() {
        val registry = registry()
        registry.add(chatEntry("a"))
        for (busy in listOf(EntryState.LOADING, EntryState.READY)) {
            registry.setState("a", busy)
            try {
                registry.remove("a")
                fail("expected ModelInUseException while $busy")
            } catch (e: ModelInUseException) {
                assertEquals("a", e.id)
            }
            assertEquals(1, registry.snapshot().size)
        }
        registry.setState("a", EntryState.UNLOADED)
        assertEquals("a", registry.remove("a").id)
        assertTrue(registry.snapshot().isEmpty())
        assertTrue(store.stored.isEmpty())
    }

    @Test
    fun aFailedEntryKeepsItsReasonAndAnyOtherStateDropsIt() {
        val registry = registry()
        registry.add(chatEntry("a"))
        registry.setState("a", EntryState.FAILED, "broken")
        assertEquals("broken", registry.get("a")?.failureReason)
        registry.setState("a", EntryState.READY, "ignored")
        assertNull(registry.get("a")?.failureReason)
    }

    @Test
    fun aRefusalCarriesBothFigures() {
        val registry = registry()
        registry.add(chatEntry("a"))
        registry.setRefused("a", "short", freeBytes = 5, neededBytes = 9)
        val entry = registry.get("a")!!
        assertEquals(EntryState.FAILED, entry.state)
        assertEquals(5L, entry.refusedFreeBytes)
        assertEquals(9L, entry.refusedNeededBytes)
        registry.setState("a", EntryState.LOADING)
        assertNull(registry.get("a")!!.refusedFreeBytes)
    }

    @Test
    fun theKeepLoadedSetIsTheEntriesWithTheFlag() {
        val registry = registry()
        registry.add(chatEntry("a", keep = true))
        registry.add(chatEntry("b"))
        registry.add(embeddingEntry("c", keep = true))
        assertEquals(listOf("a", "c"), registry.keepLoaded().map { it.id })
        registry.setKeepLoaded("a", false)
        assertEquals(listOf("c"), registry.keepLoaded().map { it.id })
    }

    @Test
    fun listenersSeeEveryChange() {
        val registry = registry()
        val seen = mutableListOf<Int>()
        registry.addListener { seen.add(it.size) }
        registry.add(chatEntry("a"))
        registry.add(chatEntry("b"))
        registry.setState("a", EntryState.READY)
        assertEquals(listOf(1, 2, 2), seen)
    }

    private val legacy = LegacySavedModel("/files/old.litertlm", "CPU", 8192, "ON", "CPU", null)
    private fun describe(l: LegacySavedModel) =
        ModelEntry("old", EntryKind.CHAT, l.path, 123, backend = l.backend ?: "GPU", maxNumTokens = l.maxNumTokens, speculative = l.speculative)

    @Test
    fun theSavedModelOf300BecomesOneKeepLoadedEntryOnce() {
        val registry = registry()
        val made = registry.migrateLegacy(legacy, ::describe)
        assertEquals("old", made?.id)
        val entry = registry.get("old")!!
        assertTrue(entry.keepLoaded)
        assertEquals(8192, entry.maxNumTokens)
        assertEquals("ON", entry.speculative)
        assertTrue(store.legacyMigrated)
        // Again: nothing is added twice, and a registry read later does not migrate again
        assertNull(registry.migrateLegacy(legacy, ::describe))
        assertEquals(1, registry.snapshot().size)
        assertTrue(ModelRegistry(store).keepLoaded().single().keepLoaded)
    }

    @Test
    fun noSavedModelMigratesToAnEmptyListAndIsDone() {
        val registry = registry()
        assertNull(registry.migrateLegacy(null, ::describe))
        assertTrue(registry.snapshot().isEmpty())
        assertTrue(store.legacyMigrated)
    }

    @Test
    fun aModelThatCannotBeDescribedAddsNothing() {
        val registry = registry()
        assertNull(registry.migrateLegacy(legacy) { null })
        assertTrue(registry.snapshot().isEmpty())
        assertTrue(store.legacyMigrated)
    }

    @Test
    fun entryForReadsKindInputsAndDimensionFromTheCapabilities() {
        val caps = ModelCapabilities(ModelKind.EMBEDDING, supportsText = true, supportsVision = false, supportsAudio = false, embeddingDimension = 768)
        val entry = ModelRegistry.entryFor("/files/embeddinggemma-2-740m.litertlm", 42, caps, "CPU")!!
        assertEquals("embeddinggemma-2-740m", entry.id)
        assertEquals(EntryKind.EMBEDDING, entry.kind)
        assertEquals(768, entry.dimension)
        assertEquals(42L, entry.sizeBytes)
        assertEquals(InputModes(text = true), entry.inputs)
        assertNull(ModelRegistry.entryFor("/x.bin", 1, caps.copy(kind = ModelKind.UNKNOWN), "CPU"))
    }

    @Test
    fun resetStatesMakesEveryEntryUnloaded() {
        val registry = registry()
        registry.add(chatEntry("a"))
        registry.setState("a", EntryState.READY)
        registry.resetStates()
        assertFalse(registry.snapshot().any { it.state != EntryState.UNLOADED })
    }

    @get:org.junit.Rule
    val tmp = org.junit.rules.TemporaryFolder()

    @Test
    fun onlyTheAppsOwnCopyOfAFileIsDeleted() {
        val files = tmp.newFolder("files")
        val own = java.io.File(files, "own.litertlm").also { it.writeText("x") }
        val foreign = tmp.newFile("foreign.litertlm")
        assertTrue(chatEntry("own", path = own.absolutePath).deleteOwnCopy(files))
        assertFalse(own.exists())
        assertFalse(chatEntry("foreign", path = foreign.absolutePath).deleteOwnCopy(files))
        assertTrue(foreign.exists())
        assertTrue(chatEntry("gone", path = java.io.File(files, "gone.litertlm").absolutePath).deleteOwnCopy(files))
    }

    @Test
    fun theBackendAModelRunsOnIsARuntimeFactSetAfterReadyAndClearedWithTheState() {
        val registry = registry()
        registry.add(chatEntry("a"))
        registry.setState("a", EntryState.READY)
        registry.setActiveBackend("a", "CPU")
        assertEquals("CPU", registry.get("a")?.activeBackend)
        assertNull(ModelRegistry(store).get("a")?.activeBackend)
        registry.setState("a", EntryState.UNLOADED)
        assertNull(registry.get("a")?.activeBackend)
    }
}

package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the Models tab shows (screens `models`, `models-empty`, `models-adding`, `models-duplicate`), decided in [ModelsPolicy]. */
class ModelsPolicyTest {
    private val mb = 1000L * 1000
    private fun entry(
        id: String, kind: EntryKind = EntryKind.CHAT, state: EntryState = EntryState.UNLOADED, size: Long = 600 * mb, reason: String? = null,
        backend: String = "GPU", refused: Pair<Long, Long>? = null,
    ) = ModelEntry(
        id = id, kind = kind, path = "/files/$id.litertlm", sizeBytes = size, backend = backend, state = state, failureReason = reason,
        refusedFreeBytes = refused?.first, refusedNeededBytes = refused?.second,
    )

    @Test
    fun theModelsAreGroupedUnderChatThenEmbeddingWhateverTheOrderAdded() {
        val sections = ModelsPolicy.sections(
            listOf(entry("emb", EntryKind.EMBEDDING), entry("a"), entry("b")), adding = null,
        )
        assertEquals(listOf(EntryKind.CHAT, EntryKind.EMBEDDING), sections.map { it.kind })
        assertEquals(listOf("a", "b"), sections[0].rows.map { it.id })
        assertEquals(listOf("emb"), sections[1].rows.map { it.id })
    }

    @Test
    fun aKindWithNoModelIsLeftOutAndNoModelsMeansNoSections() {
        val chatOnly = ModelsPolicy.sections(listOf(entry("a")), null)
        assertEquals(listOf(EntryKind.CHAT), chatOnly.map { it.kind })
        assertTrue(ModelsPolicy.sections(emptyList(), null).isEmpty())
    }

    @Test
    fun theStateOfARowFollowsTheRegistry() {
        assertEquals(RowState.ReadyOn("CPU"), ModelsPolicy.state(entry("a", state = EntryState.READY, backend = "CPU")))
        assertEquals(RowState.LoadingOn("GPU"), ModelsPolicy.state(entry("a", state = EntryState.LOADING)))
        // After a GPU to CPU fallback the row says where the model really runs.
        assertEquals(RowState.ReadyOn("CPU"), ModelsPolicy.state(entry("a", state = EntryState.READY, backend = "GPU").copy(activeBackend = "CPU")))
        assertEquals(RowState.NotLoaded, ModelsPolicy.state(entry("a")))
        assertEquals(RowState.CouldntLoad("It broke."), ModelsPolicy.state(entry("a", state = EntryState.FAILED, reason = "It broke.")))
        assertEquals(RowState.CouldntLoad(""), ModelsPolicy.state(entry("a", state = EntryState.FAILED)))
    }

    @Test
    fun aLoadRefusedForMemoryIsItsOwnStateNotAFailureWithAReason() {
        val refused = entry("a", state = EntryState.FAILED, reason = "Not enough free memory", refused = 1L to 2L)
        assertEquals(RowState.NotEnoughMemory, ModelsPolicy.state(refused))
    }

    @Test
    fun aRowCarriesItsSizeAsAFigure() {
        assertEquals("586 MB", ModelsPolicy.row(entry("a", size = 586 * mb)).size)
        assertEquals("3.6 GB", ModelsPolicy.row(entry("a", size = 3_600_000_000L)).size)
    }

    @Test
    fun theSecondLineJoinsKindSizeAndStateWithTheMiddleDot() {
        assertEquals("Chat · 3.6 GB · Ready on GPU", ModelsPolicy.secondLine("Chat", "3.6 GB", "Ready on GPU"))
    }

    @Test
    fun aFileBeingCopiedIsARowUnderItsKindAtTheEndWithHowFarItIs() {
        val adding = AddingModel("embeddinggemma-2-740m", EntryKind.EMBEDDING, 210 * mb, 485 * mb)
        val sections = ModelsPolicy.sections(listOf(entry("a")), adding)
        val copyingRow = sections.single { it.kind == EntryKind.EMBEDDING }.rows.single()
        assertEquals("embeddinggemma-2-740m", copyingRow.id)
        assertEquals(RowState.Copying("210 of 485 MB", 432), copyingRow.state)
    }

    @Test
    fun aCopyJoinsItsKindsRowsAfterTheModelsThatAreThere() {
        val adding = AddingModel("b", EntryKind.CHAT, 1, 10)
        val rows = ModelsPolicy.sections(listOf(entry("a")), adding).single().rows
        assertEquals(listOf("a", "b"), rows.map { it.id })
    }

    @Test
    fun aCopyIsNotListedTwiceOnceTheRegistryHoldsItsModel() {
        val adding = AddingModel("a", EntryKind.CHAT, 10, 10)
        assertEquals(listOf("a"), ModelsPolicy.sections(listOf(entry("a")), adding).single().rows.map { it.id })
    }

    @Test
    fun aCopyWhoseSizeIsUnknownHasNoBarPositionAndShowsWhatIsCopied() {
        assertEquals(-1, ModelsPolicy.permille(5, -1))
        val row = ModelsPolicy.sections(emptyList(), AddingModel("a", EntryKind.CHAT, 5 * mb, -1)).single().rows.single()
        assertEquals(RowState.Copying("5 MB", -1), row.state)
        assertEquals(0, ModelsPolicy.permille(0, 10))
        assertEquals(1000, ModelsPolicy.permille(20, 10))
    }

    @Test
    fun aLongListIsRuledAndAShortOneIsBoxed() {
        val few = ModelsPolicy.sections((1..ModelsPolicy.RULED_AFTER_ROWS).map { entry("m$it") }, null)
        assertFalse(ModelsPolicy.ruled(few))
        val many = ModelsPolicy.sections((1..ModelsPolicy.RULED_AFTER_ROWS + 1).map { entry("m$it", if (it % 2 == 0) EntryKind.CHAT else EntryKind.EMBEDDING) }, null)
        assertTrue(ModelsPolicy.ruled(many))
    }

    @Test
    fun aFileNameLosesItsPathSeparatorsAndDotDots() {
        assertEquals("model.litertlm", ModelsPolicy.cleanFileName("../../etc/model.litertlm"))
        assertEquals("model.litertlm", ModelsPolicy.cleanFileName("..\\..\\model.litertlm"))
        assertEquals("evil.litertlm", ModelsPolicy.cleanFileName("a/b/../evil.litertlm"))
        assertEquals("a.litertlm", ModelsPolicy.cleanFileName("a..litertlm"))
        assertEquals("gemma-4-e4b.litertlm", ModelsPolicy.cleanFileName("/storage/emulated/0/Download/gemma-4-e4b.litertlm"))
    }

    @Test
    fun aNameWithNoKnownExtensionGetsLitertlmAndAKnownOneIsKept() {
        assertEquals("notes.litertlm", ModelsPolicy.cleanFileName("notes"))
        assertEquals("a.bin", ModelsPolicy.cleanFileName("a.bin"))
        assertEquals("a.tflite", ModelsPolicy.cleanFileName("a.tflite"))
    }

    @Test
    fun aNameWithNothingUsableBecomesTheFallbackName() {
        for (raw in listOf(null, "", "   ", "..", "../", "/", "...", "\u0000")) {
            assertEquals(raw ?: "null", ModelsPolicy.FALLBACK_NAME, ModelsPolicy.cleanFileName(raw))
        }
    }

    @Test
    fun theIdIsTheCleanedNameWithoutItsExtension() {
        assertEquals("gemma-4-e4b", ModelsPolicy.idOf("../gemma-4-e4b.litertlm"))
        assertEquals("notes", ModelsPolicy.idOf("notes"))
    }

    @Test
    fun aFileWhoseIdIsTakenIsRefusedAndAFreeOneIsNot() {
        assertEquals(AddRefusal.AlreadyAdded("gemma-4-e4b"), ModelsPolicy.refusalFor("gemma-4-e4b.litertlm", listOf("gemma-4-e4b")))
        // The refusal is for the id the cleaned name makes, not for the path the picker gave.
        assertEquals(AddRefusal.AlreadyAdded("gemma-4-e4b"), ModelsPolicy.refusalFor("../x/gemma-4-e4b.litertlm", listOf("gemma-4-e4b")))
        assertNull(ModelsPolicy.refusalFor("other.litertlm", listOf("gemma-4-e4b")))
    }

    @Test
    fun thePhoneMemoryIsTwoFiguresAndNoneWhenTheTotalIsUnknown() {
        val gb = 1000L * mb
        assertEquals("4.2 GB" to "7.6 GB", ModelsPolicy.memoryFigures(PhoneMemory((4.2 * gb).toLong(), (7.6 * gb).toLong())))
        assertNull(ModelsPolicy.memoryFigures(PhoneMemory(1, 0)))
        // Free is never more than the total.
        assertEquals("1.0 GB" to "1.0 GB", ModelsPolicy.memoryFigures(PhoneMemory(2 * gb, gb)))
    }

    @Test
    fun onlyAFileThatStartsWithLiteRtLmsMagicIsWorthCopying() {
        assertTrue(ModelsPolicy.isModelHeader("LITERTLM\u0001\u0000".toByteArray(Charsets.ISO_8859_1)))
        assertTrue(ModelsPolicy.isModelHeader("LITERTLM".toByteArray(Charsets.US_ASCII)))
        assertFalse(ModelsPolicy.isModelHeader("LITERTL".toByteArray(Charsets.US_ASCII)))
        assertFalse(ModelsPolicy.isModelHeader(ByteArray(0)))
        assertFalse(ModelsPolicy.isModelHeader(ByteArray(64) { 7 }))
        assertFalse(ModelsPolicy.isModelHeader("litertlm".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun theServerSwitchStartsAChatModelKeptLoadedFirstAndNeverAnEmbeddingOne() {
        assertNull(ModelsPolicy.startEntry(emptyList()))
        assertNull(ModelsPolicy.startEntry(listOf(entry("e", EntryKind.EMBEDDING))))
        val a = entry("a"); val b = entry("b").copy(keepLoaded = true)
        assertEquals("a", ModelsPolicy.startEntry(listOf(entry("e", EntryKind.EMBEDDING), a, b.copy(keepLoaded = false)))?.id)
        assertEquals("b", ModelsPolicy.startEntry(listOf(a, b))?.id)
    }

    @Test
    fun theServerSwitchRunsWithAnyModelOfEitherKindAndNotWithNone() {
        assertFalse(ModelsPolicy.canRunServer(emptyList()))
        assertTrue(ModelsPolicy.canRunServer(listOf(entry("e", EntryKind.EMBEDDING))))
        assertTrue(ModelsPolicy.canRunServer(listOf(entry("a"))))
    }

    @Test
    fun anEmbeddingModelAloneIsKeptLoadedForTheStartAndOnlyWhenNothingElseStartsOrIsKept() {
        val e = entry("e", EntryKind.EMBEDDING)
        assertNull(ModelsPolicy.embeddingToKeep(emptyList()))
        assertEquals("e", ModelsPolicy.embeddingToKeep(listOf(e))?.id)
        assertEquals("e", ModelsPolicy.embeddingToKeep(listOf(e, entry("e2", EntryKind.EMBEDDING)))?.id)
        assertNull(ModelsPolicy.embeddingToKeep(listOf(e, entry("a"))))
        assertNull(ModelsPolicy.embeddingToKeep(listOf(e.copy(keepLoaded = true))))
        assertNull(ModelsPolicy.embeddingToKeep(listOf(e, entry("other", EntryKind.EMBEDDING).copy(keepLoaded = true))))
    }
}

package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a model's page shows (edge.mjs model-chat, model-embedding, model-memory): its facts, Keep loaded, settings, and how a model is removed. */
class ModelPagePolicyTest {
    private val gib = 1024L * 1024 * 1024
    private val server = ServerContext(
        modelId = "chat", declared = 4096, dynamic = true, tokens = 131072, fit = ContextFit.WITHIN,
        runs = RunsWith("GPU", "adaptive", "GPU", "CPU"),
    )

    private fun labels(facts: List<Fact>) = facts.map { it.label }

    @Test
    fun aChatModelHasKindAppsAskForSizeAndTakes() {
        val entry = chatEntry("chat").copy(inputs = InputModes(text = true, image = true, audio = true))
        val facts = ModelPagePolicy.facts(entry, null)
        assertEquals(listOf(FactLabel.KIND, FactLabel.APPS_ASK_FOR, FactLabel.SIZE, FactLabel.TAKES), labels(facts))
        assertEquals(FactValue.Id("chat"), facts[1].value)
        assertEquals(FactValue.Takes(TakesWords.TEXT_PICTURES_SOUND), facts[3].value)
    }

    @Test
    fun theLoadedChatModelAlsoShowsItsContextFacts() {
        val facts = ModelPagePolicy.facts(chatEntry("chat"), server)
        assertEquals(
            listOf(FactLabel.KIND, FactLabel.APPS_ASK_FOR, FactLabel.SIZE, FactLabel.TAKES, FactLabel.CONTEXT_SIZE, FactLabel.MODEL_ALLOWS, FactLabel.ALSO_RUNNING),
            labels(facts),
        )
    }

    @Test
    fun theContextFactsBelongToTheModelTheServerReportsOn() {
        val facts = ModelPagePolicy.facts(chatEntry("other"), server)
        assertEquals(4, facts.size)
    }

    @Test
    fun alsoRunningIsLeftOutWhenNothingElseRuns() {
        val plain = server.copy(runs = RunsWith("CPU", null, null, null))
        assertFalse(FactLabel.ALSO_RUNNING in labels(ModelPagePolicy.facts(chatEntry("chat"), plain)))
    }

    @Test
    fun anEmbeddingModelShowsItsVectorLengthAndNoContextFacts() {
        val facts = ModelPagePolicy.facts(embeddingEntry("embed", dimension = 768), server.copy(modelId = "embed"))
        assertEquals(listOf(FactLabel.KIND, FactLabel.APPS_ASK_FOR, FactLabel.SIZE, FactLabel.TAKES, FactLabel.VECTOR_LENGTH), labels(facts))
        assertEquals(FactValue.VectorLength(listOf(768, 512, 256, 128)), facts.last().value)
    }

    @Test
    fun anEmbeddingModelWithNoKnownDimensionHasNoVectorLength() {
        val entry = embeddingEntry("embed").copy(dimension = null)
        assertFalse(FactLabel.VECTOR_LENGTH in labels(ModelPagePolicy.facts(entry, null)))
    }

    @Test
    fun vectorSizesAreTheModelsOwnThenTheShorterOnesItGivesWhenAsked() {
        assertEquals(listOf(768, 512, 256, 128), ModelPagePolicy.vectorSizes(768))
        assertEquals(listOf(512, 256, 128), ModelPagePolicy.vectorSizes(512))
        assertEquals(listOf(128), ModelPagePolicy.vectorSizes(128))
        assertEquals(listOf(300, 256, 128), ModelPagePolicy.vectorSizes(300))
    }

    @Test
    fun takesFollowsTheFilesInputModes() {
        fun takes(kind: EntryKind, image: Boolean, audio: Boolean) =
            ModelPagePolicy.takes(chatEntry().copy(kind = kind, inputs = InputModes(true, image, audio)))
        assertEquals(TakesWords.TEXT, takes(EntryKind.CHAT, false, false))
        assertEquals(TakesWords.TEXT_PICTURES, takes(EntryKind.CHAT, true, false))
        assertEquals(TakesWords.TEXT_SOUND, takes(EntryKind.CHAT, false, true))
        assertEquals(TakesWords.TEXT_PICTURES_SOUND, takes(EntryKind.CHAT, true, true))
        // An embedding model with image input also takes video (the app reads it as frames, AEAC-60).
        assertEquals(TakesWords.TEXT_PICTURES_SOUND_VIDEO, takes(EntryKind.EMBEDDING, true, true))
        assertEquals(TakesWords.TEXT_PICTURES_VIDEO, takes(EntryKind.EMBEDDING, true, false))
        assertEquals(TakesWords.TEXT_SOUND, takes(EntryKind.EMBEDDING, false, true))
        assertEquals(TakesWords.TEXT, takes(EntryKind.EMBEDDING, false, false))
    }

    @Test
    fun onlyTheEmbeddingTakesWordsMentionVideo() {
        assertEquals("Text, pictures and sound", StringResources.get("strings_models.xml", "takes_text_pictures_sound"))
        assertEquals("Text, pictures, sound and video", StringResources.get("strings_models.xml", "takes_text_pictures_sound_video"))
        assertEquals("Text, pictures and video", StringResources.get("strings_models.xml", "takes_text_pictures_video"))
        for (name in listOf("takes_text", "takes_text_pictures", "takes_text_sound", "takes_text_pictures_sound")) {
            assertFalse(name, StringResources.get("strings_models.xml", name).contains("video"))
        }
    }

    @Test
    fun aChatModelHasFiveSettingsAndAnEmbeddingModelBackendAndTheEncoders() {
        assertEquals(
            listOf(ModelSetting.BACKEND, ModelSetting.CONTEXT_SIZE, ModelSetting.SPECULATIVE, ModelSetting.VISION_ENCODER, ModelSetting.AUDIO_ENCODER),
            ModelPagePolicy.settings(EntryKind.CHAT),
        )
        assertEquals(
            listOf(ModelSetting.BACKEND, ModelSetting.VISION_ENCODER, ModelSetting.AUDIO_ENCODER),
            ModelPagePolicy.settings(EntryKind.EMBEDDING),
        )
    }

    @Test
    fun keepLoadedFollowsTheEntryState() {
        val ready = chatEntry("c", keep = true).copy(state = EntryState.READY, activeBackend = "GPU")
        assertEquals(KeepLoadedLook(true, false, KeepLine.Ready("GPU", true)), ModelPagePolicy.keepLoaded(ready, 8 * gib))
        assertEquals(KeepLine.Ready("GPU", false), ModelPagePolicy.keepLoaded(ready.copy(keepLoaded = false), 8 * gib).line)
        assertEquals(KeepLine.Loading("CPU"), ModelPagePolicy.keepLoaded(chatEntry("c").copy(state = EntryState.LOADING), 8 * gib).line)
        assertEquals(KeepLoadedLook(false, false, KeepLine.NotLoaded(false)), ModelPagePolicy.keepLoaded(chatEntry("c"), 8 * gib))
        assertEquals(KeepLine.NotLoaded(true), ModelPagePolicy.keepLoaded(chatEntry("c", keep = true), 8 * gib).line)
        val failed = chatEntry("c", keep = true).copy(state = EntryState.FAILED, failureReason = "The model file is missing")
        assertEquals(KeepLoadedLook(true, false, KeepLine.Failed("The model file is missing")), ModelPagePolicy.keepLoaded(failed, 8 * gib))
    }

    @Test
    fun aMemoryRefusalTakesTheOffLookWithBothFigures() {
        val refused = chatEntry("small", keep = true).copy(
            state = EntryState.FAILED, failureReason = "Not enough memory", refusedFreeBytes = 600_000_000L, refusedNeededBytes = 1_200_000_000L,
        )
        val look = ModelPagePolicy.keepLoaded(refused, freeNowBytes = 600_000_000L)
        assertFalse(look.checked)
        assertTrue(look.offLook)
        assertEquals(KeepLine.NotEnoughMemory(600_000_000L, 1_200_000_000L), look.line)
    }

    @Test
    fun aMemoryRefusalLiftsOnceMemoryIsEnoughAgain() {
        val refused = chatEntry("small", keep = true).copy(
            state = EntryState.FAILED, failureReason = "Not enough memory", refusedFreeBytes = 600_000_000L, refusedNeededBytes = 1_200_000_000L,
        )
        val look = ModelPagePolicy.keepLoaded(refused, freeNowBytes = 8 * gib)
        assertFalse(look.offLook)
        assertTrue(look.line is KeepLine.Failed)
    }

    @Test
    fun theMemoryLineWordsGiveBothFiguresInThousands() {
        val words = StringResources.get("strings_models.xml", "keep_line_no_memory")
        assertEquals(
            "Not enough memory: 600 MB free, and it needs about 1.2 GB. Unload another model first.",
            words.replace("%1\$s", ModelCopyFigures.size(600_000_000L)).replace("%2\$s", ModelCopyFigures.size(1_200_000_000L)),
        )
    }

    @Test
    fun theKeepLoadedLinesAreTheHandOffsWords() {
        assertEquals("Ready on %1\$s. Loads again whenever the server starts.", StringResources.get("strings_models.xml", "keep_line_ready_keep"))
        assertEquals("Applies the next time this model loads.", StringResources.get("strings_models.xml", "model_settings_note"))
        assertEquals(
            "Remove %1\$s and delete its copy? Apps asking for it will get “model not found”.",
            StringResources.get("strings_models.xml", "remove_question"),
        )
    }

    @Test
    fun theServerRunsWhileStartingOrReady() {
        assertTrue(ModelPagePolicy.serverRuns(ServerStatus.READY))
        assertTrue(ModelPagePolicy.serverRuns(ServerStatus.STARTING))
        assertFalse(ModelPagePolicy.serverRuns(ServerStatus.OFF))
        assertFalse(ModelPagePolicy.serverRuns(ServerStatus.ERROR))
    }

    @Test
    fun aLoadingOrLoadedModelIsUnloadedBeforeItIsRemoved() {
        assertTrue(ModelPagePolicy.needsUnloadBeforeRemoval(chatEntry().copy(state = EntryState.READY)))
        assertTrue(ModelPagePolicy.needsUnloadBeforeRemoval(chatEntry().copy(state = EntryState.LOADING)))
        assertFalse(ModelPagePolicy.needsUnloadBeforeRemoval(chatEntry()))
        assertFalse(ModelPagePolicy.needsUnloadBeforeRemoval(chatEntry().copy(state = EntryState.FAILED)))
    }

    @Test
    fun oldSettingsGoToTheModelOfTheOldPathOrTheFirstChatModel() {
        val a = chatEntry("a", path = "/f/a.litertlm")
        val b = chatEntry("b", path = "/f/b.litertlm", keep = true)
        assertEquals("a", ModelSettingsMigration.target(listOf(a, b), "/f/a.litertlm")?.id)
        assertEquals("b", ModelSettingsMigration.target(listOf(a, b), null)?.id)
        assertNull(ModelSettingsMigration.target(listOf(embeddingEntry("e")), null))
    }

    @Test
    fun migratingSetsEachSavedSettingAndAZeroContextSizeIsTheModelsOwn() {
        val entry = chatEntry("a").copy(maxNumTokens = 2048, backend = "GPU")
        val moved = ModelSettingsMigration.apply(entry, LegacyUiSettings("CPU", 0, "OFF", null, "GPU"))
        assertEquals("CPU", moved.backend)
        assertNull(moved.maxNumTokens)
        assertEquals("OFF", moved.speculative)
        assertNull(moved.visionBackend)
        assertEquals("GPU", moved.audioBackend)
        assertEquals(entry, ModelSettingsMigration.apply(entry, LegacyUiSettings(null, null, null, null, null)))
    }
}

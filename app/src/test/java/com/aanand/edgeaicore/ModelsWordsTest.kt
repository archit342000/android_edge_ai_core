package com.aanand.edgeaicore

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Locale

/** The Models tab's words, in the hand-off's English (Console at Rest `docs/apps/edge.md`, group Models), read from the string resources. */
class ModelsWordsTest {
    private fun models(name: String, vararg args: Any) = String.format(Locale.US, StringResources.get("strings_models.xml", name), *args)

    @Test
    fun theTabAndItsButtonsAreNamedAsDrawn() {
        assertEquals("Models", StringResources.get("strings.xml", "nav_models"))
        assertEquals("Add model", models("models_add"))
        assertEquals("Adding…", models("models_adding"))
        assertEquals("Phone memory", models("models_memory_label"))
        assertEquals("4.2 GB available now, of 7.6 GB", models("models_memory_value", "4.2 GB", "7.6 GB"))
        assertEquals("Chat", models("section_chat"))
        assertEquals("Embedding", models("section_embedding"))
    }

    @Test
    fun aRowsSecondLineReadsKindSizeAndStateAsDrawn() {
        fun line(kind: String, size: String, state: String) = ModelsPolicy.secondLine(kind, size, state)
        assertEquals("Chat · 3.6 GB · Ready on GPU", line(models("model_kind_chat"), "3.6 GB", models("model_state_ready", "GPU")))
        assertEquals("Embedding · 485 MB · Loading on CPU…", line(models("model_kind_embedding"), "485 MB", models("model_state_loading", "CPU")))
        assertEquals("Chat · 586 MB · Not loaded", line(models("model_kind_chat"), "586 MB", models("model_state_not_loaded")))
        assertEquals("Chat · 586 MB · Not enough memory", line(models("model_kind_chat"), "586 MB", models("model_state_no_memory")))
        assertEquals("Chat · 586 MB · Couldn’t load: It broke.", line(models("model_kind_chat"), "586 MB", models("model_state_failed", "It broke.")))
        assertEquals("Couldn’t load", models("model_state_failed_bare"))
    }

    @Test
    fun aCopyingRowReadsAsDrawn() {
        assertEquals("Copying… 210 of 485 MB", models("model_state_copying", "210 of 485 MB"))
    }

    @Test
    fun theDeadEndAndTheRefusalsAreTheHandOffsWords() {
        assertEquals("No models yet", models("models_empty_title"))
        assertEquals(
            "Add a chat model to answer, or an embedding model to turn words, pictures and sound into vectors. Any .litertlm file works.",
            models("models_empty_body"),
        )
        assertEquals(
            "gemma-4-e4b is already added. Rename the file to add it as well, or remove the one here first.",
            models("models_already_added", "gemma-4-e4b"),
        )
        assertEquals("The app can’t run this file. Choose a .litertlm model.", models("models_cannot_run"))
        assertEquals("Choose another file", models("models_choose_another"))
        assertEquals(
            "A model kept loaded loads whenever the server starts. Apps ask for a model by the name in its row.", models("models_foot"),
        )
    }

    @Test
    fun theServerTabNoLongerOffersToSelectAModel() {
        assertEquals("Add a model first.", StringResources.get("strings.xml", "reason_add_model_first"))
        assertEquals("No models yet. Add one to start the server.", StringResources.get("strings_service.xml", "status_no_model"))
        assertEquals("Add model", StringResources.get("strings_server.xml", "add_model"))
    }
}

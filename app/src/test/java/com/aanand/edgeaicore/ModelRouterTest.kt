package com.aanand.edgeaicore

import io.ktor.http.HttpStatusCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelRouterTest {

    private val manager = AiEngineManager(FakeEngineFactory())

    private fun entry(id: String, kind: EntryKind = EntryKind.CHAT, state: EntryState = EntryState.READY) =
        ModelEntry(id = id, kind = kind, path = "", sizeBytes = 0, state = state)

    private fun router(vararg entries: ModelEntry, held: Set<String> = entries.map { it.id }.toSet()) =
        ModelRouter({ id -> entries.firstOrNull { it.id == id } }, { id -> manager.takeIf { id in held } })

    private fun refused(route: ModelRouter.Route) = route as ModelRouter.Route.Refused

    @Test
    fun aReadyChatModelIsServed() {
        val route = router(entry("a")).resolveChat("a") as ModelRouter.Route.Chat
        assertEquals("a", route.entry.id)
        assertSame(manager, route.manager)
    }

    @Test
    fun aMissingOrEmptyModelIs400() {
        for (model in listOf(null, "")) {
            val route = refused(router(entry("a")).resolveChat(model))
            assertEquals(HttpStatusCode.BadRequest, route.status)
            assertEquals(ErrorDetail.MODEL_REQUIRED, route.error)
            assertFalse(route.retryAfter)
        }
    }

    @Test
    fun anUnknownIdIs404WithTheIdTheClientSent() {
        val route = refused(router(entry("a")).resolveChat("b"))
        assertEquals(HttpStatusCode.NotFound, route.status)
        assertEquals(ErrorDetail.modelNotFound("b"), route.error)
    }

    @Test
    fun anEmbeddingModelOnChatIs400EvenWhenItIsNotLoaded() {
        for (state in EntryState.values()) {
            val route = refused(router(entry("e", EntryKind.EMBEDDING, state)).resolveChat("e"))
            assertEquals("$state", HttpStatusCode.BadRequest, route.status)
            assertEquals("$state", ErrorDetail.modelWrongKind("e"), route.error)
        }
    }

    @Test
    fun aLoadingModelIs503WithRetryAfter() {
        val route = refused(router(entry("a", state = EntryState.LOADING)).resolveChat("a"))
        assertEquals(HttpStatusCode.ServiceUnavailable, route.status)
        assertEquals("model_not_loaded", route.error.code)
        assertEquals("model", route.error.param)
        assertTrue(route.retryAfter)
    }

    @Test
    fun anUnloadedFailedOrUnheldModelIs503WithoutRetryAfter() {
        for (state in listOf(EntryState.UNLOADED, EntryState.FAILED)) {
            val route = refused(router(entry("a", state = state)).resolveChat("a"))
            assertEquals("$state", HttpStatusCode.ServiceUnavailable, route.status)
            assertFalse("$state", route.retryAfter)
        }
        // READY in the registry, but this host holds no engine for it: not a loaded model
        val stale = refused(router(entry("a"), held = emptySet()).resolveChat("a"))
        assertEquals(HttpStatusCode.ServiceUnavailable, stale.status)
        assertFalse(stale.retryAfter)
    }

    @Test
    fun singleKnowsTheIdOfTheModelItHoldsAndNothingElse() {
        val none = AiEngineManager(FakeEngineFactory())
        assertEquals(HttpStatusCode.NotFound, refused(ModelRouter.single(none).resolveChat("model")).status)
        val loaded = newManager(FakeEngineFactory())
        kotlinx.coroutines.runBlocking {
            val file = java.io.File.createTempFile("model", ".litertlm")
            try {
                loaded.loadModel(file.absolutePath, "CPU")
                val id = requireNotNull(loaded.loadedModel).id
                assertSame(loaded, (ModelRouter.single(loaded).resolveChat(id) as ModelRouter.Route.Chat).manager)
                assertEquals(HttpStatusCode.NotFound, refused(ModelRouter.single(loaded).resolveChat("other")).status)
            } finally {
                file.delete()
            }
        }
    }
}

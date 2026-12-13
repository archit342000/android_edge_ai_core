# Pitfalls

Known traps in the current code. Each is recorded, not yet fixed. Fix one only as its own change, and update this file when you do.

## Server and API

1. *(Removed.)* The server now binds `127.0.0.1` unless "Allow other devices" is on (`OpenAIServer.start(allowNetwork)`, `NetworkSetting`); with it on, only the token protects the port. The number is kept because docs and tickets cite later entries.
2. *(Removed.)* Error bodies and SSE error events carry only fixed messages: request checks (`ChatRequestValidator`, `OpenAIToolMapper`) throw fixed, documented texts, and for anything else `OpenAIServer.clientError` gives the catalogue entry (`ErrorDetail`) of a known exception or a fixed fallback (`Bad request`, `Inference failed`); the detail goes to the log. The number is kept because docs and tickets cite later entries.
3. **"Model not loaded" on chat is decided by the route, before the engine.** `ModelRouter.resolveChat` answers `503 model_not_loaded` for a known model that is not ready. `generateConversationResponseAsync` still throws `ModelNotLoadedException` if the model is unloaded between the route and the engine call: a non-streaming reply turns it into `503` (`OpenAIServer`), a stream (already `200`) sends an error event.
4. **`/v1/health` and root `/health` share one handler (`respondHealth`).** Keep it that way.
5. **The raw token is accepted without `Bearer `.** `extractToken` strips the prefix if present and otherwise uses the whole header value.
6. *(Removed.)* REST requests now reuse the cached engine conversation when they extend the previous one (`ConversationCache`). The number is kept because docs and tickets cite later entries.
7. *(Removed.)* `usage` now reports real token counts (`TokenUsage`). The number is kept because docs and tickets cite later entries.
8. *(Removed.)* `system` messages are now the system instruction and there is no built-in prompt (`SystemPromptSplitter`). The number is kept because docs and tickets cite later entries.

## Security and logging

9. **Token prefixes are logged.** `ConversationManager.kt:139,151` and `TokenManager.kt:128,137` log `take(8)` of a token. Do not copy this.
10. **`InferenceService` is exported in debug builds only.** `android:exported="${inferenceServiceExported}"` in `AndroidManifest.xml` (`true` for debug, `false` for release, set in `app/build.gradle.kts`; `ServiceExportTest` checks both). Debug stays exported so the adb shell can start it (`scripts/device.sh`); in release the shell is refused and only the app's own explicit intents work. Before this change every build was exported with no permission, so any app could start or bind it, and on a debug build that is still true: `ACTION_PROBE_CONTEXT` is reachable too, but it is ignored unless the app's own button holds the claim in `ContextProbeStore`; `ACTION_SET_NETWORK` re-applies only the stored `NetworkSetting` (it reads no extra); a foreign intent can at most start and stop the foreground service or make it re-bind to the person's own setting.

## Build

11. **Stale AIDL flag.** `buildFeatures { aidl = true }` remains in `app/build.gradle.kts` although `app/src/main/aidl/` was removed in 2.0.0.
12. **Missing ProGuard file.** `buildTypes.release` references `proguard-rules.pro`, which does not exist. Minify is off, so this matters only if someone enables it.
13. *(Removed.)* `./gradlew assembleRelease` signs with the release key when the `edgeaicore.release.*` Gradle properties are set (`scripts/setup-release-signing.sh`, `docs/release.md`), and builds unsigned without them. The number is kept because docs and tickets cite later entries.
14. *(Removed.)* The JVM 1.8 target and `-Xskip-metadata-version-check` went away with the LiteRT-LM 0.19.1 upgrade. The number is kept because docs and tickets cite later entries.
15. *(Removed.)* The themes no longer set `windowLightNavigationBar`; the bar icon colours are set in code for every API level. The number is kept because docs and tickets cite later entries.

## Code

16. *(Removed.)* The stale comment in `AiEngineManager` was reworded when the reuse code was rewritten. The number is kept because docs and tickets cite later entries.
17. **Two kinds of `ConversationState`.** `AiEngineManager.verifyReady` builds its own state for the readiness ping, outside `ConversationManager`.
18. **Few cached engine conversations.** `AiEngineManager` keeps up to 2 idle conversations (`ConversationCache`, each with its own KV cache) behind `inferenceMutex`.
    Requests are serialised (at most 4 are held, each waits at most 120 s for the engine, a generation is stopped after 10 min); a third client's conversation evicts the least recently used one, so interleaving more than two clients rebuilds the context each time.

## Models and runtime

19. *(Removed.)* Text-only models load: the vision and audio encoders are created only when the model has them (`ModelCapabilities`), and image or audio input to a model without that encoder is a fixed 400. The number is kept because docs and tickets cite later entries.
20. **Encoder backend support varies by model.** Each encoder runs on a backend the model lists for it (Models tab, a model's settings: Auto follows the main backend, or force CPU or GPU; an unsupported choice is ignored and the status says so).
    On the emulator (2026-11-09) Gemma 4's vision and audio encoders ran on CPU and answered; Gemma 3n lists only GPU for vision, and its image request still answered on the emulator; the log of that request shows only the XNNPACK (CPU) delegate and no OpenCL error, so the "GPU" vision encoder most likely ran on CPU there (not proven). On the Pixel the GPU vision encoder ran and answered.
    NPU-only encoders are treated as absent. Phone GPU vision is untested.
21. **An unsupported or corrupt model must not reach the engine.** `AiEngineManager.loadModel` first reads the file with `ModelInspector` (LiteRT-LM `ModelInfo`) and rejects what it cannot read,
    what is not an LLM, or what has no text input with `UnsupportedModelException`; the service then shows "The app can't run this file" (an error), clears the crash flag, and keeps the running model with its saved settings
    (status ready, "... The previous model is still running"); with no model loaded it drops the saved path and the service stops (nothing listens on 8080). The running model is closed only after the new file passed inspection. A random-bytes file and a truncated real model were both rejected this way on `0.19.1` (the process survived). Native aborts inside `Engine.initialize()`
    for a file whose metadata reads fine are still possible (Gemma 4 aborted with `0.9.0-alpha02`: `Unknown model type: tf_lite_end_of_vision`; it loads with `0.19.1`). The crash-loop guard
    stays for those: it refuses the sticky restart until a new model path is sent.
22. **GPU "loads" before it fails.** With `BACKEND=GPU` and no OpenCL, `Engine.initialize()` can fail (the loader then retries on CPU at once) or succeed and fail on the first request (`Can not find OpenCL library`). The service treats both as a GPU failure:
    the readiness ping gets 2 attempts on GPU, then the engine is closed and reloaded on CPU, the log says `Model loaded successfully (CPU, GPU unavailable)` and the service's status detail `Running on CPU, GPU unavailable` (the Server tab's model row says "Ready on CPU"); the backend in use is in the model's `/v1/models` entry (4.0.0: the health answer names none).
    Measured on the emulator with LiteRT-LM 0.19.1 (2026-11-09, two runs): the whole fallback took 12 to 27 s and almost all of it is the failing GPU `Engine.initialize()` (10 to 24 s); closing the failed engine took 0 ms, the model inspection 16 to 27 ms and the CPU load under 1 s, so there is no app-side wait to remove (the 115 s once seen on an older build did not reproduce).
    `crashed_during_init` now stays set until the readiness check (and a CPU fallback) has finished, so a native abort during the first request is caught by the crash-loop guard like an abort during the load (checked with `kill -6` in the ping window: the sticky restart was refused, a manual start reset the flag). A non-crash kill in that window (a few seconds) also refuses the next sticky restart; start the service again.
    The saved backend stays GPU, so a restart tries GPU again. A GPU failure after the ping (mid-session) is not handled: it reaches the chat handler as a 500, with no automatic fallback.
23. *(Removed.)* The service keeps its status in `ServerStatusStore` and the activity reads it in `onResume`, so a status reached in the background is shown. The number is kept because docs and tickets cite later entries.
24. *(Removed.)* The battery exemption is asked from an explain card on the Server page once the server is ready, not by a system dialog at
    launch. The number is kept because docs and tickets cite later entries. `scripts/device.sh install` whitelists the app and grants the
    runtime permissions, so automated runs see no explain card.
25. **Debug and release builds share the application id.** A debug APK cannot update a release install (different keys); uninstalling deletes tokens and models.
26. **Coroutines 1.11.0 breaks Ktor request bodies of about 1 MB or more.** Ktor 2.3.12 reads large bodies (image or audio parts) through
    `EventLoopKt.processNextEventInCurrentThread()`, which kotlinx-coroutines 1.11.0 removed. LiteRT-LM 0.19.1 asks for 1.11.0, so `app/build.gradle.kts` forces 1.10.2;
    without the pin such requests fail with `NoSuchMethodError`, reported as HTTP 400 `Invalid request body` (the `NoSuchMethodError` is only in logcat). Route tests do not show it (the Ktor test host
    reads bodies in memory); `CoroutinesPinTest` only guards the pin, so check large bodies on a device after touching Ktor, coroutines or LiteRT-LM versions. Remove the pin when Ktor is upgraded.
27. **A cancelled generation may outlive the inference lock.** A client that disconnects is noticed through the closed connection (a Netty `closeFuture` listener, `NettyDisconnect`) for streaming and non-streaming requests alike, even before the first token, and a stream also through a failed write; either way the generation is cancelled (`cancelProcess()`). After a cancel `AiEngineManager` waits up to `CANCEL_WAIT_MS` (2 s) for the native terminal callback while holding `inferenceMutex`; if it
    never arrives it logs a warning, closes the conversation and releases the lock anyway, so native decoding could then overlap the next request. The 2 s expiry was not seen on a device for a cancel during decoding (it completed in about 50 to 90 ms). A cancel during prompt processing (prefill) is not honoured until prefill ends: with LiteRT-LM 0.19.1 (desktop JVM build, CPU, Gemma 4 E2B, 2026-11-25) the 2 s wait expired every time and logged `stopped=false`, but closing the conversation then waited for the native prefill to finish, so the lock stayed held until the engine was free and the next request did not overlap it. The engine then generated nothing: a dropped request whose full, uncapped reply takes 52.7 s freed the slot after 8.2 s, at the end of prefill. Not yet checked on a phone.
    A stream whose client leaves after the engine finished but before the reply's end was handed to the server is cancelled like any other, so that conversation is closed instead of cached.
28. **Every loaded model has its own lock; the registry is shared.** A chat generation holds only its own model's `inferenceMutex`, an embedding call only its own manager's lock, so never take one model's lock while holding another's. `ModelRegistry` is one object per process (`getInstance`): its runtime states are not stored and a stopped service resets them (`resetStates`), while an older service instance that ends later must not touch them (`ModelHost.closeAll` leaves the states alone). A memory refusal (`MemoryPolicy`) never unloads anything; the figures were measured on an 8 GB emulator only.
29. **Gson writes a class's fields in the order the runtime lists them, and ART does not list them in declaration order** (a device answered an embeddings body with `data` before `object`, a JVM unit test did not). A body whose key order is documented is built as a `JsonObject` in order (`EmbeddingResponse.toJsonTree`, `ErrorDetailAdapter`); a unit test on the JVM cannot prove the order of a data class.
30. **Media parts need care in three places.** `java.util.Base64.getDecoder()` accepts an unpadded tail (`aGk` decodes), so `MessageParts.decodeBase64` checks the length is a multiple of 4 first. `InputData.Image`, `InputData.Audio` and `Content.AudioBytes` are data classes over a `ByteArray`, so `equals` compares the array by identity: a test compares `.bytes` with `contentEquals`. The embedding engine's image decoder (stb) reads PNG and JPEG but not WebP, which the API accepts as a media type and the engine answers with "Failed to decode image", mapped to `400 Input could not be decoded`.

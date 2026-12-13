# Architecture

Edge AI Core is a single-module Android app (`:app`, package `com.aanand.edgeaicore`) that runs an on-device LLM with
LiteRT-LM and exposes it to other apps on the device through an OpenAI-compatible REST server on port 8080.

## Build facts

| Item | Value (source) |
|------|----------------|
| Gradle / AGP / Kotlin | 9.3.1 (`gradle/wrapper/gradle-wrapper.properties`) / 9.0.0 / 2.4.21 (`build.gradle.kts`) |
| SDK levels | compileSdk 36, targetSdk 34, minSdk 26 (`app/build.gradle.kts`) |
| JVM target | 21 (`app/build.gradle.kts`); building needs JDK 21 |
| Key libraries | LiteRT-LM `litertlm-android`, Ktor server (Netty), Gson (`app/build.gradle.kts`) |
| Design libraries | Console at Rest `views`, `sphere`, `tokens` 1.7.3, built from the design checkout by `includeBuild` (`settings.gradle.kts`, `docs/standards/dependencies.md`) |

## Components

All sources are in `app/src/main/java/com/aanand/edgeaicore/`.

| Class | Role |
|-------|------|
| `MainActivity` | The frame around the Server, Backend and Tokens pages in one of three width frames: navigation, the sphere, the status receiver and the activity-result launchers. Reads the server status from `ServerStatusStore`; `render()` is the one place control state is computed (`ControlsPolicy`), and it hands each tab its part. Implements `TabHost`, what the tabs may use from it. On the rail and panel frames `applyFrame` follows the tab (`FramePolicy`: solid or frosted navigation piece, bare or panel header, status shown or not), and pressing the app's mark sends a ripple. |
| `ServerTab`, `TestsAndLogs`, `BackendTab`, `TokensTab` | One class per tab, each binding its own views and applying only the part of `Controls` it is handed: the Server page (the state as the headline with its lines and the phone's network address, model box with copy figures and facts, Run server and network switches, error notice and Backend row, notification and battery cards; starts and stops the service), the Tests and logs fold (chat, two turns, vision, audio, health, load, trying a context size, the microphone card or its notice once refused, and the log; talks to the server over HTTP like any client; open, it turns the Server tab into a reading screen, `ServerTab.setReading`), the Backend settings (saved as they change, with a light that reads Saving, Saved or Not saved), and the token (a secret box, hidden but its last four characters until the eye is pressed; `SecretMask`, `EyeLook`), Replace token (it asks first, `ControlsPolicy.tokenAction`), and its backup and restore (a failure is a notice with one action, kept across re-creation); the app keeps one token and no list of apps. |
| `ServerStatusStore`, `ServerStatus` | The server status (and the per-model `ModelLine`s beside it: READY means the listener is up and at least one model is READY), kept in one place: a typed `StatusReason` (no model, each starting step, restarting for the network, running, a kept model, port in use, each failure), from which the kind (off, starting, ready, error) follows, plus a detail line. The UI switches on the reason, never on the words. Only the service instance that handled the latest start may report, so a late load result after a stop is dropped; `publishIfStill` stores only while an expected reason is still current. A status that keeps the running model (ready, restarting for the network, port in use) carries its `ContextReading`. |
| `ControlsPolicy`, `ServerLines`, `ExplainCardPolicy`, `ContextSizeInput`, `HealthReading`, `NetworkAddress`, `ModelCopyFigures` | Plain Kotlin decisions for the UI: every control's enabled, checked and busy state and its reason; the line under the headline and Run server's second line, and when the network switch only saves (`ServerLines`); which permission card to show, and the microphone's card or notice; the health answer as a log line ("ok, on CPU"); whether the context size box is valid and the note for a value above the running model's maximum; the phone's address on the network (first site-local IPv4 on an interface that is up, Wi-Fi first) and the figures of a model copy. |
| `ContextLimit`, `ContextFit`, `ContextReading`, `ContextPanel` | The context rule in one place: `ContextLimit` clamps a requested size to the declared maximum (fixed models) or keeps it (dynamic), and gives a dynamic model with no size set `DYNAMIC_DEFAULT` (131072); `ContextReading` is the running model's declared maximum and effective context, built from `LoadedModel`; `ContextPanel` decides the Server tab lines. |
| `DotSphereView`, `SphereBareBoxes`, `SphereFrostView` | The Console at Rest background, drawn with the design `sphere` library: the library's `SphereEngine` (its maths, rest, strengths and stars, plain Kotlin) which `DotSphereView` drives from its frame loop, the drawing, the boxes of bare things, and the frosted copy behind floating pieces (API 31+). A tab marks what stands bare on the open sphere with `DotSphereView.markBare`; the dots give way under each line of its words and each shape. Left alone the sphere comes to rest after about 5 s and draws nothing until a touch, a tab change, a ripple or work wakes it; while it moves it draws every frame, and 10 times a second while a reply is generated. |
| `ConsoleUi`, `PieceKinds`, `LoopFrames`, `SegmentFit`, `TickRuleDrawable` | UI pieces shown from code (brief message, confirming sheet, explain card, notice strip, busy spinner, working movements) and the kinds of notice and brief message, the keyframe maths of the looping movements, whether side-by-side choices or the explain card's buttons must stack, and the tick rule. |
| `GenerationTracker` | Whether the engine is generating a reply right now (`AiEngineManager` marks it under the inference lock), so the sphere can step aside for the model. |
| `InferenceService` | Foreground service (`dataSync`). Owns `AiEngineManager`, `TokenManager`, `ConversationManager` and `OpenAIServer`. Loads the model, checks readiness (`AiEngineManager.verifyReady`, falling back from GPU to CPU), broadcasts status (`ACTION_STATUS_UPDATE`), and guards against crash loops during model load. Handles `ACTION_PROBE_CONTEXT` (the context probe, see `ContextProbeRunner`) normally without touching the server status (a probe that cannot put the model back, or a killed probe, sets ERROR). |
| `AiEngineManager` | One chat model: wraps an `LlmEngine` (the LiteRT-LM `Engine` in production), tracks the backend in use (`activeBackend`), publishes the loaded model for `/v1/models` as one `LoadedModel` snapshot (`loadedModel`, with the effective context) and runs the readiness ping. Loads a model on CPU, GPU or NPU, keeps a small cache of idle engine `Conversation`s (`ConversationCache`), serialises inference with a `Mutex`, and streams tokens through callbacks. `probeContext` holds that lock to load the model at a given size, measure it and restore the previous engine. |
| `ContextProbeStore`, `ContextProbeRunner`, `ContextProbeResult`, `ProbeOutcome` | The context probe's plain Kotlin parts: the claim the Try this size button takes (a foreign intent finds none and does nothing), the refusal and failure rules around `AiEngineManager.probeContext`, and the result the activity logs. |
| `ModelEntry`, `ModelRegistry`, `PrefsModelRegistryStore` | The list of models the app holds. A `ModelEntry` is one added file: id (file name without `.litertlm`, `.bin`, `.tflite`; unique), kind (`CHAT` or `EMBEDDING`), path, size, input modes, the embedding dimension, backend, `keepLoaded` and a runtime state (`UNLOADED`, `LOADING`, `READY`, `FAILED` with a reason, and for a memory refusal the free and needed bytes). `ModelRegistry` (one per process, `getInstance`) adds (a duplicate id is refused, never overwritten), removes only an unloaded entry, persists the entries as JSON in `edge_ai_core_models` (states are not stored) and migrates 3.0.0's single saved model once into one `keepLoaded` entry. |
| `ModelHost`, `MemoryPolicy` | The loaded models: one manager per loaded entry, an `AiEngineManager` for chat or an `EmbeddingModelManager` for embedding, each with its own engine and lock, so models never wait for each other. `load` checks memory first (`MemoryPolicy`: `MemAvailable` less the expected need of the model must leave 2.5 GiB, need = 1.2 × file for a text embedding model, 2.5 × with a vision or audio backend, 1.5 GiB + 0.1 × file for a chat model; measured on an 8 GB emulator only, to re-check on a phone; a refusal carries the free and the needed bytes, and nothing is unloaded to make room), loads, verifies (chat: the "Hello" ping with the GPU to CPU fallback; embedding: one short text, vector length equals the dimension) and sets the entry's state; a failure is that entry's `FAILED` alone. `unload` closes one engine once its requests finish; `primaryChat` is the chat model that health, load and the model list describe until their own stories; chat requests choose theirs by `model` (`ModelRouter`). |
| `ModelRouter` | Chooses the model of a chat request from its `model` field (`resolveChat`): the model and its manager, or the refusal to send before anything starts (400 no `model` or a wrong kind, 404 unknown id, 503 not ready with `Retry-After: 5` only while it loads). Plain lookups, so tests give it entries and fakes; `ModelRouter.of(host)` reads the registry and the host's managers. |
| `EmbeddingModelEngine`, `EmbeddingModelManager` | The embedding seam over LiteRT-LM `EmbeddingEngine` (text items to float vectors, normalised) and the per-model manager: its own lock, held-request cap 4, queue wait 120 s; a chat generation never takes its lock. |
| `ConversationCache` | LRU cache (2 entries, 10 minute idle limit, checked lazily) of idle engine conversations keyed by their settings and the exact messages they hold. A request whose earlier messages match reuses the conversation and prefills only its new message. |
| `ModelInspector` | Reads a model file's metadata with LiteRT-LM `ModelInfo` (and an embedding model's dimension) before the engine is created and rejects files the app cannot serve (`UnsupportedModelException`): `validate` accepts language and embedding models with text input, `validateChat` (what `AiEngineManager` uses) only language models; `AiEngineManager.modelCapabilities` keeps the result. |
| `OpenAIToolMapper` | Pure conversion between the OpenAI wire types and LiteRT-LM: tools (never run on the device), tool calls and tool results, `response_format`, `reasoning_effort`. Invalid input becomes a fixed-message `IllegalArgumentException`, which `OpenAIServer` returns as a 400. |
| `SpeculativeDecodingOption` | The user's speculative decoding (MTP) setting (Off, On, Adaptive; default Adaptive) and its mapping to the LiteRT-LM mode; `AiEngineManager.loadModel` configures it only for models whose `ModelCapabilities.speculativeDecoding` is true (they ship a drafter). |
| `EncoderBackendSelector` | Pure choice of the vision and audio encoder backends from what the model supports, the main backend and the user's Auto/CPU/GPU option (`EncoderBackendOption`); `AiEngineManager.activeEncoders` records the result, and `OpenAIServer` rejects image or audio input for a model without that encoder. |
| `StopSequenceMatcher` | Pure matcher for the `stop` field: finds the earliest stop sequence in streamed answer text and holds back text that could still become one. |
| `NettyDisconnect` | Tells the chat route when the client's connection closes (a Netty `closeFuture` listener), so the generation can be cancelled, streaming or not. |
| `LlmEngine` | `LlmEngine` and `LlmConversation` interfaces over the LiteRT-LM `Engine` and `Conversation`, plus the thin adapters and `createLiteRtEngine`. The seam that lets `AiEngineManager` be tested with a fake engine. |
| `OpenAIServer` | Ktor `embeddedServer(Netty, port = 8080)` bound to `127.0.0.1`, or to all interfaces when `start(allowNetwork = true)`, with the `/v1` routes and a root `/health`. Authenticates every request through an `isValidToken` function (`TokenManager.isValidToken`); `module()` installs JSON and the routes so route tests can host it. |
| `LoadedModel` | The immutable snapshot of the loaded model (file-name id, load time, effective context, capabilities, usable encoders) that `AiEngineManager` publishes at load and `GET /v1/models` reads once. |
| `OpenAIModels` | Gson data classes for requests, responses, `ErrorResponse` and the `ErrorDetail` catalogue of every error. The model-list classes (`ModelListResponse`, `ModelInfo`) are there too; the streaming chunk classes live at the bottom of `OpenAIServer.kt`. |
| `TokenManager` | Singleton (`getInstance`). Single-active-token store in SharedPreferences `edge_ai_core_tokens_v2`, mirrored to the encrypted `filesDir/auth_tokens_backup.json` (`TokenBackupStore`). |
| `TokenBackupStore` | Plain Kotlin owner of the automatic backup file: seals the token JSON through a `BackupCipher` (version byte, IV, AES-GCM ciphertext), writes atomically, never writes plaintext, migrates a legacy plaintext file. |
| `BackupCipher` | The cipher seam; `KeystoreBackupCipher` is the production AES-256-GCM implementation with an AndroidKeyStore key. |
| `NetworkSetting` | The "Allow other devices" value in its own prefs file `edge_ai_core_network`; the activity writes it, the service reads it (never an intent extra). |
| `ServingNotification` | Plain Kotlin: what the foreground notification says for the status now stored (`look(reason, allowNetwork)`): Ready serves (its line follows the network setting), Starting or restarting says the model is loading, port in use and any other failure say it could not start; and the action its press sends (`MainActivity.ACTION_SHOW_SERVER`, handled in `MainActivity.onNewIntent`, which shows the Server tab). `InferenceService` re-posts it on every status change. |
| `ServerBindPolicy` | Pure choice between starting, restarting or leaving the listener when the setting and the running bind differ; `InferenceService.bindServer` applies it and `ACTION_SET_NETWORK` triggers a rebind without reloading the model. |
| `ServiceStatePolicy` | Pure decisions of the service's states: the plan of a start (load, restore, or stop at once with no model, a crash loop or a killed probe), the Starting status of a network rebind, the port-in-use status of any failed bind, the running status a rebind comes back to, and whether a failure stops the service. |
| `ConversationManager` | In-memory conversations with TTL and a cleanup task, persisted as files under `filesDir/conversations`. |

## Request flow

```
client app ──HTTP :8080──> OpenAIServer
   1. extractToken(Authorization) -> TokenManager.isValidToken      (401 if invalid)
   2. call.receive<ChatCompletionRequest>()                          (400 on parse error)
   2b. ModelRouter.resolveChat(request.model)                        (400 no model or wrong kind, 404 unknown, 503 not ready; before any stream)
   3. SystemPromptSplitter: system/developer messages -> the system instruction (400 if no other message is left);
      new transient ConversationState(ttlMs = 0, random UUID, systemInstruction)
   3a. more than 4 held requests -> 503 Server busy
   4. AiEngineManager.generateConversationResponseAsync(state, messages, onToken, onComplete(text, usage, stopped), onError)
      (waits at most 120 s for the engine lock -> 503; a generation over 10 min is stopped -> 504)
      (usage = prompt/completion/cached token counts read from the engine; if they cannot be read the request fails with "Token usage unavailable")
   5. stream=true  -> SSE chunks "data: {...}\n\n" ... "data: [DONE]"
      stream=false -> one ChatCompletionResponse (JSON)
      a client that disconnects (the closed connection, `NettyDisconnect`, even before the first token; or a failed stream write) cancels the generation (cancelProcess) and frees the inference lock
```

`OpenAIServer` does not use `ConversationManager`. The REST API stays stateless: a request carries the whole history. `AiEngineManager` keeps the engine
conversation of a finished request in `ConversationCache`; when the next request has the same settings and its messages before the last one are exactly
what that conversation holds (including the reply, matched as exact text), it reuses the conversation and prefills only the new message. Any other
request builds a new conversation from `messages[:-1]`. A conversation that failed, was cancelled, produced no text, ended on a stop sequence or made tool calls is closed, never cached.

## Ownership and lifecycle

- `ServerTab` starts `InferenceService` with `EXTRA_MODEL_PATH` and `EXTRA_BACKEND`: the start makes (or updates) that model's registry entry, keeps it loaded and, as the one-model list, unloads any other chat model (`EXTRA_KEEP_OTHER_MODELS` adds it beside the loaded ones instead). `ACTION_START_SERVER` runs the kept-loaded models, `ACTION_UNLOAD_MODEL` (`EXTRA_MODEL_ID`) unloads one. Removing is not an intent (the service is exported): the app removes an unloaded entry (`ModelRegistry.remove`) and deletes its copy (`ModelEntry.deleteOwnCopy`). Stop sends `ACTION_STOP`, which clears the service prefs (and marks the server stopped, so a start with no model extras stays Off), deletes all conversations and stops the server.
- `InferenceService.onCreate` builds `TokenManager`, `ConversationManager` and `OpenAIServer`.
  `onStartCommand` takes the start's plan (`ServiceStatePolicy.start`), goes foreground, binds the server per `NetworkSetting` (`bindServer`, after the crash-loop check), loads the model and returns `START_STICKY`. With no model to load (no model in the intent and none saved, after a sticky restart too) it publishes Off with the reason no model and stops before anything listens, whatever started it.
  On a start with no model in the intent it loads every `keepLoaded` registry entry one after another (`ServiceStatePolicy.start`'s `keepLoaded` count), each load its own `FAILED` or `READY`. It refuses to start if `crashed_during_init` is set and no other entry is left (the flag, with `crashed_model_id`, spans one model's load and readiness check, including a GPU to CPU fallback); with other entries left, the crashed one is put aside (`keepLoaded` off, `FAILED`) and the rest load. A pending-probe marker (`probe_pending_tokens`, set with the flag around a probe's load) is checked first: a process that ended during a probe restarts into the "probe killed" ERROR status, not a reload. A file rejected as unsupported adds no entry; a kept-loaded entry that turns unsupported is no longer kept loaded; what runs keeps running (pitfall 21). A failed start that leaves no model in use (a failed bind or load, an unsupported file with nothing running) stops the service unless a later start has published its own status meanwhile; a missing model file stops it even while a model is in use; the error stays shown.
  Every listener start and stop runs on one serial queue on the IO pool (`InferenceService.LISTENER`), in the order the commands arrive, never on the main thread. `ACTION_SET_NETWORK` (no extras) only rebinds the HTTP server to the stored setting there; over a running model the status is Starting ("Restarting to apply the network setting…") and then Ready again, with the model and its context kept. Any failed bind is Couldn't start with the port-in-use reason. The notification's line follows the network setting, and pressing it opens `MainActivity` on the Server tab.
- `InferenceService` alone owns `ConversationManager` (create, `deleteAllConversations`, `shutdown`).
- `onDestroy` cancels coroutines and shuts down conversations, then queues on the listener queue: stop the server (which cancels running generations), then close every engine under its own lock (`ModelHost.closeAll`, `closeWhenIdle`, waits at most 1 s each). Tokens survive restarts.

## Storage

| Data | Location |
|------|----------|
| Copied model file | `filesDir/<name>`, path in SharedPreferences `litertlm_prefs` (`ServerTab`; `BackendTab` keeps the backend settings there) |
| Engine cache written by LiteRT-LM | `cacheDir` (`EngineConfig.cacheDir`); Android may clear it |
| Models (the registry) | SharedPreferences `edge_ai_core_models` (JSON entries; 3.0.0's `saved_model_path` keys in `inference_service_prefs` are migrated into it once and removed) |
| Service restart state | SharedPreferences `inference_service_prefs` (crash guard, probe marker, stopped marker) |
| API tokens | SharedPreferences `edge_ai_core_tokens_v2` + encrypted `filesDir/auth_tokens_backup.json` |
| Network setting | SharedPreferences `edge_ai_core_network` |
| Conversations | `filesDir/conversations/` |
| What's New entries | `app/src/main/assets/changelog.json` |

## Boundaries

- Inference runs only on the device through LiteRT-LM. There is no cloud backend.
- The server is the only integration surface for other apps. The old AIDL interface was removed in 2.0.0.

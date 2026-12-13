# REST API contract

Implemented in `OpenAIServer.kt` (routes, chunk classes) and `OpenAIModels.kt` (request, response, model list, `ErrorResponse`).
The README's developer guide is the public version of this contract; change both together.
Every difference from OpenAI, the breaking changes of 4.0.0 and what each client app must change are in `docs/standards/api-departures.md`.

## Server

- Ktor with Netty on port `8080`, no TLS. JSON through Gson (`ContentNegotiation`, pretty printing).
- The Courier link (opt-in) reaches the same three routes on loopback (`POST /v1/chat/completions`, `POST /v1/embeddings`, `GET /v1/models`) with the current token; nothing in this contract changes.
- Bind address: `127.0.0.1`, or all interfaces (`0.0.0.0`) when "Allow other devices" is on (default off). Port 8080.

## Authentication

Every route needs the `Authorization` header. `extractToken` accepts `Bearer <token>` (case-insensitive prefix) and, for
compatibility, a bare token. Missing or unknown tokens get `401` with code `invalid_api_key` (see Errors).

## Routes

| Method and path | Success | Errors |
|-----------------|---------|--------|
| `POST /v1/chat/completions` | `200` JSON `ChatCompletionResponse`, or an SSE stream when `stream: true` | `400`, `401`, `404`, `500`, `503`, `504` |
| `POST /v1/embeddings` | `200` JSON `EmbeddingResponse` (see Embeddings) | `400`, `401`, `404`, `500`, `503` |
| `GET /v1/models` | `200 {"object": "list", "data": [<model>]}`, one entry per ready model, `data` empty while none is ready (see Models) | `401` |
| `GET /v1/models/{id}` | `200 <model>` for a ready model | `401`, `404` `model_not_found` |
| any other path, or another method on a known path | none | `404` `unknown_url` (under `/v1`, `401` first without a valid token) |
| `GET /v1/health` | `200 {"status": "ok"}` while at least one model is ready (4.0.0: no `backend`; it is in each `/v1/models` entry) | `401`, `503` `model_not_loaded` |
| `GET /v1/load` | `200 {"load": N, "models": {"<id>": n, ...}}`: `load` is the chat and embeddings requests held across all models (an embeddings request counts from the route until the reply is sent or the client leaves), `models` has every ready model with the count held for it (0 when idle) | `401`, `503` `model_not_loaded` when no model is ready |
| `GET /health` | same as `/v1/health` | same |

## Chat request (`ChatCompletionRequest`)

| Field | Type | Default |
|-------|------|---------|
| `model` | string, required: the id of a chat model from `GET /v1/models` (the file's name without its extension); the response's `model` is that id | (none: `400`) |
| `messages` | list of `{role, content}`, required | (none) |
| `temperature` | number | `0.8` |
| `top_p` | number | `0.95` |
| `top_k` | integer | `40` |
| `stream` | boolean | `false` |
| `max_tokens` | integer >= 1, caps the reply length in tokens | model default |
| `max_completion_tokens` | integer >= 1; the newer name, wins over `max_tokens` | model default |
| `presence_penalty` | number, -2 to 2 | none |
| `frequency_penalty` | number, -2 to 2 | none |
| `seed` | integer; the same seed with the same request gives the same reply (best effort, per backend) | `0` |
| `tools` | list of `{type: "function", function: {name, description, parameters}}`, at most 32; `parameters` is a JSON schema | none |
| `tool_choice` | `"auto"` (offer the tools) or `"none"` (answer in text); anything else is a 400 | `"auto"` |
| `response_format` | `{type: "text"}`, `{type: "json_object"}` or `{type: "json_schema", json_schema: {name, schema}}` (schema object up to 16 KB); constrained decoding | none |
| `reasoning_effort` | `none` turns thinking off; `minimal`, `low`, `medium`, `high`, `xhigh` turn it on with a thinking-token budget of 256, 1024, 4096, 16384 or unlimited (advisory: Gemma 4 E2B on CPU produced the same amount of thinking for `low` and `xhigh`) | the model's default |
| `stop` | a string, or a list of 1 to 4 strings, each 1 to 64 characters (UTF-16 units); an empty list means none; the answer ends before the first match and never contains it (`finish_reason: "stop"`). Applies to the answer text only, not to reasoning or tool calls. `usage` may count a few tokens past the match. Anything else is a 400 | none |
| `n` | must be `1` (or absent); anything else is a 400 | `1` |
| `stream_options` | `{"include_usage": boolean}`; with `stream: true`, `include_usage: true` adds a final usage chunk | none |

Ranges are checked before generation: `messages` has 1 to 256 items, `temperature` is 0 to 2, `top_p` is above 0 and at most 1, `top_k` is at least 1, the
penalties are -2 to 2 and the token limits at least 1. Anything outside gives `400` with code `invalid_request` (`<field> must be ...`, a fixed message naming the field, never the value).
The context size (KV cache, input plus output tokens) is not a request field: it is set in the app (Models tab, a model's settings, "Context size (tokens)", empty = model default)
and applied when the server starts.

`content` is a string or an array of parts: `{"type": "text", "text": ...}`, `{"type": "image_url", "image_url": {"url": "data:image/...;base64,..."}}`,
`{"type": "input_audio", "input_audio": {"data": "<base64>", "format": "wav"}}` (`format` `wav` or `mp3`; OpenAI's audio part). Only base64 data is read: no URL is fetched. The `audio_url` part of 3.0.0 is removed (4.0.0 break): it gets `400`. A malformed `input_audio` part (empty or non-base64 `data`, another `format`) is a `400` too, and so is audio over 32 MiB (the `input_audio` data of all messages together, counted from the base64 length as an upper bound on the decoded size (3 bytes per 4 characters less padding), without decoding: `Input audio too large`).
Role `assistant` maps to a model turn (its `content` may be `null` when it only carries `tool_calls`); role `tool` is a tool result and needs the `tool_call_id` of an
earlier assistant `tool_calls` entry (an unknown id is a 400). `system` (and OpenAI's `developer`) messages are not turns: all of them, wherever they appear, are merged in order
(blank line between) into the conversation's system instruction. Every other role maps to a user turn. With no system message the model's default is used (no built-in
prompt). A request with no message left after the system messages (only system messages, or an empty `messages` array) is rejected with `400` (`messages must include a non-system message`).

**Tools** are run by the client, never on the device: when the model decides to call one, the response has `finish_reason: "tool_calls"` and
`message.tool_calls[]` (`id` `call_<uuid>`, `type` `function`, `function.name`, `function.arguments` as a JSON string). Send the result back as an assistant message
with those `tool_calls` plus a `tool` message with the same `tool_call_id`. Tool, response-format and reasoning settings are part of the conversation-reuse key.
`tools` and `response_format` cannot be combined (the engine would constrain the tool-call turn to the schema): that is a 400. Tool-call arguments and tool results are limited to 16 KB each.
Invalid tools, tool calls, schemas or `reasoning_effort` values give a 400 with a fixed message. Support depends on the model (tested with Gemma 4 E2B); the app does not refuse `tools` or `reasoning_effort` up front because a model's metadata can say it supports neither while it handles both (Gemma 4 E2B does), so a model that cannot do them fails like any engine error.

Each request is independent: send the full history every time. The server reuses its cached engine conversation when your `messages` extend the previous
request exactly (same settings, the earlier messages and the assistant reply unchanged, as text), so only the new message is prefilled; otherwise it rebuilds
the context from `messages`. The response never depends on whether the cache was used.

## Responses

Non-streaming: `ChatCompletionResponse` with `id` `chatcmpl-<uuid>`, `object` `chat.completion`, `created` (seconds), one `choices[0]`
with `message.role = "assistant"` and `finish_reason = "stop"` (`"length"` when the number of generated tokens reached `max_tokens`/`max_completion_tokens`, which also marks a reply that ended naturally on exactly the cap; `"tool_calls"` when the model called a tool, then `content` is omitted when empty and
`message.tool_calls` is set), `message.reasoning_content` when thinking produced text (separate from `content`), and `usage`: `prompt_tokens`, `completion_tokens`, `total_tokens`
and `prompt_tokens_details.cached_tokens` (prompt tokens already in the conversation's KV cache; they are included in `prompt_tokens`).
The counts come from the engine (LiteRT-LM benchmark info), not from re-tokenising text. If the engine cannot report them the response is `500` with code `usage_unavailable`.

Streaming (`Content-Type: text/event-stream`; the server closes a response that writes nothing for 660 s, so a first token that follows a long prefill is not cut off): one event per token,

```
data: {"id":"chatcmpl-...","object":"chat.completion.chunk","created":...,"model":"...","choices":[{"index":0,"delta":{"content":"Hi"},"finish_reason":null}]}

data: [DONE]
```

Streams end with a chunk with an empty `delta` and `finish_reason` `"stop"` (`"length"` or `"tool_calls"` as for non-streaming replies) before the optional usage chunk and `[DONE]`. Thinking text arrives as `delta.reasoning_content`
chunks, and tool calls as one `delta.tool_calls` chunk (each with `index`, `id`, `function`).

With `stream_options.include_usage: true` the last event before `[DONE]` is a chunk with `"choices": []` and the `usage` object; without it no
chunk carries `usage`.

On a generation error the stream sends one `data:` line with the same error body as the HTTP errors (see Errors) and closes without `[DONE]`. The error is always a catalogue entry (`server_busy`, `generation_timeout`, `usage_unavailable`, `model_not_loaded`, otherwise `inference_failed`), never the exception text, which goes to the log.
If the client disconnects (noticed through the closed connection, even before the first token, or through a failed stream write), the server cancels the generation (`cancelProcess()`), frees the inference slot and the `/v1/load` count drops. A request still queued for the engine is dropped at once. LiteRT-LM finishes prompt processing (prefill) before it honours a cancel, so a request dropped during prefill frees the slot only when prefill ends, without generating any text.

## Unsupported or ignored

Accepted but ignored (clients such as the OpenAI SDKs send them by default): `logit_bias`, `parallel_tool_calls` (the server returns every call the model emits).
Not supported: `n` other than 1 (400), `tool_choice` naming a function (400: the engine cannot force a call), `regex` response formats, `reasoning_tokens` in `usage` (the engine gives no thinking count), user-configurable limits.
`json_schema` output may contain properties the schema does not list unless the schema sets `additionalProperties: false`.
The context size set in the app is clamped to the model's maximum when the model declares a fixed one (the model's settings note it) and kept when the model's context is dynamic (`ContextLimit`). The model's page shows, while ready, the model's context size (a number, or "The model’s own" when no size was set on a fixed model) and what it allows (**Model allows**); the model's page notes a typed value above that maximum. `GET /v1/models` reports the effective and declared context.

## Models

`GET /v1/models` lists every model that is READY (listed means usable now: a model that is loading, unloaded or failed is not listed), chat models first, then embedding models, each by id. A chat entry is read from one `LoadedModel` snapshot that `AiEngineManager` records at load; an embedding entry from its registry entry and `EmbeddingModelManager`. `ModelHost.readyModels` builds the list; `OpenAIServer` gets it as `modelsSource`.

| Field | Meaning |
|-------|---------|
| `id` | the model file's name without `.litertlm`, `.bin` or `.tflite` (never the directory). The `model` a chat request names. Percent-encode it in `GET /v1/models/{id}` |
| `object`, `owned_by` | `"model"`, `"user"` |
| `created` | when the model was loaded (epoch seconds), the same on every call |
| `kind` | `"chat"` or `"embedding"` |
| `input_modalities` | what the model accepts, from `"text"`, `"image"`, `"audio"` (no `"video"` in 4.0.0). For a chat model, an encoder exists (not the file's metadata); for an embedding model, the file's inputs |
| `backend` | the backend in use: `"CPU"`, `"GPU"` or `"NPU"`; absent only if the model is closing at that moment |
| `context_length` | chat only: the effective context in tokens: the context size set in the app after the clamp, else the model's declared maximum; absent when neither is known. Recorded once at load as `LoadedModel.contextLength`, the value later features read |
| `max_context_length` | chat only: the maximum the model file declares; absent when it declares none |
| `dynamic_context` | chat only: true when the maximum is not a hard limit (`context_length` may exceed it) |
| `capabilities` | chat only: `vision` and `audio`: a usable encoder exists, so image or audio input is accepted (not the file's metadata); `tools` and `thinking`: the model's metadata, informational (Gemma 4 reports tools false yet supports them) |
| `dimensions` | embedding only: the full vector length (768 for EmbeddingGemma 2); absent when unknown |
| `supported_dimensions` | embedding only: the lengths a vector can be cut to (`outputSize`): the full length, then 512, 256 and 128 where shorter than it |

`GET /v1/models/{id}` answers the same entry for a ready model, else `404` `model_not_found` (message `The model '<id>' does not exist`, `param` `"model"`). Routes that do not exist, and known paths with another method, answer `404` `unknown_url` (message `Unknown request URL: <METHOD> <path>`); under `/v1` the token is checked first. `<path>` is the path as the client sent it (percent-encoded), and the `/v1` test applies to the decoded first segment.

While no model is ready (none loaded, or one is loading or reloading), `GET /v1/models` answers `200` with `"data": []`, so a client can tell it from a server error; with no model to load the server is not running (see Errors). Not yet observed on a device: that a model loaded with no context size runs at its declared maximum.

## Model routing

Every chat and embeddings request names its model in `model`. The checks run in this order, after the body is read and before any generation, so a stream is never started for them: they are real HTTP errors, never an SSE event.
`model` missing or empty gives `400`; an id the registry does not know gives `404`; a model of the wrong kind for the endpoint (an embedding model on chat, a chat model on embeddings) gives `400`, whatever its state; a chat model that is not ready gives `503`, with `Retry-After: 5` only while it loads.
This is a 4.0.0 break: a made-up `model` used to be answered by the loaded model, and chat while a model loaded was `400`. Health, load and the model list describe every ready model.

## Embeddings

`POST /v1/embeddings` serves text embeddings in OpenAI's request and response shapes on the embedding model named by `model` (`input` a string or 1 to 64 items, each a string or an array of content parts (below), `encoding_format` `float` or `base64`, `dimensions` 128, 256, 512 or 768 for EmbeddingGemma 2, `usage` always zero). Its full contract, written to be implemented a second time (every field, limit, status, code, the little-endian float32 base64 and the normalisation), is `docs/standards/api-embeddings.md`; it is a separate file because `docs/` files stay under 200 lines.
Model routing is the same as chat (below), with the kinds swapped: a chat model on this route is `400`. The error codes it uses are in the table below.

**Content parts (this API's one extension to OpenAI's request).** An `input` item may be an array of 1 to 16 parts instead of a string: `{"type": "text", "text": "..."}` (non-empty), `{"type": "image_url", "image_url": {"url": "data:image/png|jpeg|webp;base64,..."}}` (base64 data URLs only; the engine decodes PNG and JPEG, not WebP) and `{"type": "input_audio", "input_audio": {"data": "<base64>", "format": "wav" | "mp3"}}`, the same shapes as in chat.
The parts of one item are embedded together, in the order given, and give one vector (`"input": ["a cat", [image part]]` is two items, two vectors, in order). The text part takes the same prefixes as plain text; image and audio parts take none.
A part the model's entry does not take is `400` `unsupported_input` (`Model does not support image input` / `... audio input`, `param` `input`); an unknown part type, a malformed data URL or base64, more than 16 parts is `400` `invalid_request`, `param` `input`; the decoded media of a request is at most 32 MiB (`Input media too large`).
An item the engine cannot take is `400 Input too long` (the 1024 token limit counts the whole item: an image costs about 128 tokens, audio about 25 per second, so 8 images or 40 s of 16 kHz audio is the most) or `400 Input could not be decoded`. The exact rules, checks in order and measured limits are in `api-embeddings.md`.

## Errors

| Status | When |
|--------|------|
| `400` | body cannot be read (malformed JSON, wrong types, missing `messages` or `role`, empty body, wrong content type): fixed message `Invalid request body`, never the input or an exception text; a field is out of range (see Chat request), an `image_url` part for a model without a vision encoder or an `input_audio` part for a model without an audio encoder (`Model does not support image input` / `... audio input`), an `audio_url` part (removed in 4.0.0: `audio_url content parts are not supported; send an input_audio part`), a malformed `input_audio` part (`input_audio must have base64 data and a format of wav or mp3`) or audio over the cap (`Input audio too large`), the request has no non-system message (only `system`/`developer` messages, or an empty `messages` array), the `model` is missing or empty, or names a model of the wrong kind for the route (an embedding model on chat, a chat model on embeddings; see Model routing), an embeddings field is invalid or an item is too long (`param` names the field, see `api-embeddings.md`), or any other exception before or during a non-streaming generation: the fixed `Bad request` (never the exception text) |
| `401` | missing or invalid token |
| `404` | `model_not_found`: the `model` of a chat or embeddings request names no model of this server, or `GET /v1/models/{id}` names no ready model (`The model '<id>' does not exist`, the id the client sent); `unknown_url`: no route answers the path and method |
| `500` | the engine reported an error (a chat generation or an embedding call) (fixed message `Inference failed`, never the exception text), returned no text (`Empty response from model`, non-streaming), or its token usage could not be read (`Token usage unavailable`) |
| `503` | `model_not_loaded`: the model a chat or embeddings request names is known but not loaded (`Retry-After: 5` while it loads; none when it is unloaded or failed, because a retry does not help until the user loads it), or, on `/health`, `/v1/health` and `/v1/load`, a model loads, copies or reloads (see below); or `Server busy` on chat or embeddings (more than 4 requests held at once, refused at once, or a request waited more than 120 s for the engine), with `Retry-After: 5`; on a stream only the refused-at-once case is a real 503, a queue-wait timeout arrives as a `server_busy` error event without `[DONE]` (the 200 had already started) |
| `504` | `Generation timed out`: one generation ran for 10 minutes and was stopped (on a stream: an error event without `[DONE]`) |

A 503 `model_not_loaded` comes only from a running server while a model it names (or, for health and load, every model) is loading, unloaded, failed or reloading (trying a context size reloads it): the app is starting the server, or putting a model back. A server with no model to load is not running: the app publishes Off ("No models yet") and nothing listens on port 8080, on any interface, whatever the network setting; the same after a start that failed with no model left (Couldn't start). What a client sees:

- **Running, no model ready yet (all loading):** `/health`, `/v1/health` and `/v1/load` answer `503 model_not_loaded` (with one model ready they answer `200`), `/v1/models` answers `200` with `"data": []`, chat answers `503 model_not_loaded` with `Retry-After: 5`. Retry shortly. The Android chatbot says "The engine has no model loaded. Load one in the engine, then try again."
- **Not running (no model, off, or a start that failed with no model left):** the connection is refused. The Android chatbot says "The engine could not be reached. Check that it is running, then try again."
- **Port 8080 taken by another app (Couldn’t start, "Couldn’t open port 8080"):** nothing of Edge AI Core listens, even when its model stays loaded; a client reaches whatever holds the port, or is refused once that app lets it go.

Every error body, and every SSE error event, is OpenAI's nested shape (`ErrorResponse`):

```json
{"error": {"message": "Server busy", "type": "server_error", "code": "server_busy", "param": null}}
```

`message` is the fixed text from the table, never exception text. `type` is `invalid_request_error`, `authentication_error` or `server_error`. `code` is a stable snake_case string clients may branch on. `param` is always present: the name of the offending request field (`model` for the model errors above), else `null`. The statuses, `Retry-After` and messages are unchanged. The catalogue is `ErrorDetail`'s companion object in `OpenAIModels.kt`.

| Case | Status | `type` | `code` | `message` |
|------|--------|--------|--------|-----------|
| bad or missing token | 401 | `authentication_error` | `invalid_api_key` | Invalid or missing API key |
| unreadable body | 400 | `invalid_request_error` | `invalid_request_body` | Invalid request body |
| field out of range, tool or format input | 400 | `invalid_request_error` | `invalid_request` | the fixed validator text |
| no non-system message | 400 | `invalid_request_error` | `invalid_request` | messages must include a non-system message |
| image or audio part, no encoder | 400 | `invalid_request_error` | `unsupported_input` | Model does not support image input / audio input |
| `model` missing or empty | 400 | `invalid_request_error` | `invalid_request` | model is required (`param` `model`) |
| `model` names no model | 404 | `invalid_request_error` | `model_not_found` | The model '<id>' does not exist (`param` `model`) |
| the model is an embedding model | 400 | `invalid_request_error` | `invalid_request` | The model '<id>' does not support this endpoint (`param` `model`) |
| chat for a model that is loading, unloaded or failed | 503 | `server_error` | `model_not_loaded` | Model not loaded (`param` `model`; `Retry-After: 5` only while it loads) |
| any other failure before generation | 400 | `invalid_request_error` | `bad_request` | Bad request |
| busy | 503 | `server_error` | `server_busy` | Server busy |
| health or load while a model loads | 503 | `server_error` | `model_not_loaded` | Model not loaded |
| generation timed out | 504 | `server_error` | `generation_timeout` | Generation timed out |
| engine failure | 500 | `server_error` | `inference_failed` | Inference failed |
| unknown model id (`GET /v1/models/{id}`) | 404 | `invalid_request_error` | `model_not_found` | The model '<id>' does not exist (`param` is `model`) |
| unknown path or wrong method | 404 | `invalid_request_error` | `unknown_url` | Unknown request URL: <METHOD> <path> |
| usage unavailable | 500 | `server_error` | `usage_unavailable` | Token usage unavailable |
| empty reply | 500 | `server_error` | `empty_response` | Empty response from model |

The flat `{"error": "<message>"}` body of earlier versions is gone: a client reading `error` as a string breaks. This was a breaking change of 3.0.0.

## Changing the contract

- Additive changes (new optional fields, new routes) are a minor version. Removing or renaming a field or route, or changing a status code, is a major version (`docs/release.md`).
- Keep OpenAI field names (snake_case) so standard clients work.
- Update this file, the README developer guide, `docs/architecture.md` if the flow changes, and add a unit test for the DTO change.

# Departures from OpenAI, breaking changes and client changes (4.0.0)

Part of the REST contract in `docs/standards/api.md` (a separate file because `docs/` files stay under 200 lines). The README developer guide summarises the same lists for integrators; change them together.
A client written for OpenAI's API needs nothing from this file except the first section's limits; a client written for 3.0.0 needs the second and third.

## Departures from OpenAI

Every difference from OpenAI's API that remains in 4.0.0 is an extension (something OpenAI does not have) or a limit (something OpenAI allows and this server does not). Anything not listed here follows OpenAI (the departures are the list to check a client against).

**Authentication and routes**
- The token is accepted as `Authorization: Bearer <token>` (prefix in any case) and also bare, `Authorization: <token>`. Every route needs it, including `/health`.
- `GET /health`, `GET /v1/health` and `GET /v1/load` do not exist in OpenAI's API. Health is `200 {"status": "ok"}` while any model, chat or embedding, is ready, else `503 model_not_loaded`, and names no backend. Load is `{"load": N, "models": {"<id>": n}}`: the chat and embeddings requests held, in all and per ready model.
- Unknown paths, and known paths with another method, answer a `404` with code `unknown_url` in OpenAI's error shape; `/v1` paths check the token first.

**Required model**
- `model` is required on chat and embeddings, an unknown `model` is `404 model_not_found` and a model that is not ready is `503 model_not_loaded` (listed again under the breaking changes).

**Models**
- A model entry has OpenAI's `id`, `object`, `created`, `owned_by` and these extra fields: `kind` (`chat` or `embedding`), `input_modalities` (`text`, `image`, `audio`; no `video` in 4.0.0), `backend` (`CPU`, `GPU`, `NPU`), and, by kind: chat `context_length`, `max_context_length`, `dynamic_context`, `capabilities` (`vision`, `audio`, `tools`, `thinking`); embedding `dimensions`, `supported_dimensions`.
- Only models that are ready are listed. `id` is the file name without its extension; `GET /v1/models/{id}` answers a model that is not ready with `404 model_not_found` (the list and the route show ready models only).

**Chat**
- Extra request fields: `top_k` (default 40) and `reasoning_effort` with its budgets; the defaults for `temperature` (0.8), `top_p` (0.95) and `seed` (0) are fixed, the same for every model (the context size is set in the app, not in the request).
- Extra response field: `message.reasoning_content` (and `delta.reasoning_content` in a stream) for thinking text.
- `n` must be 1. `tool_choice` is `auto` or `none` only (`required` or a named function is `400`); at most 32 tools; tool and schema text is capped (16,384 characters); `tools` together with `response_format` is `400`; `reasoning_tokens` in `usage` and `regex` formats are absent; `top_p` must be above 0. `stop` is a string or 1 to 4 strings of 1 to 64 characters (an empty list means none). `logit_bias` and `parallel_tool_calls` are accepted and ignored, and so is any other field the server does not know (for example `logprobs`).
- Image parts take base64 data URLs only (`data:image/...;base64,...`); no URL is ever fetched, and in chat a part that is not such a URL, or whose base64 does not decode, is dropped without an error (embeddings answer `400` instead). Audio is OpenAI's `input_audio` part (base64, `format` `wav` or `mp3`), at most 32 MiB of audio in all messages of a request (the base64 length gives an upper bound on the decoded size; images are not counted in chat).
- Limits: 256 messages, 4 requests held at once (`503 server_busy` beyond), 120 s waiting for the engine, 10 min per generation (`504`).

**Embeddings** (full contract: `docs/standards/api-embeddings.md`)
- `usage` is always zero (the engine reports no token count). Token-array `input` (OpenAI's `int[]`, `int[][]`) is refused (`Token arrays are not supported`). At most 64 inputs per request (OpenAI allows 2048). `dimensions` must be one of the model's supported lengths. An item may be too long for the engine (1024 tokens): `400 Input too long`, never cut. The server adds no task prefix.
- **Content parts, this API's one extension to OpenAI's request.** An `input` item may be an array of 1 to 16 parts (`text`, `image_url` as a base64 data URL, `input_audio`) embedded together as one input and answered with one vector (video is not accepted in 4.0.0: a `video_url` part is `400` `invalid_request` "input part type must be text, image_url or input_audio", `param` `input`). Per item the engine takes 1024 tokens: text counts as text, an image costs about 128 tokens and audio about 25 tokens a second, within that same limit (8 images or 40 s of audio at most). The decoded image and audio of one request together are at most 32 MiB (`400 Input media too large`).

## Breaking changes in 4.0.0

A client that worked against 3.0.0 can break on these:

1. **`model` is required** on chat and embeddings: a missing or empty `model` is `400` (`param` `model`). 3.0.0 ignored it.
2. **An unknown `model` is `404 model_not_found`** (3.0.0 answered with the loaded model whatever the name). A model of the wrong kind for the route (an embedding model on chat, a chat model on embeddings) is `400`.
3. **Chat while the model loads is `503 model_not_loaded`** (`Retry-After: 5` while it loads); 3.0.0 answered `400`. The same for a model that is unloaded or failed, without `Retry-After`.
4. **`audio_url` is replaced by `input_audio`.** An `audio_url` part is `400` (`audio_url content parts are not supported; send an input_audio part`). Send `{"type": "input_audio", "input_audio": {"data": "<base64>", "format": "wav"}}`.
5. **`backend` is gone from `/health` and `/v1/health`:** they answer `{"status": "ok"}`. The backend of each model is in its `/v1/models` entry.
6. **`DEFAULT_MODEL_ID` is gone** from the app: no model is the default one, every request names its model by id (the file name without its extension, listed by `GET /v1/models`).
7. **`/v1/models` lists every ready model**, chat and embedding, not only the one chat model (its entries have `kind`; a client that needs chat models filters on it), and `data` is empty while none is ready.
8. **Health and load describe the whole server:** `200` while any model is ready, and `/v1/load` counts embeddings requests and has a `models` map.

The nested error body (`{"error": {"message", "type", "code", "param"}}`) is 3.0.0's; 4.0.0 adds the codes `model_not_found` and `unknown_url`, and `param` names `model` for the model errors.

## Client changes for 4.0.0

**Android chatbot** (calls chat)
- Read `GET /v1/models` and show only entries with `kind: "chat"` in the picker; send the chosen `id` as `model`.
- Read the backend (and context) from the chosen model's entry, not from health.
- Handle `503 model_not_loaded` on chat (retry after `Retry-After`, or tell the user to load the model in Edge AI Core) and `404 model_not_found` (the model was removed or renamed: refresh the list).
- Send images as data URLs and audio as `input_audio`, not `audio_url`.

**What To Do** (calls chat)
- Pick a chat model id from `GET /v1/models` (`kind: "chat"`) and send it as `model`; do not rely on a default.
- Handle `503 model_not_loaded` and `404 model_not_found` as above. Health has no `backend`: read it from the model's entry if it is needed.

**The Brain** (calls embeddings)
- Send the embedding model's id from `GET /v1/models` (`kind: "embedding"`) as `model`; a chat model gets `400`.
- Send images and audio as content parts of an `input` item (`image_url` data URL, `input_audio`); one array of parts is one vector. Keep each item inside 1024 tokens (an image about 128, audio about 25 a second) and the request inside 32 MiB of media, at most 64 items.
- Add the task prefix to the text yourself (EmbeddingGemma 2: `task: search result | query: ` for a query, `title: none | text: ` for a document); the server adds none. Ask for `dimensions` 128, 256, 512 or 768 where a shorter vector is wanted.
- Handle `503 model_not_loaded` (retry after `Retry-After`) and `404 model_not_found`; `usage` is zero, so count tokens yourself if you need them.

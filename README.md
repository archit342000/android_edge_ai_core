# Edge AI Core 🚀

**Edge AI Core** is a high-performance Android system service that brings state-of-the-art AI inference directly to your device. Built on **LiteRT-LM (TFLite)**, it provides a secure, private, and extremely low-latency API for local AI processing.

---

## 📥 Download

> **[Download Latest APK (v4.1.0)](app/release/app-release.apk)**

## 🔨 Building from source
The app's look comes from the [Console at Rest](https://github.com/archit342000/console-at-rest) design libraries, built from a checkout of that repository next to this one (`../console-at-rest`, at or after the commit named by `consoleAtRest.commit` in `gradle.properties`). Clone both side by side, then run `./gradlew assembleDebug` with JDK 21 and the Android SDK. Elsewhere, pass `-PconsoleAtRest.dir=<absolute path>`; see `docs/standards/dependencies.md`, "The design checkout".


## ✨ Features

- 🧠 **Multi-Modal Support**: Optimized for Text, Vision, and Audio inference.
- ⚡ **Hardware Acceleration**: Seamlessly switch between **CPU**, **GPU**, and **NPU** backends.
- 🌐 **OpenAI Compatible REST API**: Standard `/v1/chat/completions` and `/v1/embeddings` server running locally on port 8080.
- 🌊 **Streaming Support**: Real-time token generation via Server-Sent Events (SSE).
- 🔄 **Smart Session Reuse**: the KV cache of the previous turn is reused when a request extends it, so multi-turn chats only process the new message.
- 🛡️ **Hardened Security**: Robust API Token management with single-active-token policy.
- 🌌 **Context follows the model**: the context size is set in a model's settings on the Models tab (a model with a fixed context is capped at its own maximum). A model with a dynamic context (Gemma 4) runs at 131,072 tokens when no size is set. See [docs/larger-context.md](docs/larger-context.md) for getting a larger-context Gemma 4 file and measuring what a phone can hold.
- ⏳ **Customizable TTL**: Clients can specify custom Time-To-Live for conversations (the stateless REST chat endpoint does not use it).
- 💾 **Crash Recovery**: Conversations are persisted to local storage and reloaded automatically after restarts.

---

## 📱 App Usage Guide

The app has three tabs: **Server**, **Models** and **Tokens** (a bottom bar on phones, a rail of icons under the app's mark on tablets and a navigation panel with the mark and the app's name on wider screens; both are solid on the open Server tab and frosted on the other two tabs and with Tests and logs open; every reading screen is one centred column of 640 dp).
It follows the Console at Rest design system, in light and dark.

### 1. Initial Setup
1. **Add a model**: In the **Models** tab, tap **Add model** and choose your `.litertlm`, `.bin`, or `.tflite` model file. The app reads the file and lists it under **Chat** or **Embedding** by itself; its row shows the id apps ask for (the file name without its extension), its kind, size and state, and while it copies, how far it is ("Copying… 210 of 485 MB") with a bar. A file whose id is already added, or one the app cannot read, is refused (an id already added before anything is copied; a file that does not start like a LiteRT-LM file before anything is written; one that does but cannot be read is deleted again and refused). A model is added unloaded; the Server tab runs the first chat model (one kept loaded first); with only an embedding model added, Run server keeps it loaded and starts it, and the server is Ready while any model, chat or embedding, is ready.
2. **Choose the backend**: In the **Models** tab, press a model's row to open its own page (each model has its own settings), then pick **CPU**, **GPU** or **NPU** depending on your device's capabilities.
   Optionally set the **Context size (tokens)** (empty = the model's own size; a model with a dynamic context, such as Gemma 4, runs at 131,072 tokens then); smaller values use less memory, and a value above a model's fixed maximum is clamped to it. The model's page shows its running context and maximum; while the server is ready, typing a size above that maximum in those settings shows what it will run at (for example "Qwen3-0.6B allows up to 4,096 tokens, so it will run at 4,096.").
   **Speculative decoding** speeds up generation for models that ship a drafter (for example Gemma 4): **Adaptive** (default) uses it only while it is faster, **On** always, **Off** never. Models without a drafter ignore the setting.
   For multimodal models you can also choose where the **Vision encoder** and the **Audio encoder** run (Auto follows the backend above). Text-only models such as Qwen3-0.6B need no encoder and load normally; they answer text only (image or audio input gets a 400).
   Settings are saved as you change them ("Saved"); a context size that is not a whole number above 0 is not saved ("Not saved", and the box says why). A running server picks them up the next time it starts.
3. **Permissions are asked when they matter**: once the server is ready, a card on the Server tab explains why the app wants to show a notification and to run in the background, with **Not now** and the allow button side by side (one above the other when a screen is too narrow for their words). The microphone is asked for only when you run **Test audio**.

### 2. Managing the Service
- **Run server**: In the **Server** tab, turn on **Run server**. The headline is the state: Off, Starting, Ready or Couldn’t start; under it is a count of the models ("2 models ready", "1 model ready, 1 loading", "1 of 2 models ready"; while starting, the step, such as "Loading embeddinggemma-2-740m…"), then the address `http://localhost:8080` and, while **Allow other devices** is on and the phone has a network address, that address too (for example `http://192.168.1.20:8080`). The server is Ready as soon as one model can answer, while the others still load; a model that could not load says why in its row ("Not enough memory", "Couldn’t load on NPU") and, while another model serves, an amber notice names it and offers **Try again**. By default the server listens on this phone only (`127.0.0.1`); **Allow other devices** lets other devices on the same network reach port 8080 with the token (turn it on only on a network you trust). If the server is running, changing it restarts the server, not the models: the headline reads Starting, "Restarting to apply the network setting…", then Ready; with the server stopped, the switch only saves the setting. With no model the state is Off, **Add model** is the one main button under it and the line says "No models yet. Add one to start the server." With models and the server off, each row says "Loads when the server starts". If no model could load, the state is Couldn’t start, "No model could load", and a red notice says why and offers **Try again** (or **Add model** when the file is missing or cannot be run); when port 8080 is taken it says "Couldn’t open port 8080. Another app may be using it. Close that app, then try again." and, with the models loaded, "The models are loaded, but nothing can reach them." The context size, what the model allows and what else runs are no longer on the Server tab.
- **Notification**: while the service runs it keeps one notification that says what the Server headline says: "Edge AI Core is serving" (and who can use how many models: "Apps on this phone can use 2 models.", "the model" for one) as soon as one model is ready, "Edge AI Core is starting" ("The models are loading.", "The model is loading." for one) while the first loads, and "Edge AI Core couldn’t start" when nothing can listen (for example port 8080 is taken). Pressing it opens the Server tab.
- **Tests and logs**: Open **Tests and logs** (the tab becomes a reading screen with the status line at the top) to pick the **Model to test** (a drop-down of every model with its kind, size and state; the choice is remembered), to run that model's tests, to read the logs, and to try a context size. A chat model has **Test chat**, **Test two turns**, **Test vision**, **Test audio**, **Check health** ("Health check: ok, 2 models ready") and **Check load**, each chat request naming that model; an embedding model has **Embed text**, **Embed image**, **Embed audio** (3 s from the microphone), **Check health**, **Check load** and **List models**, each a real request, and logs how many numbers came back, the vector's length and the time ("Embed text: embeddinggemma-2-740m, 768 numbers, length 1.000, in 31 ms", then "Text and image alike: 0.62"), never the numbers. A test the model cannot take, or any test of a model that is not loaded, is off with its reason above the grid. Trying a size is for chat models: type it under **Context size to try** and press **Try this size**; the app loads the running model at it, then reports whether it loaded, the load time and the memory used ("Tried 8,192 tokens: loaded in 4.2 s on GPU. Memory 2,140 MB, 1,310 MB of it the model. The model is back as it was."), and puts the model back as it was (it needs a ready server, waits while a test runs and is refused while a request or a model load runs). If the microphone is refused, a notice offers **Open settings**.

### 3. API Token Management
The service requires an API token for all requests.
- **Generate token**: In the **Tokens** tab, tap **Generate token**. With a token there, the button reads **Replace token**.
- The token is hidden but for its last four characters; press the eye to show it whole, and **Copy token** to copy it.
- **Single Active Token**: Replacing the token ends the old one; every app must be given the new one. **Replace token** asks first.
- The app keeps one token and does not record which apps use it, so there is no list of apps.
- **Delete token** also asks for confirmation, because it cannot be undone.
- **Back up tokens** / **Restore tokens**: export your token to a JSON file. The file holds the token as plain text; keep it secret. Back up needs a token first. If a backup or a restore fails, a notice at the top of the tab says so and offers to try again (**Back up again**, **Pick another file**) until it works.
- The app also keeps an automatic backup of the token inside its private storage, encrypted with an Android Keystore key. It is used only to recover the token if the app's settings are lost, and it cannot be read on another phone.

### 4. Courier (optional, off by default)
Courier lets your own apps reach this phone's models through your own gateway. It is a single sealed outbound connection that the app opens only while Courier is on; it is switched on in the app, never by another app. While it is on, the service passes the three routes (`POST /v1/chat/completions`, `POST /v1/embeddings`, `GET /v1/models`) to its own server on `127.0.0.1:8080` with the current token, and the REST contract does not change. If there is no token when you pair or switch Courier on, the app makes one (a token you already have is left as it is). If you delete the token while Courier is on, the Courier page says requests are refused until you make one in the **Tokens** tab. The keys are sealed under the Android Keystore and kept out of backups. The notification gains a short line ("Courier is connected."). Courier has its own page, opened from the Courier row in the Server tab's box: pair the phone by scanning the QR code that `courier-admin source pair-phone` shows (Google's code scanner: no camera permission, but it needs Google Play services), compare the fingerprint with the laptop's, then switch Courier on. The page shows the link's state, asks before it replaces or forgets the keys, and Forget keys deletes them and turns Courier off (run `courier-admin source remove` on the laptop too).

---

## 🛠️ Developer Integration Guide

This section is for developers who want to integrate Edge AI Core into their own apps.

## 1. Connection

The service runs a local HTTP server at `http://localhost:8080`. It listens on `127.0.0.1` only, unless **Allow other devices** is on in the Server tab; then another device on the same network uses the phone's Wi-Fi address with port 8080 (for example `http://192.168.1.20:8080`). From a computer, `adb forward tcp:8080 tcp:8080` works with the default.
All endpoints require the `Authorization` header: `Authorization: Bearer <YOUR_API_TOKEN>`.

## 2. API Endpoints

### Chat Completions (Streaming & Non-Streaming)
**POST** `/v1/chat/completions`

Mimics the OpenAI API.

**Request Body:**
```json
{
  "model": "gemma",
  "messages": [
    {"role": "user", "content": "Hello!"}
  ],
  "stream": true,
  "temperature": 0.8,
  "max_tokens": 256
}
```

Also supported: `max_tokens` / `max_completion_tokens`, `top_p`, `top_k`, `presence_penalty`, `frequency_penalty` and `seed`. Values out of range are rejected with `400` (see `docs/standards/api.md`).

Limits: at most 4 chat requests are held at once (the next gets `503 Server busy` with `Retry-After`), a request waits at most 2 minutes for the engine (`503`), and one generation may run 10 minutes (`504`). `finish_reason` is `length` when the reply reached the token cap and `tool_calls` after a tool call. `stop` (a string or up to 4 strings) ends the answer before the first match. Ignored: `logit_bias`, `parallel_tool_calls`. Not supported: `n` above 1 (400), a named `tool_choice` (400), `reasoning_tokens` in `usage`. With `json_schema`, set `additionalProperties: false` to forbid extra properties.

**Tool calling, JSON output and thinking** (supported by models such as Gemma 4; the app does not check support up front, see `docs/standards/api.md`):
```json
{
  "model": "gemma-4-e2b",
  "messages": [{"role": "user", "content": "Weather in Paris?"}],
  "tools": [{"type": "function", "function": {"name": "get_weather", "description": "Current weather",
             "parameters": {"type": "object", "properties": {"city": {"type": "string"}}, "required": ["city"]}}}],
  "reasoning_effort": "high"
}
```
The reply has `finish_reason: "tool_calls"` and `message.tool_calls`; run the tool yourself and send the call and a `{"role": "tool", "tool_call_id": ..., "content": ...}` message back.
`response_format` (`json_object` or `json_schema`) makes the reply valid JSON; thinking text comes back as `reasoning_content`.

**Response (Streaming):**
Returns a stream of Server-Sent Events (SSE).
```
data: {"id":"...","object":"chat.completion.chunk","choices":[{"delta":{"content":"Hello"}}]}

data: {"id":"...","object":"chat.completion.chunk","choices":[{"delta":{"content":"!"}}]}

data: [DONE]
```

### Embeddings
**POST** `/v1/embeddings`

OpenAI's embeddings route, for text (and, as this app's one extension, images and audio), on an embedding model (for example EmbeddingGemma 2; `model` is its id, a chat model gets `400`):
```bash
curl http://localhost:8080/v1/embeddings -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"model": "embeddinggemma-2-740m", "input": ["task: search result | query: tea", "title: none | text: Green tea is..."], "dimensions": 256}'
```
```python
from openai import OpenAI
client = OpenAI(base_url="http://localhost:8080/v1", api_key=api_token)
result = client.embeddings.create(model="embeddinggemma-2-740m", input="task: search result | query: tea")
vector = result.data[0].embedding  # 768 numbers, unit norm
```
`input` is a string or 1 to 64 items, each a non-empty string or an array of content parts (token arrays are refused); `encoding_format` is `float` (default) or `base64` (little-endian float32; the OpenAI SDK decodes it for you); `dimensions` may be 128, 256, 512 or 768 for EmbeddingGemma 2 (the vector is cut, then scaled to length 1). Every vector has unit norm (Euclidean length 1). `usage` is always 0 (the library reports no token count). The server adds no task prefix: put it in the text. Over-long text gets `400 Input too long`; the model's busy queue gets `503` with `Retry-After`. Embedding calls and chat generation do not wait for each other. An item may also be an array of 1 to 16 content parts, which is embedded as one input and gives one vector (the OpenAI Python SDK sends it as it is):
```python
cat = base64.b64encode(open("cat.png", "rb").read()).decode()
image = client.embeddings.create(model="embeddinggemma-2-740m",
    input=[[{"type": "image_url", "image_url": {"url": f"data:image/png;base64,{cat}"}}]])   # one image, one vector
mixed = [{"type": "text", "text": "a cat"}, {"type": "input_audio", "input_audio": {"data": wav_base64, "format": "wav"}}]
```
Parts are `text`, `image_url` (a base64 data URL of PNG or JPEG; WebP is accepted by the server but the engine cannot decode it) and `input_audio` (`format` `wav` or `mp3`); a model without that input gets `400 unsupported_input`, an image or audio the engine cannot read `400 Input could not be decoded`, and the decoded media of a request may total 32 MiB. The 1024-token limit counts the whole item: an image costs about 128 tokens and audio about 25 a second (8 images or 40 s of audio at most). The chat route takes the same `input_audio` part (it replaces 3.0.0's `audio_url`, which is now a `400`). The full contract, with every error, is `docs/standards/api-embeddings.md`.

### List Models
**GET** `/v1/models`

Lists every model that is ready now, chat models first, then embedding models, each by id (a model that is loading, unloaded or failed is not listed):
```json
{"object": "list", "data": [
  {"id": "gemma-4-e2b", "object": "model", "created": 1765000000, "owned_by": "user",
   "kind": "chat", "input_modalities": ["text", "image"], "backend": "GPU",
   "context_length": 8192, "max_context_length": 32768, "dynamic_context": false,
   "capabilities": {"vision": true, "audio": false, "tools": true, "thinking": true}},
  {"id": "embeddinggemma-2-740m", "object": "model", "created": 1765000100, "owned_by": "user",
   "kind": "embedding", "input_modalities": ["text", "image", "audio"], "backend": "CPU",
   "dimensions": 768, "supported_dimensions": [768, 512, 256, 128]}]}
```
`id` is the model file's name without its extension (a chat request's `model` must be the id of one of the server's chat models; percent-encode an id in the retrieve URL). `kind` is `chat` or `embedding`; `input_modalities` lists what the model accepts (`text`, `image`, `audio`); `backend` is the one in use (`CPU`, `GPU` or `NPU`). `created` is when the model was loaded, in epoch seconds.

Chat entries also have `context_length`, the effective context in tokens (the size set in the app after the clamp to the model's maximum, else the model's declared maximum), and `max_context_length`, the maximum the model file declares; each is left out when unknown. `dynamic_context` is true when that maximum is not a hard limit (`context_length` may exceed it). In `capabilities`, `vision` and `audio` say whether image or audio input is accepted; `tools` and `thinking` come from the model's metadata and can be false for a model that works.

Embedding entries have `dimensions`, the full vector length, and `supported_dimensions`, the lengths a vector can be cut to. While no model is ready, `data` is an empty list; with no model to load the server is not running.

### Retrieve a Model
**GET** `/v1/models/{id}`

The same entry as in the list, for a model that is ready. An id that is unknown, or a model that is not ready, gets `404` with code `model_not_found` (`{"error": {"message": "The model 'x' does not exist", "type": "invalid_request_error", "code": "model_not_found", "param": "model"}}`).

### Unknown URLs
Any other path, or a known path with another method (for example `POST /v1/models`), gets `404` with `{"error": {"message": "Unknown request URL: GET /v1/nope", "type": "invalid_request_error", "code": "unknown_url", "param": null}}`. Under `/v1` the token is checked first, so a request without a valid token gets `401`.

### Health Check
**GET** `/v1/health`
Returns `{"status": "ok"}` while at least one model (chat or embedding) is ready, else `503` `model_not_loaded`. It names no backend (4.0.0): the backend of each model is in its `/v1/models` entry. `/health` answers the same.

### Server Load
**GET** `/v1/load`
Returns `{"load": N, "models": {"<id>": n, ...}}` where N is the number of requests (chat and embeddings) held across all models and `models` lists every ready model with the number held for it (0 when idle). `503` `model_not_loaded` when no model is ready.

### Differences from OpenAI, and changing from 3.0.0 to 4.0.0
The server follows OpenAI's shapes, with a few documented extensions (`/health`, `/v1/health`, `/v1/load`, extra `/v1/models` fields, content parts for images and audio in embeddings). 4.0.0 breaks 3.0.0 clients in a few places: `model` is required and must name a loaded model, chat while its model loads is `503`, `audio_url` becomes `input_audio`, and health has no `backend`. The full lists, and what each client app must change, are in [docs/standards/api-departures.md](docs/standards/api-departures.md).

---

## 3. Integration Examples

### Kotlin (OkHttp)

```kotlin
val client = OkHttpClient()
val request = Request.Builder()
    .url("http://localhost:8080/v1/chat/completions")
    .addHeader("Authorization", "Bearer $apiToken")
    .post(requestBody)
    .build()

val response = client.newCall(request).execute()
// Read stream from response.body?.byteStream()
```

### Python

```python
import requests

url = "http://localhost:8080/v1/chat/completions"
headers = {"Authorization": f"Bearer {api_token}"}
data = {
    "model": "gemma",
    "messages": [{"role": "user", "content": "Tell me a joke."}],
    "stream": True
}

response = requests.post(url, headers=headers, json=data, stream=True)
for line in response.iter_lines():
    if line:
        print(line.decode('utf-8'))
```

---

## 4. Best Practices

1.  **State Management**: The server uses a transient conversation ID for each request to maintain context within the engine, but the REST API itself is stateless. Send the full conversation history in the `messages` array every time; the server reuses its cache automatically when the history extends the previous request.
2.  **System prompt**: put instructions in a `system` message; with none, the model's own default applies (no built-in prompt). A request with only system messages is rejected with 400.
3.  **Reuse**: send the assistant's reply back exactly as received (unchanged text); an edited or trimmed reply, a changed earlier message or different settings make the server rebuild the context (correct, just slower).
4.  **Streaming**: Use `stream: true` for the best user experience, as Large Language Models can take time to generate full responses. Closing a connection, streaming or not, cancels the request at once: a request still waiting for the engine gives up its place, and a running one stops before generating any more text. The engine does not interrupt the initial prompt processing, so a request dropped during it keeps the engine busy until that part ends.
5.  **Token usage**: responses carry real `usage` (prompt, completion, total and cached prompt tokens). For streams, send `"stream_options": {"include_usage": true}` to get a final usage chunk before `data: [DONE]`.
6.  **Error Handling**: Check for HTTP status codes: 401 for an invalid token; while a model loads or reloads, chat for that model answers 503 `Model not loaded` (with `Retry-After: 5` while it loads) and `/health`, `/v1/health` and `/v1/load` answer 503; with no model to load the server is not running and the connection is refused; when another app holds port 8080 nothing of Edge AI Core listens (`docs/standards/api.md`). Every error body (and every streamed error event) is OpenAI's `{"error": {"message", "type", "code", "param"}}`; branch on `error.code` (the list is in `docs/standards/api.md`), and `param` names the offending field (`model` for the errors below) and is `null` when no single field is at fault. `model` is required: a missing or empty `model` is `400`, an unknown id `404` (`model_not_found`), an embedding model on chat `400`, a model that is not loaded `503` (`model_not_loaded`; `Retry-After: 5` only while it loads).

---

## 5. Troubleshooting
    
- **"Model not loaded"**: Ensure the service is started in the Edge AI Core app.
- **"Invalid API token"**: Generate a new token in the app and update your client.
- **Connection Refused**: Ensure your app has internet permissions (though localhost usually works without strictly needing it, `android:usesCleartextTraffic="true"` is required in your manifest if not using HTTPS).

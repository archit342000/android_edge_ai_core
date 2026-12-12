# Embeddings API: `POST /v1/embeddings`

The contract of the embeddings route, written to be implemented a second time (a LiteRT server on another machine) from this file alone.
It follows OpenAI's `POST /v1/embeddings` for text input; where it differs, the difference is stated. The one extension is the content parts (images, audio) of an `input` item, below. Authentication and the error body are restated here so this file stands alone; the other routes and the whole catalogue of codes are in `docs/standards/api.md`, which wins if the two ever differ. Code: `OpenAIServer.kt` (route), `EmbeddingRequestValidator.kt`, `EmbeddingEncoding.kt`,
`OpenAIModels.kt` (`EmbeddingRequest`, `EmbeddingResponse`), `MessageParts.kt` (the media rules shared with chat).

## Request

`POST /v1/embeddings`, `Authorization: Bearer <token>` (the prefix `Bearer ` in any letter case; a bare `<token>` is accepted too; surrounding whitespace is ignored), `Content-Type: application/json` (a charset parameter is fine), body a JSON object in UTF-8. Unknown fields are ignored.

| Field | Type | Rule |
|-------|------|------|
| `model` | string, required | the id of a model of kind `embedding` from the server's model list (the file name without its extension; compared exactly, case-sensitive); a model of kind `chat` is refused (see Errors) |
| `input` | string, or array of 1 to 64 items, required | an item is a string of at least 1 character (whitespace counts as a character; the text is never trimmed), or an array of 1 to 16 content parts (see Content parts). A string is one item; an array is a batch, answered in the same order, one vector per item |
| `encoding_format` | `"float"` or `"base64"` | default `"float"`; JSON `null` counts as absent; anything else is a 400 |
| `dimensions` | integer | optional; JSON `null` counts as absent. A JSON integer literal that is one of the model's supported lengths; otherwise a 400 |
| `user` | any | accepted and ignored |

`input` is refused (400, `param` `input`) when it is missing or `null`, an empty string or an array with an empty string, an empty array, an array of more than 64 items, a number, a boolean, an object, or an array with an item that is neither a string nor an array of content parts.
An array of at most 64 items whose items are all numbers, or all non-empty arrays of numbers (an array of more than 64 items is refused with the `input must be a string or an array of 1 to 64 items...` message of row 7, whatever it holds) (OpenAI's token-id forms `int[]` and `int[][]`), is refused with the message `Token arrays are not supported` (the library takes no token input).

`dimensions` must be a JSON number written as an integer (`256`; not `256.0`, `2.56e2`, `"256"`, or a number that does not fit a 32-bit signed integer). The supported lengths of a model of N values are N together with each of 512, 256 and 128 that is smaller than N (EmbeddingGemma 2, N = 768: 128, 256, 512, 768); `dimensions` equal to N is the same as leaving it out.
A model whose length is not known supports no `dimensions` value. The vector is cut to its first `dimensions` values by the engine (`EmbeddingOptions.outputSize`) and then L2-normalised.

Each item is limited to the longest sequence the engine accepts (the parts of an item add up): 1024 tokens for EmbeddingGemma 2 with LiteRT-LM 0.19.1 and its default `maxInputLength` (the model file lists longer sequences, but asking the engine for 8192 killed the app's process on an 8 GB emulator, so the default stays). About 3 characters of English text per token is a rough guide. The server counts no tokens: an item the engine refuses as too long (its message says the sequence length exceeds the maximum supported signature length) is a 400 `Input too long` (`param` `input`), never silently cut; in a batch, one failing item (too long, or one the engine cannot decode) fails the whole call: no partial result is returned.
No prefix and no special text is added: the caller adds the model's task prefix, for EmbeddingGemma 2 for example `task: search result | query: ` for a query and `title: none | text: ` for a document.

## Content parts

An `input` item may be an array of 1 to 16 parts instead of a string. The parts of one item are embedded together as one input, in the order given, and give **one vector**: `"input": [[{text part}, {image part}]]` is one item, one vector; `"input": ["a cat", [{image part}]]` is two items, two vectors, `index` 0 and 1. A part is a JSON object with a string `type`; unknown fields (`detail`) are ignored.

| `type` | Shape | Rules |
|--------|-------|-------|
| `text` | `{"type": "text", "text": "..."}` | `text` a non-empty string, taken verbatim |
| `image_url` | `{"type": "image_url", "image_url": {"url": "data:image/<type>;base64,<data>"}}` | `<type>` is `png`, `jpeg` or `webp` (lower case); only base64 data URLs, no URL is ever fetched; `<data>` non-empty |
| `input_audio` | `{"type": "input_audio", "input_audio": {"data": "<base64>", "format": "wav"}}` | `format` is `wav` or `mp3`; `data` non-empty |

The text part takes the same prefixes as plain text; image and audio parts take none (the caller writes the task prefix into the text; the server adds none). Base64 is standard RFC 4648 with `=` padding (a length that is a multiple of 4, no whitespace, no URL-safe alphabet). The bytes go to the engine as they are: the engine reads the container from the bytes (a WAV sent with `format` `mp3` was embedded all the same), so `format` only has to be one of the two words. The same `input_audio` part is what `/v1/chat/completions` takes (`audio_url`, 3.0.0's audio part, is removed and a 400 in chat).

A model takes a part type only when its entry has that input: an `image_url` part needs image input and an `input_audio` part audio input (EmbeddingGemma 2 has both, with the vision and audio backends set). Otherwise the request is `400`, code `unsupported_input`, `param` `input`, message `Model does not support image input` or `Model does not support audio input`, whatever the part holds.
At most 16 parts per item. The decoded image and audio of one request together are at most 32 MiB (33,554,432 bytes; each payload counts its base64 length x 3 / 4 less its `=` padding, from the text, before anything is decoded); more is `400` `Input media too large` (`param` `input`); this check comes before any payload is read, so it wins over a malformed payload in the same request. There is no other limit on the size of the body.

**What the engine accepts** (LiteRT-LM 0.19.1, EmbeddingGemma 2 740M, CPU vision and audio backends, measured on an emulator): the 1024 token limit of a text counts the whole item. An image costs about 128 tokens (8 images fit one item, 9 do not; one image beside about 600 words of text fit in the measured case, so the 3-characters-per-token guide above is rough and the engine's count decides); its pixel size does not matter (it is resized to at most 1260 patches: a 4000x3000 image was accepted); PNG and JPEG are decoded, WebP is not: a `data:image/webp` URL passes the checks on the request but the engine's decoder answers "unknown image type", so a WebP image is `400 Input could not be decoded` (a second server may accept WebP if its engine decodes it). Audio costs about 25 tokens a second: 16 kHz mono WAV of 40 s fits, 41 s does not. A longer item is `400 Input too long` (`param` `input`), the same as a long text, and in a batch one such item fails the whole call. An image or audio item that is not an image or audio the engine reads is `400 Input could not be decoded` (`param` `input`). Time on the emulator CPU: about 2.5 s for one image, about 0.5 s for 2 s of audio, about 5 s for 40 s of audio.

## Response

`200`, `Content-Type: application/json`, compact JSON (a client must not rely on key order, which is the one shown):

```json
{"object":"list","data":[{"object":"embedding","index":0,"embedding":[0.0123,-0.0456]}],"model":"embeddinggemma-2-740m","usage":{"prompt_tokens":0,"total_tokens":0}}
```

| Field | Value |
|-------|-------|
| `object` | `"list"` |
| `data` | one item per input item, in input order |
| `data[].object` | `"embedding"` |
| `data[].index` | 0-based position of the item in `input` (a string input is index 0) |
| `data[].embedding` | `float`: a JSON array of numbers; `base64`: a string (see below) |
| `model` | the id of the model that served the request |
| `usage` | `prompt_tokens` and `total_tokens`, both `0`: LiteRT-LM reports no token count |

Every vector is L2-normalised (the server sets `EmbeddingOptions.normalize = true`): its Euclidean norm is 1 (within float32 rounding), after the cut when `dimensions` is given.
The same text gives the same vector (within 1e-6) on every call. Length: `dimensions`, else the model's own (768 for EmbeddingGemma 2).

**Base64.** With `encoding_format: "base64"` each `embedding` is the vector's values as IEEE-754 binary32 (float32) in **little-endian** byte order, packed with no header or separator (4 bytes per value, so a 768-value vector is 3072 bytes), encoded in standard base64 (RFC 4648 section 4, alphabet `A-Za-z0-9+/`, `=` padding, no line breaks), 4096 characters for 768 values. Decoding gives the same numbers as the `float` response for the same input, within 1e-6. Example: the values `1.0, -2.5, 0.0` are the bytes `00 00 80 3F 00 00 20 C0 00 00 00 00`, the string `AACAPwAAIMAAAAAA`.

## Errors

The body is OpenAI's nested error, with `param` always present (JSON `null` when no single field is at fault), for example `{"error": {"message": "model is required", "type": "invalid_request_error", "code": "invalid_request", "param": "model"}}`. Checks run in this order and the first failure answers.

| Order | Case | Status | `type` | `code` | `message` | `param` |
|-------|------|--------|--------|--------|-----------|---------|
| 1 | bad or missing token | 401 | `authentication_error` | `invalid_api_key` | Invalid or missing API key | null |
| 2 | body is not a JSON object of the expected shape (a `Content-Type` that is missing or not JSON, malformed JSON, empty body, `null`, a field of the wrong JSON kind such as a number or object for `model`; for `input`, `encoding_format` and `dimensions` a wrong kind has its own row below) | 400 | `invalid_request_error` | `invalid_request_body` | Invalid request body | null |
| 3 | `model` missing or empty | 400 | `invalid_request_error` | `invalid_request` | model is required | `model` |
| 4 | `model` names no model | 404 | `invalid_request_error` | `model_not_found` | The model '`<id>`' does not exist | `model` |
| 5 | `model` is a chat model (any state) | 400 | `invalid_request_error` | `invalid_request` | The model '`<id>`' does not support this endpoint | `model` |
| 6 | the embedding model is loading, unloaded or failed, or was unloaded while the request waited for the model (a call already running in the engine finishes) | 503 | `server_error` | `model_not_loaded` | Model not loaded | `model` |
| 7 | `input` invalid in shape: see Request and Content parts (the shape of every item and part, before anything is read from it): missing or `null`: `input is required`; an empty string: `input must not contain an empty string`; an empty array, more than 64 items, more than 16 parts, or an item that is a number, object or boolean: the `input must be...` text; token ids: `Token arrays are not supported`; a part with an unknown or missing `type`: `input part type must be text, image_url or input_audio` | 400 | `invalid_request_error` | `invalid_request` | `input is required`, `input must be a string or an array of 1 to 64 items, each a string or an array of 1 to 16 content parts`, `input must not contain an empty string`, `Token arrays are not supported` or `input part type must be text, image_url or input_audio` | `input` |
| 8 | a part type the model's entry does not take | 400 | `invalid_request_error` | `unsupported_input` | `Model does not support image input` or `Model does not support audio input` | `input` |
| 9 | the decoded media of the request over 32 MiB | 400 | `invalid_request_error` | `invalid_request` | Input media too large | `input` |
| 10 | a part's fields or payload invalid | 400 | `invalid_request_error` | `invalid_request` | `text must be a non-empty string`, `image_url must be an object with a base64 data URL of image/png, image/jpeg or image/webp`, `input_audio needs base64 data and a format of wav or mp3` or `input contains malformed base64` | `input` |
| 11 | `encoding_format` invalid | 400 | `invalid_request_error` | `invalid_request` | encoding_format must be float or base64 | `encoding_format` |
| 12 | `dimensions` not an integer | 400 | `invalid_request_error` | `invalid_request` | dimensions must be an integer (also for an integer that does not fit 32 bits) | `dimensions` |
| 13 | `dimensions` not supported | 400 | `invalid_request_error` | `invalid_request` | dimensions must be one of 128, 256, 512, 768 (the model's list; `dimensions is not supported by this model` when its length is unknown) | `dimensions` |
| 14 | an item is too long for the model (text, images or audio), or an image or audio the engine cannot decode | 400 | `invalid_request_error` | `invalid_request` | `Input too long` or `Input could not be decoded` | `input` |
| 15 | more than 4 calls held on this model, or the call waited more than 120 s for the model | 503 | `server_error` | `server_busy` | Server busy | null |
| 16 | the engine failed, returned a different number of vectors than items, or a vector of the wrong length or with a value JSON cannot carry, or any other failure that was not foreseen | 500 | `server_error` | `inference_failed` | Inference failed | null |

The 503 of row 6 carries `Retry-After: 5` only while the model is loading (when it is unloaded or failed a retry does not help until the model is loaded again, so there is none); row 15 always carries `Retry-After: 5`. Error bodies are `application/json`. Messages are fixed and never contain the input or an exception text; the cause of a 500 goes to the log (its class only).

## Concurrency

Each embedding model has its own lock, held-call cap (4: one running, three waiting) and queue wait (120 s); calls to one model run one at a time, in arrival order. A chat generation never takes this lock, so it does not delay an embedding call and an embedding call does not delay it, and the embedding calls are counted in `GET /v1/load` (in the total and for their model, from the route until the reply is sent or the client leaves). A client that closes the connection while its call still waits for the lock leaves the queue; a call already running in the engine cannot be interrupted and finishes. A batch of 64 long texts holds the model for its whole length.

## Example

```bash
curl -s http://localhost:8080/v1/embeddings \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"model": "embeddinggemma-2-740m", "input": ["task: search result | query: tea"], "dimensions": 256}'
```

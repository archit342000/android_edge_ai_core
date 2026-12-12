# Embeddings API: `POST /v1/embeddings`

The contract of the embeddings route, written to be implemented a second time (a LiteRT server on another machine) from this file alone.
It follows OpenAI's `POST /v1/embeddings` for text input; where it differs, the difference is stated. The other routes, authentication, the error body
and the catalogue of codes are in `docs/standards/api.md`. Code: `OpenAIServer.kt` (route), `EmbeddingRequestValidator.kt`, `EmbeddingEncoding.kt`,
`OpenAIModels.kt` (`EmbeddingRequest`, `EmbeddingResponse`).

## Request

`POST /v1/embeddings`, `Authorization: Bearer <token>` (as every route), `Content-Type: application/json`, body a JSON object. Unknown fields are ignored.

| Field | Type | Rule |
|-------|------|------|
| `model` | string, required | the id of an embedding model from the server's model list; routed as a chat request (see Errors) |
| `input` | string, or array of 1 to 64 strings, required | every string at least 1 character. A string is one text; an array is a batch, answered in the same order |
| `encoding_format` | `"float"` or `"base64"` | default `"float"`; JSON `null` counts as absent; anything else is a 400 |
| `dimensions` | integer | optional; JSON `null` counts as absent. A JSON integer literal that is one of the model's supported lengths; otherwise a 400 |
| `user` | any | accepted and ignored |

`input` is refused (400, `param` `input`) when it is missing or `null`, an empty string or an array with an empty string, an empty array, an array of more than 64 items, a number, a boolean, an object, or an array with a non-string item.
An array of at most 64 items whose items are all numbers, or all non-empty arrays of numbers (an array of more than 64 items is refused as too long, whatever it holds) (OpenAI's token-id forms `int[]` and `int[][]`), is refused with the message `Token arrays are not supported` (the library takes no token input).
Content parts (images, audio) are not accepted by this version of the route.

`dimensions` must be a JSON number written as an integer (`256`; not `256.0`, `2.56e2`, `"256"`, or a number that does not fit a 32-bit signed integer). The supported lengths of a model of N values are N together with each of 512, 256 and 128 that is smaller than N (EmbeddingGemma 2, N = 768: 128, 256, 512, 768); `dimensions` equal to N is the same as leaving it out.
A model whose length is not known supports no `dimensions` value. The vector is cut to its first `dimensions` values by the engine (`EmbeddingOptions.outputSize`) and then L2-normalised.

Each text is limited to the longest sequence the engine accepts: 1024 tokens for EmbeddingGemma 2 with LiteRT-LM 0.19.1 and its default `maxInputLength` (the model file lists longer sequences, but asking the engine for 8192 killed the app's process on an 8 GB emulator, so the default stays). About 3 characters of English text per token is a rough guide. The server counts no tokens: a text the engine refuses as too long (its message says the sequence length exceeds the maximum supported signature length) is a 400 `Input too long` (`param` `input`), never silently cut; in a batch, one too-long text fails the whole call.
No prefix and no special text is added: the caller adds the model's task prefix, for EmbeddingGemma 2 for example `task: search result | query: ` for a query and `title: none | text: ` for a document.

## Response

`200`, `Content-Type: application/json`, compact JSON with the keys in this order (a JSON object's key order carries no meaning, a client must not rely on it):

```json
{"object":"list","data":[{"object":"embedding","index":0,"embedding":[0.0123,-0.0456]}],"model":"embeddinggemma-2-740m","usage":{"prompt_tokens":0,"total_tokens":0}}
```

| Field | Value |
|-------|-------|
| `object` | `"list"` |
| `data` | one item per input text, in input order |
| `data[].object` | `"embedding"` |
| `data[].index` | 0-based position of the text in `input` (a string input is index 0) |
| `data[].embedding` | `float`: a JSON array of numbers; `base64`: a string (see below) |
| `model` | the id of the model that served the request |
| `usage` | `prompt_tokens` and `total_tokens`, both `0`: LiteRT-LM reports no token count |

Every vector is L2-normalised (the server sets `EmbeddingOptions.normalize = true`): its Euclidean norm is 1 (within float32 rounding), after the cut when `dimensions` is given.
The same text gives the same vector (within 1e-6) on every call. Length: `dimensions`, else the model's own (768 for EmbeddingGemma 2).

**Base64.** With `encoding_format: "base64"` each `embedding` is the vector's values as IEEE-754 binary32 (float32) in **little-endian** byte order, packed with no header or separator (4 bytes per value, so a 768-value vector is 3072 bytes), encoded in standard base64 (RFC 4648 section 4, alphabet `A-Za-z0-9+/`, `=` padding, no line breaks), 4096 characters for 768 values. Decoding gives the same numbers as the `float` response for the same input, within 1e-6. Example: the values `1.0, -2.5, 0.0` are the bytes `00 00 80 3F 00 00 20 C0 00 00 00 00`, the string `AACAPwAAIMAAAAAA`.

## Errors

The body is the nested error of `api.md` (`message`, `type`, `code`, `param`; `param` always present). Checks run in this order and the first failure answers.

| Order | Case | Status | `type` | `code` | `message` | `param` |
|-------|------|--------|--------|--------|-----------|---------|
| 1 | bad or missing token | 401 | `authentication_error` | `invalid_api_key` | Invalid or missing API key | null |
| 2 | body is not a JSON object of the expected shape (a `Content-Type` that is missing or not JSON, malformed JSON, empty body, `null`, a field of the wrong JSON kind such as a number or object for `model`; for `input`, `encoding_format` and `dimensions` a wrong kind has its own row below) | 400 | `invalid_request_error` | `invalid_request_body` | Invalid request body | null |
| 3 | `model` missing or empty | 400 | `invalid_request_error` | `invalid_request` | model is required | `model` |
| 4 | `model` names no model | 404 | `invalid_request_error` | `model_not_found` | The model '`<id>`' does not exist | `model` |
| 5 | `model` is a chat model (any state) | 400 | `invalid_request_error` | `invalid_request` | The model '`<id>`' does not support this endpoint | `model` |
| 6 | the embedding model is loading, unloaded or failed, or was unloaded while the request ran | 503 | `server_error` | `model_not_loaded` | Model not loaded | `model` |
| 7 | `input` invalid (see Request) | 400 | `invalid_request_error` | `invalid_request` | `input is required`, `input must be a string or an array of 1 to 64 strings`, `input must not contain an empty string` or `Token arrays are not supported` | `input` |
| 8 | `encoding_format` invalid | 400 | `invalid_request_error` | `invalid_request` | encoding_format must be float or base64 | `encoding_format` |
| 9 | `dimensions` not an integer | 400 | `invalid_request_error` | `invalid_request` | dimensions must be an integer (also for an integer that does not fit 32 bits) | `dimensions` |
| 10 | `dimensions` not supported | 400 | `invalid_request_error` | `invalid_request` | dimensions must be one of 128, 256, 512, 768 (the model's list; `dimensions is not supported by this model` when its length is unknown) | `dimensions` |
| 11 | a text is too long for the model | 400 | `invalid_request_error` | `invalid_request` | Input too long | `input` |
| 12 | more than 4 calls held on this model, or the call waited more than 120 s for the model | 503 | `server_error` | `server_busy` | Server busy | null |
| 13 | the engine failed, returned a different number of vectors than texts, or a vector of the wrong length or with a value JSON cannot carry, or any other failure that was not foreseen | 500 | `server_error` | `inference_failed` | Inference failed | null |

The 503 of row 6 carries `Retry-After: 5` only while the model is loading; row 12 always carries `Retry-After: 5`. Messages are fixed and never contain the input or an exception text; the cause of a 500 goes to the log (its class only).

## Concurrency

Each embedding model has its own lock, held-call cap (4: one running, three waiting) and queue wait (120 s); calls to one model run one at a time, in arrival order. A chat generation never takes this lock, so it does not delay an embedding call and an embedding call does not delay it, and the embedding calls are not counted in `GET /v1/load`. A client that closes the connection while its call still waits for the lock leaves the queue; a call already running in the engine cannot be interrupted and finishes. A batch of 64 long texts holds the model for its whole length.

## Example

```bash
curl -s http://localhost:8080/v1/embeddings \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"model": "embeddinggemma-2-740m", "input": ["task: search result | query: tea"], "dimensions": 256}'
```

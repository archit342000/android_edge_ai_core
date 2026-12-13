# Context size, larger-context Gemma 4 files and the context probe

What decides how many tokens a conversation can hold, how to get a larger-context Gemma 4 `.litertlm`, and how to read **Try this size** in Tests and logs (the context probe).
The app makes no fixed promise: the context follows the model file and the **Context size (tokens)** setting in the model's settings (Models tab).

## What decides the context

| Model file declares | Setting empty | Setting set to N |
|---------------------|---------------|------------------|
| a fixed maximum M (for example Qwen3-0.6B: 4096) | the engine's own default (the Server tab says "The model’s own"; `/v1/models` reports M) | the engine gets min(N, M); the settings note it |
| a dynamic context, maximum M as its shipped size (Gemma 4 E2B declares 4096) | `ContextLimit.DYNAMIC_DEFAULT`, 131072 tokens | N, even above M |

A dynamic model with no size set runs at 131072 because the declared 4096 is only the size the file ships with; on the emulator Gemma 4 E2B loaded at 32768, 65536 and 131072 with PSS between 0.90 and 0.96 GB at load and answered a chat at each (see the measurements below). `/v1/models` `context_length` and the Server tab show the effective size. If a load fails at the default, the error says to try a smaller context size and points to the probe. Memory is the real limit, and it differs per phone.

## Getting a larger-context Gemma 4 file

- **The official file.** `litert-community/gemma-4-E2B-it-litert-lm` on Hugging Face. Its model card (read 2026-12-06, not rechecked since) says the file supports up to 32k tokens; a separate web-optimised `gemma-4-E2B-it-gpu.litertlm` is listed as supporting up to 128k, for the web runtime (not tested with this app).
- **Convert it yourself (unverified here).** The LiteRT generative conversion (`litert-torch`, https://developers.google.com/edge/litert/conversion/pytorch/genai) exports a Hugging Face model to a `.litertlm`: `litert-torch export_hf --model=<hugging face id> --output_dir=<dir>`, with `--cache_length=<tokens>` for the KV-cache length and `--quantization_recipe` for quantisation. The docs show `--cache_length` only in a Google Tensor NPU example, so check the current page. It is **not verified** that a Gemma 4 export with a large `--cache_length` loads in LiteRT-LM 0.19.1 (this app) or how much memory it needs.
- **Then:** add the file with **Add model** on the Models tab, set the context size in the model's settings (Models tab), start the server and run the probe.

## Reading the probe

Start the server, open **Tests and logs** (the tab becomes a reading screen), type a size under **Context size to try**, press **Try this size** (it says Trying… while it runs; a size that is not a whole number above 0 shows a red line under the box and sends nothing). The app closes the running engine, loads the same model, backend and settings at that size, measures, closes it and loads the original engine again. One line goes to the log:

| Part | Meaning |
|------|---------|
| `Tried N tokens: loaded in S s on BACKEND` | the load worked; S is the load time of the probe engine alone (numbers take a comma: 8,192) |
| `this model stops at M, so M was used` | a fixed-context model clamps N to M, as a real start does; the probe tested M |
| `Memory X MB, Y MB of it the model` | this process's PSS with the probed engine loaded, and the rise over the PSS with no engine; approximate (freed memory may not be returned yet) |
| `the model didn't load` | the load threw: this size does not fit this backend or memory |
| `loading took too long` | the load took over 300 s and is given up on |
| `The model is back as it was` / `couldn't be put back` | the previous engine is restored on the same backend, never on another; if it could not be, no model is loaded and the status turns to an error: start the server again |
| `the app was stopped while loading` | the process died during the probe (usually memory); the server must be started again, with a smaller size |

What a probe does and does not do:

- It **loads**, it does not generate. On the emulator the engine did not allocate for the size at load (see below), so a size that loads can still fail on a long prompt, and the memory read at load is a floor (the same model uses about 2.3 GB PSS after its first chat). After a probe passes, send a long request at that size (the owner checks below).
- It needs a ready server, refuses while a request or a start is running ("Can’t try a size while a request or a model load is running." or "Can't try a size: no model is running."), and refuses a second probe while one runs. While it runs (a few seconds to a minute), other requests wait for the engine and then get the usual busy (503) or model-not-loaded answer.
- It drops the cached conversations (the next request prefills in full).
- The load has the same 300 s limit as a start. The native call itself cannot be interrupted: after the limit the probe reports it, restores the model, and the late engine is closed when it returns.
- Stopping the server during a probe closes whatever it loaded and restores nothing.

## Measured

Emulator `claude_edgeaicore_api34`, CPU, debug build, 2026-12-07, Gemma 4 E2B (`gemma-4-E2B-it.litertlm`, declares 4096, dynamic):

| Probe size | Result | Load time | PSS at load |
|------------|--------|-----------|-------------|
| 32768 | loaded | 1.5 s | 896 MB |
| 65536 | loaded | 1.6 s | 940 MB |
| 131072 | loaded | 1.5 s | 960 MB |
| 1000000 | loaded | 1.6 s | 953 MB |
| 9999999 | loaded | 1.7 s | 946 MB |

Fixed-context Qwen3-0.6B (declares 4096): a probe at 2048 loaded at 2048 and at 8192 loaded at 4096 (clamped). The emulator cannot show a ceiling for Gemma 4: the size changes neither the load time nor the memory at load. Real-phone ceilings are owner checks.

## Owner checks

On each phone and model of interest, with the real backend:

1. Try 32768, 65536, 131072 (and 262144 where the file declares it), on CPU and on GPU; note the result, load time and memory.
2. At the largest size that loaded, set it in the model's settings (Models tab) and send one long request (near that many tokens); note the memory and whether it answers.
3. With no size set, start Gemma 4 and check the memory at the 131072 default on the phone.
4. Record each result in `docs/testing-on-device.md` and the ticket.
5. If you convert a larger-context Gemma 4 file, check that it loads at all in this app and repeat 1 and 2 with it.

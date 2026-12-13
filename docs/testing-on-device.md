# Testing on an emulator or device

How to build the app, install it and exercise it against a real model, so behaviour can be checked while a change is being implemented.
Unit tests and lint are in `docs/standards/testing.md`; this file covers runtime checks. Everything below is wrapped by `scripts/device.sh`.

## One-time setup

| Item | Setup |
|------|-------|
| SDK | `~/Android/Sdk` (or `ANDROID_HOME`) with `platform-tools`, `emulator` and `cmdline-tools/latest` (`sdkmanager`, `avdmanager`) |
| System image | `sdkmanager "system-images;android-34;google_apis;x86_64"` (API 34 matches `targetSdk`; no Play Store, lighter) |
| Test emulator | `avdmanager create avd -n claude_edgeaicore_api34 -k "system-images;android-34;google_apis;x86_64" -d pixel_7`, then set `hw.ramSize=8192` and `disk.dataPartition.size=16G` in `~/.android/avd/claude_edgeaicore_api34.avd/config.ini` |
| Test model | a `.litertlm` in `~/.cache/edgeaicore-test-models/` (see "Models"; Gemma 4 E2B for multimodal, Qwen3-0.6B for text only) |
| Host | KVM (`/dev/kvm`) for emulator speed |

Use only the dedicated emulators for automated runs, never the owner's own emulators or app data: `claude_edgeaicore_api34`, and
`claude_edgeaicore_api26` for UI-only checks below API 31 (solid surfaces; no model). Create the second with
`sdkmanager "system-images;android-26;default;x86_64"` and `avdmanager create avd -n claude_edgeaicore_api26 -k "system-images;android-26;default;x86_64" -d pixel_7` (x86_64: the APK has no 32-bit x86 libraries), then boot it with `AVD=claude_edgeaicore_api26 PORT=5586 scripts/device.sh boot`.
`scripts/device.sh boot` starts it with `-read-only -no-snapshot`, so nothing is written back and every boot starts clean.

## Quick start

```bash
MODEL=~/path/to/model.litertlm scripts/device.sh up      # boot, build, install, copy model, start on CPU, token, forward
scripts/device.sh api GET /v1/health                       # {"status": "ok"} [HTTP 200]
scripts/device.sh api POST /v1/chat/completions '{"model":"<model id>","messages":[{"role":"user","content":"Say hi"}],"stream":true}'
scripts/device.sh logs > logcat.txt; scripts/device.sh screenshot shot.png
scripts/device.sh down                                     # remove forward, stop emulator, delete token
```

`scripts/device.sh help` lists every command and environment variable. A clean `up` takes about 2.5 minutes:
boot about 30 s, build and install a few seconds, model copy about 70 s for 3.6 GB, model ready about 33 s.

## What each step does

| Step | Command | Notes |
|------|---------|-------|
| Boot | `boot` | Headless, read-only, console port 5584 (`emulator-5584`); animations turned off |
| Build | `build` | `./gradlew assembleDebug` gives `app/build/outputs/apk/debug/app-debug.apk` |
| Install | `install` | `adb install -r`, grants runtime permissions and whitelists the app from battery optimisation, so the Server page shows no explain card |
| Model | `model [FILE]` | `adb push` to `/data/local/tmp`, then `run-as` copies it into the app's `files/` (debug builds only), and seeds `litertlm_prefs` `model_path` (3.0.0's key), which the Models tab migrates into the list once when the app opens, so the UI flow needs no file picker |
| Start | `start [CPU\|GPU\|NPU]` | debug builds only (the release service is not exported); `am start-foreground-service` with `MODEL_PATH` and `BACKEND` extras (and `SPECULATIVE_DECODING` from `SPEC`, if set); waits for `Model loaded successfully (<backend in use>)` in logcat; `Ping failed` lines are retries, not errors |
| Token | `token` | Taps Generate token in the Tokens tab (`btn_generate_first` with no token); with one it taps Replace token (`btn_replace_token`) and confirms the sheet that asks first (`btn_sheet_confirm`), reads the token with `run-as` (a release build has no `run-as`: it presses the eye, `btn_show_token`, and reads the token from the screen) into `~/.cache/edgeaicore-device/token` (mode 600). Never print it. The screen shows only the token's last four characters until the eye is pressed, so a step that reads the token from the screen presses the eye first; `ui` and UI dumps then hold the whole token, so never keep or print them while it shows. |
| Forward | `forward` | `adb forward tcp:18080 tcp:8080`; the API is then `http://127.0.0.1:18080` |
| Stop | `stop-service` | Sends `ACTION_STOP` (debug builds only) |

## Exercising behaviour

- **REST:** `api METHOD PATH [JSON]` sends the saved token and prints the body plus `[HTTP nnn]`. Check failure paths too (no token gives 401).
- **UI:** `ui` lists on-screen text, ids and bounds; `tap ID` taps by resource id (`nav_server`, `nav_models`, `nav_tokens`, `switch_enable_server`, `btn_test_inference`, ...).
  For a full UI flow: `model`, then `tap nav_models`, `tap row_main` (the model's row opens its settings), `tap rb_cpu`, `tap nav_server`, `tap switch_enable_server`, and poll `ui` until `tv_headline` shows `Ready` (the state is the headline; `tv_status_word` is only the app's name in the light's label; at 1024 dp and wider the header of Models and Tokens also shows the status in `tv_header_status_word`; on Server it shows the tab's name only).
  The test buttons are inside the Tests and logs box: `tap nav_server`, `tap fold_diagnostics` (the tab becomes a reading screen from its top), and scroll (`adb shell input swipe 540 1800 540 900 300`) before tapping one. **Try this size** is under the tests: tap `et_probe_context`, `adb shell input text 131072`, `input keyevent KEYCODE_ENTER`, tap `btn_probe_context`; the service logs `Context probe result: ...` and the app logs the line shown in `docs/larger-context.md`. The button only works from the app: an intent sent from adb carries no claim and is ignored.
- **Network bind:** `adb shell ss -ltn | grep :8080` shows `127.0.0.1:8080` by default and `*:8080` after `tap switch_allow_network` (the service rebinds without reloading the model: the status reads Starting, "Restarting to apply the network setting…", then Ready, and no new `Model loaded successfully` appears in `logs`). From the device, `adb shell nc -w 3 <eth0 address> 8080` is refused by default and connects with the setting on (`ip -4 addr show eth0` gives the address).
- **Token backup:** `adb shell run-as com.aanand.edgeaicore.debug head -c 40 files/auth_tokens_backup.json | od -c` starts with byte `001` and holds no token text; deleting `shared_prefs/edge_ai_core_tokens_v2.xml` only (after `am force-stop`) and starting the service restores the token from the encrypted file.
- **Look:** the rail frame by `adb shell wm size 1600x2560` and `wm density 320` (800 dp wide), the navigation panel frame by `wm size 2560x1600` and `wm density 240` (1707 dp; reset with `wm size reset`, `wm density reset`); night by `cmd uimode night yes`;
  solid surfaces on API 31+ by `adb shell am start -n com.aanand.edgeaicore.debug/com.aanand.edgeaicore.MainActivity --ez console_solid true` (debug builds); large text by
  `settings put system font_scale 2.0`; no motion by `settings put global animator_duration_scale 0`; keyboard focus by `input keyevent KEYCODE_TAB`.
- **A piece on its own (debug builds):** `adb shell am start -n com.aanand.edgeaicore/.debug.PiecesDemoActivity [--ez ask true] [--ez busy true] [--ez sheet true] [--es chosen <id>]` shows the confirm row and the drop-down (`Widget.Console.ConfirmRow`, `Widget.Console.Dropdown`) on one page, for captures beside the hand-off screens before a screen uses them: `ask` opens the row as the question, `busy` then presses its red verb, `sheet` opens the options' sheet. Not in release builds.
- **Evidence:** `logs` (app tags only), `screenshot FILE`, and the `api` output. Put them with the plan or ticket for the change, not in the repo.

## Backends and models

| Backend | Emulator | Phone |
|---------|----------|-------|
| CPU | works | works |
| GPU | no OpenCL: the service falls back to CPU (`Model loaded successfully (CPU, GPU unavailable)`, `/v1/models` backend CPU, 12 to 27 s) | works (Pixel 9 Pro XL, Gemma 4 E2B: engine ready in 12 to 49 s, no fallback, vision on GPU, audio on CPU) |
| NPU | fails unless the model is built for the device's NPU | Gemma 4 E2B (not NPU-built) fails with a handled "Failed to initialize"; the process survives and `crashed_during_init` stays false. No NPU-built model was available, so NPU success and NPU-only encoders are untested |
| Vision input | runs on the encoder backend the model lists (Auto follows the main backend; see the model table) | GPU vision answered (a red image gave "Red") |

Models: text-only and multimodal `.litertlm` models load (encoders only when the model has them, see `docs/pitfalls.md`). Known results with LiteRT-LM `0.19.1` (CPU, emulator):

| Model | Result |
|-------|--------|
| Gemma 3n E2B IT int4, image and audio | vision GPU (the model lists only GPU) and audio CPU: image answered "Red" and audio answered with a description of the tone (emulator, 2026-11-09), although the main backend on GPU fails at the first request |
| Gemma 3n E2B IT int4 (3.6 GB) | loads on CPU, chat and streaming work (retested on `0.19.1`, emulator, 2026-11-09) |
| `litert-community/Qwen3-0.6B` (text only, 614 MB) | loads on CPU, chat works; image and audio input give a 400 (emulator, 2026-11-09; failed with `TF_LITE_VISION_ENCODER not found` on `0.9.0-alpha02`) |
| `litert-community/gemma-4-E2B-it-litert-lm` (2.6 GB), image and audio | vision CPU and audio CPU: image (a generated red PNG) answered "Red", audio (a generated 440 Hz WAV) answered (emulator, 2026-11-09). Chat as below. |
| `litert-community/gemma-4-E2B-it-litert-lm` (2.6 GB) | loads on CPU, chat works (emulator `claude_edgeaicore_api34`, 2026-11-09; aborted natively with `0.9.0-alpha02`) |

A corrupt file (random bytes) or a truncated model is rejected before the engine is created: the log shows `ModelInspector: Model metadata could not be read`, the process survives, and a valid model loads afterwards (checked on the emulator, 2026-11-09). With no model running the service then stops ("The app can't run this file" stays shown) and `/v1/health` is refused.

A start with no model to load (no model extras and no saved model: a sticky restart after the saved model is cleared, or `am start-foreground-service` with no extras on a fresh install) posts the foreground notification and removes it at once: on the API 34 emulator (2026-12-12) screencaps every 0.15 s from the start never showed the app's icon in the status bar, and `dumpsys notification` listed none.

Speculative decoding (MTP, `SPEC=OFF|ON|ADAPTIVE scripts/device.sh start`; the app's setting is Adaptive by default): Gemma 4 E2B has a drafter, Gemma 3n does not
(the log says `Speculative decoding off (unsupported model)`). Decode speed on the emulator CPU (same prompt, temperature 0, 3 runs, 2026-11-09; rate = (completion tokens - 1) / (time of the last content chunk - the first), each run generated 891 tokens):

Off 22.9 tok/s (PSS 1.55 GB), On 33.0 tok/s (1.62 GB), Adaptive 32.2 tok/s (1.63 GB).

MTP decode speed on the phone was waived by the owner and is not measured.

`litert-community` Gemma 3 and 3n repositories on Hugging Face are gated (licence acceptance and login); Gemma 4 and Qwen are not.

Context probe (emulator `claude_edgeaicore_api34`, CPU, 2026-12-07, debug build; how to read it in `docs/larger-context.md`):

| Check | Result |
|-------|--------|
| Gemma 4 E2B, no size set | runs at 131072 (`/v1/models` `context_length` 131072, chat "pong", 2.34 GB PSS after the chat); Qwen3-0.6B unchanged at 4096 |
| Probe 32768, 65536, 131072, 1000000, 9999999 on Gemma 4 | loaded in 1.5 to 1.7 s, PSS about 0.9 to 1.0 GB at load; the previous engine came back, `/v1/health` ok, chat answered after each |
| Probe on Qwen3-0.6B at 2048 and 8192 | 2048 loaded; 8192 clamped to 4096 |
| Probe pressed while a streamed request runs | refused as busy; the stream finished with `[DONE]` |
| Stop sent 0.3 and 0.6 s into a probe | the restored engine was closed, no model stayed loaded, the service ended, a later start worked |
| Process killed (`run-as ... kill -9`) during the probe load | the sticky restart showed "The app was stopped while trying a context size" and did not reload; a manual start worked |
| Model switch sent 1 s into a probe | waited for the probe, then loaded and became READY |
| Probe intent from adb with no claim | ignored, with the server ready or off (when off the service ended itself, no notification stayed) |
| Stop followed at once by a start | the start is lost, with or without a probe (existing behaviour, not caused by the probe) |

The notification while serving and the icons (emulator `claude_edgeaicore_api34`, CPU, 2026-12-12, debug build):

| Check | Result |
|-------|--------|
| Server ready, shade pulled down (`cmd statusbar expand-notifications`) | the chip `ic_notification`, "Edge AI Core is serving", "Apps on this phone can use 2 models." (one model: "the model"); the chip in the status bar |
| Allow other devices turned on, then off, while ready | the same notification's line becomes "Apps on this phone and devices on your network can use 2 models." and back |
| Press from another app, the app on Backend; with no activity; after the activity was recreated from saved state on Tokens | opens on Server each time, one activity |
| A swipe in the shade on Android 14 | removes it (as before this change); the service stays in the foreground and the server keeps answering; a network toggle does not bring it back |
| Home screen icon, plain and with themed icons on (Pixel launcher `icon_themed`), day and night | the family's chip on the night tile; one-colour when themed |

The integrated build (emulator `claude_edgeaicore_api34`, CPU, 2026-12-12, debug build, every story together):

| Check | Result |
|-------|--------|
| Notification while the model loads (shade pulled down) | "Edge AI Core is starting", "The model is loading." |
| Notification while ready, Allow other devices off and on | "Edge AI Core is serving" with "Apps on this phone can use the model." and with "Apps on this phone and devices on your network can use the model." |
| Port 8080 taken (`nc -s 10.0.2.15 -l -p 8080` in `adb shell`) while Allow other devices is turned on, model kept | the headline reads Couldn’t start and the notification "Edge AI Core couldn’t start", "Couldn’t open port 8080. Open the app to try again."; Try again, with the port free, brings back "serving" |
| Stop from the Server tab | the notification goes with the service |
| Open Server, left alone, no touch | the sphere comes to rest 5.6 to 5.8 s after it wakes, as before the library engine (measured on the same emulator run: 5.75 5.77 5.74 s before, 5.74 5.64 5.72 s after) |
| Animator duration scale 0 | two screenshots 1.5 s apart are identical |
| Tests and logs open (night and day) | the page is a reading screen on the reading panel, the sphere behind glass; the context size box and the log box are opaque: no dot-coloured pixel inside either (measured on screenshots, 0 of 45,000 and 0 of 590,000 pixels); the open Server hero, the light and its label included, is centred |
| Install over `develop`'s debug build (`4cd2155`) with a token, the model, context size 8192, CPU, speculative decoding On, vision CPU and Allow other devices on | the token, backend and network preference files are byte-identical after the install, and the tabs show every choice |

Several models at once (emulator `claude_edgeaicore_api34`, 8 GB, CPU, 2026-12-12, debug build; there is no model screen yet, so models are added with the service's intents):

| Check | Result |
|-------|--------|
| Qwen3-0.6B (chat) started as before, then EmbeddingGemma 2 740M added with `--ez KEEP_OTHER_MODELS true` and `MODEL_PATH` | both load (`Embedding model loaded`); `/v1/models` and chat still serve Qwen; `edge_ai_core_models` holds both as kept loaded, the embedding entry with dimension 768 |
| `POST /v1/embeddings` (the OpenAI Python SDK) with text while a 400-token Qwen stream runs (the debug-only `DEBUG_EMBED` action was removed with this route), and with image and audio `input` items on EmbeddingGemma 2 with `VISION_BACKEND` and `AUDIO_BACKEND` CPU (a drawn cat, 2026-12-12) | 20 calls answered in 0.27 to 0.45 s while the stream generated (idle 0.16 to 0.24 s); the stream finished with 129 chunks. A text over 1024 tokens is the native INVALID_ARGUMENT "exceeds maximum supported signature length (1024)" and gets `400 Input too long`; `maxInputLength` 8192 killed the process (signal 9) on the 8 GB emulator; images and audio: one unit vector each; the cat image scores 0.648 with "a photo of a cat" and 0.501 with "a car engine"; 8 images or 40 s of 16 kHz audio fit one item, one more does not (`400 Input too long`); WebP and garbage bytes are `400 Input could not be decoded`; the limits and times are in `docs/standards/api-embeddings.md` |
| More chat models added until memory is short (3.8 GB free, about 1.67 GB expected) | `Refusing to load a model: room for <room> bytes, about <needed> needed` (AEAC-52 rule since 4.0.0: a refusal only when the model cannot fit in total RAM less a reserve); the loaded models stayed loaded and `/v1/health` stayed ok |
| A start with a different chat file and no `KEEP_OTHER_MODELS` (the Server tab's one-model list) | the first chat model is unloaded and no longer kept loaded, the new one loads, the embedding model stays loaded and still answers |
| `-a com.aanand.edgeaicore.UNLOAD_MODEL --es MODEL_ID <id>` | that engine closes, the others serve |
| `inference_service_prefs` with 3.0.0's `saved_model_path` keys, no registry, start with no extras | one `keepLoaded` chat entry with the saved backend, context size and speculative setting; the keys are removed; the model loads |
| `-a STOP`, then a start with no extras; then `-a com.aanand.edgeaicore.START_SERVER` | "Started with no model to load" after the stop; START_SERVER loads the kept models; the Server tab reads Ready |
| Qwen3-0.6B and EmbeddingGemma 2 740M both ready (CPU, 2026-12-12), `GET /v1/models`, `/v1/models/<id>`, unknown routes | the list holds the chat entry (`kind` chat, `input_modalities` text, `backend` CPU, context 4096) then the embedding entry (`kind` embedding, `dimensions` 768, `supported_dimensions` 768, 512, 256, 128; its file lists text, image and audio inputs); each retrieves alone; an unknown id is `404 model_not_found`; `GET /v1/nope`, `POST /v1/models` and `DELETE /v1/models/<id>` are `404 unknown_url`; `GET /v1/nope` with no token is `401`; chat and health still answer |

## Using a phone

Connect over USB, or pair with `adb pair` for wireless debugging, find the serial with `adb devices`, then run the same commands with `SERIAL=<serial>`
(skip `boot` and `down`). `model` uses `run-as`, so it needs the debug build, and `start` points at the copy in `files/`. On a release build (a test-only path; delete the file afterwards),
`adb push` the model to `/data/local/tmp`, `adb shell chmod 644` it, and load it from the app's Models and Server tabs: the release service is not exported, so the shell's `am start-foreground-service` is refused (a security error). `start` and `stop-service` work on debug builds only (the debug service is exported). The script's other commands target the release app with `PKG=com.aanand.edgeaicore`.

## Debug beside release

The debug build has its own package, `com.aanand.edgeaicore.debug` (`applicationIdSuffix`), the label "Edge AI Core (debug)" and the version name
suffix `-debug`, so it installs beside the release app and shares nothing with it: its own tokens, models and settings. Use the debug package in
`run-as com.aanand.edgeaicore.debug` and `pm grant`, and name a component by its full class: `adb shell am start -n com.aanand.edgeaicore.debug/com.aanand.edgeaicore.MainActivity` (the short form `/.MainActivity` would resolve against the debug package and fail). The class names and the
action names (`com.aanand.edgeaicore.STATUS_UPDATE` and the rest, which are strings, not the package) are the same in both builds. Both apps serve on
port 8080, so only one server runs at a time: the one started second shows "port 8080 in use" (Couldn't start, as in the port-taken scenario above) until
the first is stopped. A debug install from before this change (package `com.aanand.edgeaicore`, debug key) is a different app from the new debug build:
uninstall it once; it cannot be updated by the release app either (different signing keys).

## Installable APKs

Debug: `./gradlew assembleDebug` gives `app/build/outputs/apk/debug/app-debug.apk` (debug key, so it does not install over the release app).
Release: `./gradlew assembleRelease`, signed once the machine is set up (`docs/release.md`), gives `app/release/` or `app/build/outputs/apk/release/` and installs over the release app if signed with the release key.

Install with `adb install -r <apk>` (USB or wireless debugging), or copy the APK to the phone and open it.

## Verified behaviour

Checked on 2026-11-10 on the engine upgrade branches (the stacked PRs from the integration branch up to this one): the emulator (`claude_edgeaicore_api34`, Gemma 4 E2B and Gemma 3n on CPU) and a Pixel 9 Pro XL (Tensor G4, debug build, Gemma 4 E2B). Process kills use `run-as <package> kill -9`, which triggers the sticky restart.

| Check | Emulator | Phone |
|-------|----------|-------|
| Context size, MTP and encoder settings survive a process kill | restored (MTP off, vision CPU, context passed) | restored (`maxNumTokens=2048`, MTP off, vision CPU) |
| Sticky restart after a rejected model while a model runs | previous model restored, flag false, health ok | same |
| Cached tokens on a reused conversation | `cached_tokens` 320 then 339 (usage run) | 17 on turn 2 (GPU) |
| Non-streaming client disconnect | generation stopped in 46 to 88 ms, load 0 | stopped in 81 ms, load 0 |
| Client drops during a long prefill (5 times) | no cancel logged, load 0, next request 200 (measured before the stream watched its connection: the drop was then noticed only at the first token write) | same; the cancel wait expiry (2 s) was never reached |
| Memory, 2 cached conversations, MTP adaptive | 1.8 GB PSS (CPU) | 3.67 GB PSS (2.6 GB graphics), GPU |
| Gemma 3n image request with vision on GPU, main CPU | answered; the log shows only the XNNPACK (CPU) delegate and no OpenCL error | not run |

Context display (emulator `claude_edgeaicore_api34`, CPU, 2026-12-07, debug build; `/v1/models` read with `scripts/device.sh api`; the context box is seeded in `litertlm_prefs` and the server started with the Run server switch). The Gemma 4 E2B file (`gemma-4-E2B-it.litertlm`, 2.6 GB) reports `maxContext=4096 dynamic=true` from `ModelInfo` (logged by `ModelInspector`):

| Model | Size set | Server tab / result | `/v1/models` `context_length` | PSS | Engine init |
|-------|----------|---------------------|-------------------------------|-----|-------------|
| Qwen3-0.6B (4096, fixed) | empty | "The model’s own" | 4096 (the declared maximum, as AEAC-31 records it) | | |
| Qwen3-0.6B | 2048 | "Context in tokens: 2048" | 2048 | | |
| Qwen3-0.6B | 50000 | clamped to 4096, log "above the model's maximum 4096, using 4096"; the model page note names the model and 4096 | 4096 | | |
| Gemma 4 E2B (4096, dynamic) | empty | "The model’s own" (measured before AEAC-34; now it runs at 131072 and the model page shows it) | 4096 (now 131072) | 1.53 GB | 1.2 s |
| Gemma 4 E2B | 32768, 65536, 131072 | loads, chat works ("pong" at 32768); no clamp | the size set | 2.33 GB | 1.9 to 2.0 s |
| Gemma 4 E2B | 50000 | kept; the model page note says its context can go above 4096 | 50000 | | |

A 13,909-token prompt (about 3,000 numbers) to Gemma 4 E2B: with the size empty the request failed (`500 inference_failed`, 1 s; measured when an empty size meant the engine's 4096 default), with 32768 it was answered (416 s of prefill on the emulator CPU). Since AEAC-34 an empty size on a dynamic model runs at 131072 (`ContextLimit.DYNAMIC_DEFAULT`), a fixed model keeps its own default, and an explicit size wins.

Owner check, still open: on a phone, the memory and speed of a dynamic model at a large size.

The Server tab with several models (AEAC-64; emulator, CPU, 2026-12-12, Qwen3-0.6B and EmbeddingGemma 2 740M kept loaded) was checked in these states: no models (Off, **Add model**); both added and off ("Loads when the server starts"); starting; Ready with "1 model ready, 1 loading" then "2 models ready"; restarting for the network setting; memory short (root `mount -t tmpfs` on `/mnt/hog`, filled with `dd` to leave about 4.0 GB `MemAvailable`: Ready, "1 of 2 models ready", amber notice; about 2.7 GB: Couldn’t start, "No model could load"); port 8080 taken by a busy loop of `toybox nc -l -s 0.0.0.0 -p 8080` while Allow other devices is turned on (Couldn’t start, rows still Ready).

Tests and logs with a model to test (AEAC-65; emulator, CPU, 2026-12-12, debug build; Qwen3-0.6B, EmbeddingGemma 2 740M and Gemma 4 E2B added with the service's intents): the drop-down lists the models, chat first, each with its state and the chosen one ticked, and the choice survives a process kill. Qwen (text only): Test vision and Test audio are off with "This model takes text only."; Test chat names `Qwen3-0.6B`. EmbeddingGemma: Embed text (768 numbers, length 1.000, 0.7 to 1.0 s), Embed image (7 to 14 s on the loaded CPU), "Text and image alike: 0.67", Embed audio after the microphone card (3 s of silence, 16 s), List models and the health and load lines; no Try this size. A model that is not loaded: "Load this model on the Models tab to test it."; server off: "Start the server to run these." Test audio on Gemma 4 E2B sends `input_audio` and is answered, once the server stopped closing a stream that had written nothing for 10 s (Netty's response write timeout, now 660 s) and the app waits up to 10 minutes for the first token.

The Courier link (AEAC-71; debug builds only): `CourierDebugActivity` takes no extras. Put a `courier-source:1:` bundle in the app's files as `courier-bundle.txt` (`adb shell run-as com.aanand.edgeaicore.debug`), start `com.aanand.edgeaicore.debug/com.aanand.edgeaicore.debug.CourierDebugActivity` and then the server; a `courier-off` file switches it off. The bundle's gateway is always `https` (spec/pairing.md section 6); for a plain relay on the host a debug build also reads `courier-gateway-override.txt` (one line, `ws://localhost:PORT`, reached with `adb reverse tcp:PORT tcp:PORT`; the library allows `ws://` only for localhost, never `10.0.2.2`). Release builds cannot set it (`CourierManifestTest`). The emulator harness is in Courier's `docs/e2e.md`. To look at the Courier page in each state without a gateway (AEAC-72), write one word to `files/courier-state.txt` and start the same activity: `off`, `connecting`, `connected`, `waiting`, `waitserver`, `removed`, `refused` or `unreadable` (it sets the setting and the status the page reads, and asks the service for nothing). A code written to `files/courier-scan.txt` is handled as if the scanner had read it (the next time the app comes to the front, debug builds only), which exercises the refusals, the fingerprint and the replace question when the emulator cannot scan. Against `wrangler dev` on the host the bundle's gateway is `10.0.2.2`.

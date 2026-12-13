# Security standards

## Threat model

The app serves an LLM over HTTP to other apps. The API token is the only access control, and the server is reachable
beyond the device only when the person turns on "Allow other devices" (default off; the server then binds all interfaces). Treat every request as untrusted.

## Tokens

- `TokenManager` holds a single active token. `generateToken` clears all others; keep that rule.
- Tokens are UUIDs stored in SharedPreferences `edge_ai_core_tokens_v2` (private mode) and `filesDir/auth_tokens_backup.json`.
  The automatic backup file is AES-256-GCM encrypted with an Android Keystore key (`TokenBackupStore`, `KeystoreBackupCipher`); when the Keystore cannot encrypt, the backup is skipped, never written in plaintext. A plaintext file from an older version is sealed on the first start (`TokenBackupStore.migrate`); when sealing fails, the old file is removed rather than left readable. On another phone (for example after an Android backup restore) the file cannot be decrypted; the token then comes back only from the restored prefs, otherwise the person generates a new one.
  The user's Back up / Restore export is plain JSON that holds the token; the UI must keep saying it is a secret.
- Never log a token or any part of it (existing `take(8)` logs are a known trap). Never show a token in a notification or broadcast.
- Every route checks `isValidToken(extractToken(...))` (wired to `TokenManager.isValidToken`) before doing work. New routes do the same; there are no unauthenticated routes.
  Compare tokens only through `TokenManager`.

## Network

- New server code must not widen exposure. A change to the bind address or port updates `docs/standards/api.md` and the README.
- The server binds `127.0.0.1` unless `NetworkSetting` ("Allow other devices", default off) is on. The setting is read from the app's own prefs file, never from an intent: `InferenceService` is exported in debug builds, so an extra would let the shell or any app widen the bind.
- `usesCleartextTraffic="true"` exists for the local HTTP server; do not add other cleartext endpoints.
- The app makes no outbound calls, with one exception: the Courier link. It is a single outbound WebSocket to the owner's own Courier gateway (`courier.architanand.dev`), sealed end to end. It is opt-in, off by default, and switched on only in the app, never by an intent. It carries only sealed requests that the owner's own paired apps sent, and their sealed answers. The owner allowed it on 2026-12-13. Q: "Edge AI Core has a 'no outbound connections' rule. Courier needs one exception: a single sealed connection from the phone to your own gateway, off until you switch it on in the app. Do you allow it?" A: "Yep". Any other outbound call needs the owner's agreement (`AGENTS.md` rule 6).

## Input and output

- Validate request bodies before use: required fields, sensible numeric ranges for `temperature`, `top_p`, `top_k`, and a bounded `messages` list.
  Return `400` with a fixed short message for bad input.
- Image and audio content in messages is base64 from the client; decode defensively and cap sizes.
- Error bodies use `ErrorResponse` with a short message. Do not return exception messages or stack traces.
- Do not log prompts, message content or model output, even at debug level.

## Files and storage

- Store app data only under `filesDir` or SharedPreferences in `MODE_PRIVATE`. No world-readable files.
- Names from a content picker (`ModelsPolicy.cleanFileName`) are untrusted: strip path separators and `..` before building a `File(filesDir, name)`.
- Model files are copied into `filesDir`; never load a model from a path supplied over HTTP.

## Android components

- Export a component only when another app must reach it, and protect it with a permission when possible.
  `InferenceService` is exported in debug builds only (a manifest placeholder, so `scripts/device.sh` can start it from the adb shell) and is not exported in release; do not add more exported components.
- The Courier setting, like `NetworkSetting`, is read from the app's own prefs only, never from an intent extra.
- Pairing scans the QR code with Google's code scanner, a system screen: the app asks for no camera permission. The scanned text is parsed and dropped (never a field, a log line or saved instance state); the keys go only to the Keystore-sealed store; the page shows the source id, the hostname and the fingerprint, never a key or the token.
- Request only the runtime permissions a feature needs, at its point of use (`docs/standards/android.md`). New permissions need a stated reason in the PR.
- Broadcasts stay inside the app: `broadcastStatus` sets `setPackage(packageName)`; keep that for any new broadcast.

## Secrets and build

- Keystores (`*.jks`, `*.keystore`) and `local.properties` are gitignored. Never commit signing keys or passwords.
- Dependencies are pinned (`dependencies.md`).

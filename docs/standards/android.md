# Android standards

## Components

| Component | Rules |
|-----------|-------|
| `MainActivity` and its tabs | UI only. `ServerTab` starts and stops `InferenceService` through intents; `ModelsTab` copies a picked file into `filesDir` and adds it to `ModelRegistry` (it never starts, loads or removes a model); `ModelPage` is one model's page (its settings are written to that model's registry entry; Keep loaded and Remove model reach the service only by `ACTION_START_SERVER` and `ACTION_UNLOAD_MODEL`, then remove the entry and delete the copy themselves); `TestsAndLogs` talks to the server over HTTP, the chat tests and the embedding tests naming the model chosen in its drop-down (the health, load and list requests name none) (`TestsPolicy` decides which tests that model has and which are off; `TestRequests` builds the bodies). No inference or token logic beyond calling `TokenManager`. |
| `InferenceService` | Foreground service of type `dataSync` (manifest and `startForeground`). Owns the engine, server, tokens and conversations. Returns `START_STICKY`, except the stop and a start with no model to load, a crash loop or a killed probe, which return `START_NOT_STICKY` and stop before anything listens; when a failed start stops the service is in `docs/architecture.md` (Ownership and lifecycle) (`onStartCommand` is the source of truth). |

- Extras and actions are the constants in `InferenceService.companion` (`EXTRA_MODEL_PATH`, `EXTRA_BACKEND`, `ACTION_STOP`, `ACTION_SET_NETWORK`, `ACTION_STATUS_UPDATE`, `EXTRA_STATUS`, `ACTION_PROBE_CONTEXT`, `ACTION_PROBE_UPDATE`). Add new ones there. The activity's own action, `ACTION_SHOW_SERVER` (the notification's press), is in `MainActivity.companion`.
- The service reports status to `ServerStatusStore`, the one owner of the server status (`sendStatusBroadcast`), and then tells the activity by an app-private broadcast (`broadcastStatus` with `setPackage`); the activity reads the reason (and from it the kind) and the detail from the store, never from the broadcast text, and decides on the reason, never on the words. `MainActivity` registers its receiver `RECEIVER_NOT_EXPORTED` in `onResume` and unregisters it in `onPause`; follow that pairing.

## Lifecycle

- The service must survive sticky restarts: anything needed to resume goes in `inference_service_prefs` before the work starts. A sticky restart with no model kept loaded has nothing to resume: it publishes Off (no model) and stops.
- Keep the crash-loop guard: set `crashed_during_init` before loading a native model, clear it after success or a handled failure.
- Release native resources (`AiEngineManager.close`, `ConversationManager.shutdown`, `OpenAIServer.stop`) in `onDestroy`.
- Start the service with `startForegroundService` on API 26+ and call `startForeground` promptly in `onStartCommand`.

## Permissions

- Declared in `AndroidManifest.xml`. Runtime ones are asked at the point of use, each after an explain card with "Not now" as an equal choice:
  notifications (API 33+) and the battery exemption once the server is ready (`ExplainCardPolicy`), the microphone from the audio test.
  A refused microphone leaves a notice with **Open settings** (the app's settings page) in the card's place until it is allowed (`ExplainCardPolicy.mic`, read on every render, so on resume).
  Files come through document pickers, so the media and storage permissions are not requested.
- Add a permission only for a feature that needs it, request it at the point of use, and handle denial without crashing.
- Battery optimisation exemption is requested so the service stays alive; do not add other special-access requests without the owner.

## UI

- View-based UI with Material Components and `ConstraintLayout`, laid out in `app/src/main/res/layout/`. Do not mix in Jetpack Compose without the owner's agreement.
- The UI follows the Console at Rest design system (the `console-at-rest` repo: rule book, `tokens.json`, reference page). Shared values come
  from its `views` library (`@color/console_*`, `@dimen/console_space_*`, `console_radius_*`, `console_text_*`, `@integer/console_time_*`;
  built from the design checkout, `docs/standards/dependencies.md`). Never define a library name again in the app. The frames, breakpoints, type weights, tracking and line heights, glass and sphere numbers all come from the library
  (`@dimen/console_measure`, `console_rail`, `console_side_panel`, `@integer/console_breakpoint_*`, `console_text_*_weight`, `_tracking`, `_line_height`, `console_glass_*`); the opaque control fills come from `solid.xml` or the library's `console_solid_*` colours; a piece's own numbers live in `pieces.xml` with the reference selector they
  come from. `ConsoleTokensTest` checks every value with a `tokens.json` key against `ConsoleTokens`, and a piece number with none against the source it names. Kotlin reads library values through `dev.architanand.console.views.R`
  (imported as `ConsoleR`; R classes are not transitive). The sphere's numbers come from the design libraries in Kotlin (the `sphere`
  library's classes, such as `SphereRules`, `SphereValues`, `SphereLayout`, `SphereStrength`, `SphereYield`, `SphereRest`, and
  `ConsoleTokens.Sphere` for the open-until-scroll threshold), never from app resources. No raw colour, size, corner, shadow or duration anywhere else; the one exception is `@android:color/white` as the fill of a drawable that only gives a shape to a tint (`thumbTint`, `trackTint`, a compound drawable tint, a vector's `android:tint`, or the stroke or fill of an icon vector that is only ever tinted), which shows none of its own colour, and `@android:color/transparent` where a piece has no fill or edge in that state (a clear button, an Outline button's edge when switched off).
- The one exception to "no raw colour": the launcher, round, themed and notification icon files are the design checkout's `icons/edge/res/`,
  copied unedited (they are generated there, raw colours included); change them there and copy again. The notification while serving uses
  `ic_notification`; its line and what its press opens are decided in `ServingNotification`.
- Fonts come from the text appearances (`type.xml`), never from the theme: a theme `fontFamily` is read after a view's `textAppearance` and wins over it (`ThemeFontTest`; the instrumented `TypefaceTest` reads the resolved typefaces on a device). Plain text takes its body face from `Widget.Console.TextView`, the theme's default text style, which names an appearance and no font.
- A switched-off control is the solid off look, the well with muted words (an Outline button has no edge when off), set in the first item of its `res/color` selector; nothing is dimmed with alpha (rule book 7.1, 3.3 rule 7; `OffLookTest`). A busy button keeps its resting look (`ConsoleUi.setBusy`, called after `isEnabled`).
- An icon button is `Widget.Console.IconButton` (48 square; pressed in, checkable, the soft tint). A secret (the API token) shows in a secret box: the `text_box` piece with the text hidden but its last four characters (`SecretMask`) and an eye icon button at its end, whose icon and spoken name flip between the eye and "Show token" while hidden and the eye with a line through it and "Hide token" while shown (`EyeLook`); it starts hidden and is not saved (`android:saveEnabled="false"`).
- Two app pieces beside the `Widget.Console.*` styles, built for the model screens (the library stays values only): `Widget.Console.ConfirmRow` (`ConfirmRowView`, `view_confirm_row.xml`; rule book 7.8, "Asking first, in place": the row turns into its question, a red `Widget.Console.Button.Danger` verb and an Outline Keep of equal width; focus lands on Keep, Back keeps, and while the action runs Keep is off and the red verb is busy through `ConsoleUi.setBusy` and keeps its own red look (7.1, a busy button keeps its own look); rows of one list share a `ConfirmRowGroup`, so only one asks) and `Widget.Console.Dropdown` (`DropdownView`, `sheet_pick.xml`, `row_pick_option.xml`; 7.2 and Part 6: a 48 tall box that opens a bottom sheet titled with the field's label, each option two lines with a status light and word and a tick on the chosen one). Their states and words are decided in `ConfirmRowPolicy` and `DropdownPolicy`; they speak their question, or each option's title, detail and state, to TalkBack. Debug builds have `PiecesDemoActivity` to show them on their own (`docs/testing-on-device.md`).
- Pieces shown from code go through `ConsoleUi`: a notice only through `showNotice` / `hideNotice` with its `NoticeKind`, a brief message through `brief` with its `BriefKind`, the confirming sheet through `confirm`, an explain card through `bindExplainCard`.
- Three width frames share three page layouts: `layout/` (bottom bar), `layout-w600dp/` (rail, 70 wide), `layout-w1024dp/` (navigation panel, 252 wide). The rail and the panel have a head with the app’s mark (`drawable/ic_mark.xml`, written from `icons/edge/mark-small.svg` in `console_led`, never a picture file); all three frames use one menu and the icons the hand-off draws (a bolt, layers, a key: `drawable/ic_nav_*.xml`; the Models list's kind icons are `ic_kind_chat` and `ic_kind_embedding`, Add model's `ic_plus`, all outlines of the hand-off kit's `P` paths). What changes with the tab on those frames is decided in `FramePolicy` and applied by `MainActivity.applyFrame` (see their KDoc). The rail's tabs are 48 by 48 tiles (`rail_tile`, 52 apart with Material's own 2 dp margin) and the panel's rows 48 tall (`ThemeOverlay.Console.NavPanel` sets the row minimum from `piece_touch`). The open Server tab is one centred column of at most 32rem (`server_measure`); every reading screen (Tokens, Models, a model's page, Server with Tests and logs open, where `FramePolicy.serverColumnMeasure` picks the width) is one column of at most 640 dp (`settings_measure`); `FrameResourcesTest` checks the frame resources.
- Control state is decided by `ControlsPolicy` and applied only from `MainActivity.render()`, which computes it once and hands each tab class (`ServerTab`, `TestsAndLogs`, `ModelsTab`, `ModelPage`, `TokensTab`) its part; the server status is read from `ServerStatusStore`.
- Tabs are pages whose `visibility` is toggled in `MainActivity`; each has its own class binding its views (the Tests and logs fold body is its own layout, `fold_diagnostics_body.xml`); follow that pattern for a new page.
- All user-visible text is in `res/values/strings*.xml` (use `getString`): `strings.xml` for shared and frame text, `strings_service.xml` for the service, and one file per tab (`strings_server.xml`, `strings_tests.xml`, `strings_models.xml`, `strings_backend.xml`, `strings_tokens.xml`). No hardcoded UI strings in Kotlin or layouts.
- Night mode uses `values-night/`. Theme attributes that need a higher API than `minSdk` 26 go in a `values-v<API>/` folder (lint `NewApi`); system bar icon colours are set in code.
- Work started from the UI that touches files or the network runs off the main thread and reports back on `Dispatchers.Main`.

## SDK levels and build

- `minSdk` 26, `targetSdk` 34, `compileSdk` 36 (the Console at Rest `views` library requires 36 to compile against; raising it changes no
  runtime behaviour). Guard newer APIs with `Build.VERSION.SDK_INT` checks.
- Native libraries: `jniLibs.useLegacyPackaging = true` and `android:extractNativeLibs="true"` are needed by LiteRT-LM. Keep the
  optional `uses-native-library` entries (`libOpenCL.so`, `libvndksupport.so`) for GPU support.
- Raising `targetSdk` changes foreground-service and permission rules; treat it as its own change with device testing.

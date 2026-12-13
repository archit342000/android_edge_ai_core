# Testing standards

## Rules

1. **Test mapping:** every new or changed source class has a test class with the same package in `app/src/test/java/com/aanand/edgeaicore/`
   (`ServerBindPolicy.kt` has `ServerBindPolicyTest.kt`). Current test classes: `ModelPagePolicyTest`, `ModelSettingsPerModelTest`, `OpenAIModelsTest`, `EmbeddingRequestValidatorTest`, `EmbeddingEncodingTest`, `EmbeddingModelEngineTest`, `EmbeddingRoutesTest`, `AiEngineManagerTest`, `OpenAIServerTest`, `CancellableGenerationTest`, `EngineLimitExceptionsTest`, `StopSequenceMatcherTest`, `NettyDisconnectTest`, `ServerStatusStoreTest`, `ControlsPolicyTest`, `ExplainCardPolicyTest`, `ContextSizeInputTest`, `ContextFitTest`, `ContextLimitTest`, `ContextReadingTest`, `LoadedModelTest`, `ContextPanelTest`, `ProbeOutcomeTest`, `ContextProbeResultTest`, `ContextProbeStoreTest`, `ContextProbeRunnerTest`, `AiEngineManagerProbeTest`, `SphereEngineUseTest`, `SphereBareBoxesTest`, `LoopFramesTest`, `SegmentFitTest`, `GenerationTrackerTest`, `ServerStatusTest`, `OpenAIServerBindTest`, `ServerBindPolicyTest`, `ServiceStatePolicyTest`, `ServerLinesTest`, `NetworkAddressTest`, `ModelCopyFiguresTest`, `ThemeFontTest`, `FramePolicyTest`, `FrameResourcesTest`, `TokenBackupStoreTest`, `PieceKindsTest`, `ServingNotificationTest`, `HealthReadingTest`, `LoadReadingTest`, `ModelsPolicyTest`, `ModelsWordsTest`, `ModelsResourcesTest` (the Models tab: its grouping, second lines, refusals, file-name cleaning, words, icons and pages), `TestsPolicyTest` (the model to test, which tests show and which are off with which reason), `TestRequestsTest` and `TestRequestFailedTest` (the bodies, the model named in each, `input_audio`), `EmbeddingReadingTest` and `ModelListReadingTest` (the embedding and List models log lines), `TestsWordsTest` (the Tests and logs and microphone words read from the string resources against the hand-off's, numbers with a comma), `SecretMaskTest` (the secret box's hidden text), `EyeLookTest` (the eye's shown and hidden states and drawables), `OffLookTest` (no control dimmed with alpha: colour selectors, styles, layouts, Kotlin; the text box and the log box are opaque), `DottedDrawingTest` (`drawing_nothing_yet.xml` against the compose library's drawing data), `ConfirmRowPolicyTest` (the confirm row's states and one row asking at a time), `DropdownPolicyTest` (the drop-down's chosen option, state words and spoken words), `PiecesResourcesTest` (the two pieces' resources use no alpha, raw colour or raw size), `CourierPolicyTest`, `CourierLinkTest` (the start and stop rules, final states, stale reports, on fakes), `CourierStatusTest`, `CourierStatusReactionsTest` (the real reactions with a real link: a hold starts no loop of re-checks or broadcasts), `CourierModelsTest`, `CourierRosterStoreTest`, `LoopbackForwarderTest` (the forwarder against the real server on an ephemeral port: streamed chat, embeddings, models, the token per request, only the three routes, a cancel frees the slot), `CourierSettingSourceTest` (the setting is off by default, never read from or written through an intent, nothing secret is logged), `CourierManifestTest` (the debug hook is debug-only, no camera permission), `CourierPagePolicyTest` (every state of the Courier page, every reason the switch is off, every line, the times), `CourierPairingTest` (a scanned code: refused, saved, another setup, a re-enrolment; the fingerprint lines), `CourierKeeperTest` (save, replace and forget the keys with the setting, the hold and the service, on fakes), `CourierWordsTest` (the page's words against the hand-off), `CourierPageSourceTest` (the scanned text is never kept, keys work is off the main thread, the service is asked with no extra, the only scanner is Google's), plus `CoroutinesPinTest` (a build guard, `docs/pitfalls.md` 26) and `ConsoleTokensTest` (the design values: the `views` library's resources and the app's `type.xml` / `pieces.xml` against `ConsoleTokens`, or a piece number with no `tokens.json` key against the source it names, no library value defined again, text contrast, curves). The other classes are a known gap, filled as they are touched.
   Agreed exception: Android framework classes (`InferenceService`, `MainActivity`) and the tab classes split out of `MainActivity` (`ServerTab`, `ModelsTab`, `ModelPage`, `TestsAndLogs`, `TokensTab`), classes that need a Context or the Android Keystore (`TokenManager`, `KeystoreBackupCipher`, `CourierSetting`, `CourierAndroid.kt` (the Keystore, files and network callback; the decisions sit in the tested `CourierPolicy` and `CourierLink`), `NetworkSetting`; the token-file and bind decisions sit in the tested `TokenBackupStore` and `ServerBindPolicy`; the restore-to-prefs step and the Keystore layout are covered only by the device checks in `docs/testing-on-device.md`), `LlmEngine.kt` (logic-free interfaces plus the thin LiteRT-LM adapters), `BackupCipher.kt` and `TabHost.kt` (logic-free interfaces) and the classes that only draw or show UI (`DotSphereView`, `SphereFrostView`, `TickRuleDrawable`, `ConsoleUi`, `ConfirmRowView`, `DropdownView`, `ReadingColumn`, `CourierPage` and `CourierPairer` (their decisions sit in `CourierPagePolicy`, `CourierPairing` and `CourierKeeper`): a layout listener whose decision is `FramePolicy.columnInset`) have no test class; they are covered by plain-Kotlin helpers and device checks.
2. **Coverage:** test each public function you add or change, including failure paths.
3. **Keep tests current:** if a change breaks a test because the intended behaviour changed, update the test.
4. **No regressions:** a change must not break unrelated tests. A bug fix adds a test that fails without the fix.
5. **Report results:** summarise what you ran and the outcome when you finish a task.

## Kinds of test

| Kind | Location | Runs on | Use for |
|------|----------|---------|---------|
| Local unit (JUnit 4) | `app/src/test/...` | JVM | DTO serialisation, token rules, TTL logic, request parsing, anything without Android framework calls |
| Instrumented (AndroidX Test, Espresso) | `app/src/androidTest/...` | device or emulator | `SharedPreferences`, files, the service, the UI |
| Device check | `scripts/device.sh` on the test emulator or a phone (`docs/testing-on-device.md`) | emulator or device | real model load, REST and UI behaviour; GPU, NPU and vision only on a phone |

Local unit tests cannot call real `android.*` APIs. Keep logic in plain Kotlin where possible so it can be unit-tested, and fake the boundary
(LiteRT-LM `Engine`, `Context`, HTTP) instead of loading a model.
The engine seam is `LlmEngine` (`AiEngineManager` takes an `engineFactory`; tests pass a fake, see `FakeLlmEngine.kt`). The server seam is `OpenAIServer(aiEngineManager, onClientGone, isValidToken)` (`onClientGone` lets a test simulate a client disconnect; the default watches the Netty connection) with `internal fun Application.module()`; route tests use Ktor `testApplication`. Unit tests run with `unitTests.isReturnDefaultValues = true`: `android.util.Log` calls are no-ops and `android.util.Base64.decode` returns null, so do not unit-test code that depends on them (image and audio parts); use a device check.
No test may need a model file, the network or a fixed port. `OpenAIServerBindTest` binds the real listener, but only on an ephemeral port (port 0, one the test has just released, or one it holds itself), never a fixed one, and makes no connection except to the loopback listener.

## Commands

| Check | Command | Before every PR |
|-------|---------|-----------------|
| Unit tests | `./gradlew testDebugUnitTest` | yes |
| Lint | `./gradlew lintDebug` (new issues only; existing ones are in `app/lint-baseline.xml`) | yes |
| Docs guardrails | `scripts/check_docs.sh` | yes |
| Instrumented tests | `./gradlew connectedDebugAndroidTest` (needs a connected device or emulator) | no |
| Device check | `scripts/device.sh up`, then `api`, `ui`, `logs` (`docs/testing-on-device.md`) | when behaviour changes |

Reports: `app/build/reports/tests/testDebugUnitTest/` and `app/build/reports/lint-results-debug.html`.
There is no CI: run the three "yes" checks locally and paste the results into the PR's Testing section.

## What a good test does

- Asserts behaviour and outputs, not implementation details.
- Is deterministic: no sleeps for timing, no dependence on test order or wall-clock time (inject time for TTL tests).
- Uses temporary directories for file I/O and never touches a real device's app data.

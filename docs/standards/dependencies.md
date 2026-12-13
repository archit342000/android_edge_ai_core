# Dependencies

## Where they are declared

- Plugins and their versions: root `build.gradle.kts` (AGP `com.android.application`, Kotlin `org.jetbrains.kotlin.android`).
- Libraries: `dependencies { }` in `app/build.gradle.kts`, as exact string coordinates. There is no version catalog.
- Gradle itself: `gradle/wrapper/gradle-wrapper.properties`. Always build with `./gradlew`, never a system Gradle.
- Repositories: `settings.gradle.kts` (`google()`, `mavenCentral()`, JitPack). `RepositoriesMode.FAIL_ON_PROJECT_REPOS` forbids module-level repositories.
- Courier libraries (`dev.architanand.courier:courier`, `:courier-android` 0.1.0): built from the Courier checkout (below), not downloaded.
- Console at Rest libraries (`dev.architanand.console:views`, `:sphere`, `:tokens`): built from the design checkout (below), not downloaded.

## The design checkout

- The Console at Rest libraries are not published anywhere. `settings.gradle.kts` includes the `android` build of a checkout of the
  `console-at-rest` repo (`includeBuild`), and Gradle swaps it in for the `dev.architanand.console:*:1.7.3` coordinates.
- Two Gradle properties in `gradle.properties` say where and which: `consoleAtRest.dir` (default `../console-at-rest`, relative to the
  project directory, so a checkout next to this one) and `consoleAtRest.commit` (the design commit the build requires, `fd470f6`).
- Before including it, the build checks that `<consoleAtRest.dir>/android/settings.gradle.kts` exists and that the checkout's `HEAD`
  contains the commit (`git merge-base --is-ancestor`). Either failure stops the build with a message naming both properties.
  The check is on history only: the build compiles whatever the checkout holds, so keep it clean and at or after the commit.
- A git worktree that is not next to a checkout reaches it with a `console-at-rest` symlink beside the worktree, or with
  `-PconsoleAtRest.dir=<absolute path>` on the command line.
- To take a newer design release: update the checkout, change `consoleAtRest.commit` and the `1.7.3` versions in `app/build.gradle.kts`,
  then run `./gradlew testDebugUnitTest lintDebug` (`ConsoleTokensTest` compares the values that have a `tokens.json` key with `ConsoleTokens`).

## The Courier checkout

- The Courier Kotlin libraries are not published. `settings.gradle.kts` includes the `kotlin` build of a checkout of the `courier` repo (`includeBuild`), and Gradle swaps it in for
  `dev.architanand.courier:courier:0.1.0` and `:courier-android:0.1.0`. `gradle.properties` holds `courier.dir` (default `../courier`) and `courier.commit` (`912c98b`, the develop merge of COUR-29).
- The same up-front check as the design checkout: `<courier.dir>/kotlin/settings.gradle.kts` must exist and `HEAD` must contain the commit, or the build stops with a message naming both properties.
  A worktree passes `-Pcourier.dir=<absolute path>` (a checkout of Courier's `develop` at or after the commit; keep it clean, the build compiles what it holds).
- New transitive libraries, pinned by Courier and listed here with the reason: **OkHttp 5.4.0** (the loopback forwarder and the gateway socket), **okio 3.18.2** (OkHttp), **tink-android 1.24.0** (the envelope's HPKE and signatures; the Android build of Tink, as the library requires), kotlinx-coroutines stays at the pin below.
- To take a newer Courier: update the checkout, change `courier.commit`, run `./gradlew testDebugUnitTest lintDebug`.

## The QR scanner

- `com.google.android.gms:play-services-code-scanner:16.1.0` (QR format only) scans the code `courier-admin source pair-phone` shows (AEAC-72). It is Google's own scanner screen: the app asks for **no camera permission** and never sees the camera.
  The cost is a dependency on **Google Play services**: a phone without it, or with it off, cannot pair, and the Courier page says so ("Couldn't open the scanner. It needs Google Play services...").
  There is no other scanner and no fall-back (the design session's ruling, 2026-12-13). Nothing else in the app uses Play services.
- It brings, pinned by it and listed with the reason: **play-services-base 18.1.0**, **play-services-basement 18.1.0** and **play-services-tasks 18.0.2** (the Play services client and its `Task`), **com.google.mlkit:common 18.9.0**, **vision-common 17.0.0** and **barcode-scanning-common 17.0.0** (the scanner's client side; the scanning itself runs in Play services, not in the app), and **datatransport transport-api 2.2.1 / transport-backend-cct 2.3.3 / transport-runtime 2.2.6** (ML Kit's own transport library, pulled in by ML Kit common; the app calls none of it). Its manifest adds a content provider and a service for ML Kit's start-up and discovery; no permission.
- To upgrade: read the release notes, then try the scan on a phone with Play services.

## Rules

- Pin exact versions. No `+` or dynamic versions.
- To add a library: confirm the current version and API in its official docs, prefer an existing dependency or the platform first,
  add it, then run `./gradlew testDebugUnitTest lintDebug` and try the affected feature on a device.
- To upgrade: read the release notes, bump one library or one tightly coupled group per commit (for example all `io.ktor:*` together, at one version).
- **LiteRT-LM** (`com.google.ai.edge.litertlm:litertlm-android`) is an alpha. Upgrades can change the `Engine` and `Conversation` API and native libraries;
  test model load and inference on CPU and GPU on a real device before merging.
- Coroutines are pinned below the version LiteRT-LM asks for; see `docs/pitfalls.md` 26 before changing Ktor, coroutines or LiteRT-LM.
- Ktor 2.x and Netty bring large transitive trees; keep the `packaging { resources { excludes } }` entries in sync when upgrading them.
- Remove a dependency when its last use goes away. Do not vendor or copy library code into the repo.
- Review outdated and vulnerable dependencies before each release (`docs/release.md`).

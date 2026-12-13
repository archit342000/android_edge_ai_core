plugins {
    id("com.android.application")

}

// Release signing (docs/release.md): scripts/setup-release-signing.sh writes these properties to
// ~/.gradle/gradle.properties once per machine. Without them (or with any blank) the release APK is built unsigned.
val releaseSigningProps: Map<String, String?> =
    listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
        .associateWith { providers.gradleProperty("edgeaicore.release.$it").orNull?.takeIf(String::isNotBlank) }
val releaseSigning: Map<String, String>? =
    releaseSigningProps.takeIf { props -> props.values.all { it != null } }?.mapValues { it.value.orEmpty() }
if (releaseSigning == null && releaseSigningProps.values.any { it != null }) {
    // Names only, never values: a partial set (for example a misspelt name) would otherwise be silently unsigned.
    val missing = releaseSigningProps.filterValues { it == null }.keys.joinToString { "edgeaicore.release.$it" }
    logger.warn("Release signing is off: $missing missing or blank, so the release APK is unsigned (docs/release.md).")
}

android {
    namespace = "com.aanand.edgeaicore"
    // 36 because the Console at Rest views library requires it (checkDebugAarMetadata); targetSdk stays 34.
    compileSdk = 36

    defaultConfig {
        applicationId = "com.aanand.edgeaicore"
        minSdk = 26
        targetSdk = 34
        versionCode = 43
        versionName = "4.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // The launcher label (AndroidManifest.xml); the debug build type changes it.
        manifestPlaceholders["appLabel"] = "@string/app_name"
    }

    signingConfigs {
        releaseSigning?.let { props ->
            create("release") {
                storeFile = file(props.getValue("storeFile"))
                storePassword = props.getValue("storePassword")
                keyAlias = props.getValue("keyAlias")
                keyPassword = props.getValue("keyPassword")
            }
        }
    }

    buildTypes {
        // A debug build installs beside the release app (docs/testing-on-device.md): its own package, so its own data,
        // and a label that tells the two icons apart. Code must name the package through packageName, never a literal.
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            manifestPlaceholders["appLabel"] = "Edge AI Core (debug)"
            // Only a debug build lets the adb shell start the service (scripts/device.sh); docs/pitfalls.md item 10.
            manifestPlaceholders["inferenceServiceExported"] = "true"
        }
        release {
            manifestPlaceholders["inferenceServiceExported"] = "false"
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    buildFeatures {
        aidl = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "META-INF/INDEX.LIST"
            excludes += "META-INF/io.netty.versions.properties"
        }
        jniLibs {
            useLegacyPackaging = true
        }
    }

    lint {
        // Pre-existing issues (docs/pitfalls.md); lint fails only on new ones.
        baseline = file("lint-baseline.xml")
    }
}
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

// ConsoleTokensTest reads the app's and the views library's resource files from disk, and DottedDrawingTest the compose
// library's drawing data, so a change to any of them must re-run the unit tests. The directories come from the included
// design build (settings.gradle.kts).
val consoleViewsRes = gradle.includedBuild("android").projectDir.resolve("views/src/main/res")
val consoleComposeSrc = gradle.includedBuild("android").projectDir.resolve("compose/src/main/kotlin")
tasks.withType<Test>().configureEach {
    inputs.dir("src/main/res").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(consoleViewsRes).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(consoleComposeSrc).withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("consoleViewsRes", consoleViewsRes.path)
    systemProperty("consoleComposeSrc", consoleComposeSrc.path)
    // ServiceExportTest reads both merged manifests, so they are built first and are inputs of this task: a changed
    // manifest re-runs the test instead of leaving it up to date.
    val mergedDebug = layout.buildDirectory.file("intermediates/merged_manifest/debug/processDebugMainManifest/AndroidManifest.xml")
    val mergedRelease = layout.buildDirectory.file("intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml")
    dependsOn("processDebugMainManifest", "processReleaseMainManifest")
    inputs.file(mergedDebug).withPathSensitivity(PathSensitivity.NONE)
    inputs.file(mergedRelease).withPathSensitivity(PathSensitivity.NONE)
    systemProperty("mergedManifestDebug", mergedDebug.get().asFile.path)
    systemProperty("mergedManifestRelease", mergedRelease.get().asFile.path)
}

configurations.all {
    resolutionStrategy {
        // Ktor 2.3.12 needs coroutines < 1.11.0 (docs/pitfalls.md 26). Remove when Ktor is upgraded.
        force("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
        force("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.10.2")
        force("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    }
}

dependencies {

    // Console at Rest, built from the design checkout (settings.gradle.kts, docs/standards/dependencies.md).
    implementation("dev.architanand.console:views:1.7.3")
    implementation("dev.architanand.console:sphere:1.7.3")
    implementation("dev.architanand.console:tokens:1.7.3")

    // Courier's Kotlin libraries, built from the Courier checkout (settings.gradle.kts, docs/standards/dependencies.md).
    // courier-android declares tink-android 1.24.0 and the core declares OkHttp 5.4.0 as api, so both arrive transitively.
    implementation("dev.architanand.courier:courier:0.1.0")
    implementation("dev.architanand.courier:courier-android:0.1.0")

    // The QR scanner of the Courier pairing screen: Google's code scanner, a system screen (no camera permission). It needs Google Play
    // services on the phone (docs/standards/dependencies.md).
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")

    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")

    // LiteRT-LM
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.1")

    // Gson
    implementation("com.google.code.gson:gson:2.14.0")
    implementation("org.slf4j:slf4j-android:1.7.36")

    // Ktor Server
    implementation("io.ktor:ktor-server-core:2.3.12")
    implementation("io.ktor:ktor-server-netty:2.3.12")
    implementation("io.ktor:ktor-server-content-negotiation:2.3.12")
    implementation("io.ktor:ktor-serialization-gson:2.3.12")

    testImplementation("junit:junit:4.13.2")
    // Matches the coroutines pin above (docs/pitfalls.md 26).
    //noinspection NewerVersionAvailable
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
    testImplementation("io.ktor:ktor-server-test-host:2.3.12")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
}

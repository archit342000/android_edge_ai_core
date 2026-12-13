pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven { url = java.net.URI("https://jitpack.io") }
    }
}

// Two libraries are built from sibling checkouts, not downloaded (docs/standards/dependencies.md): the Console at Rest
// libraries (views, sphere, tokens) from the design checkout, and the Courier Kotlin libraries (courier, courier-android)
// from the Courier checkout. The check runs here, before dependency resolution, so a missing or old checkout fails with
// this message instead of an unresolved dependency.
fun includeCheckout(label: String, dirProperty: String, commitProperty: String, buildFolder: String) {
    val help = "Set $dirProperty to the $label checkout and $commitProperty to the commit it must " +
        "contain (both in gradle.properties). A worktree that has no $label checkout or symlink " +
        "beside it passes -P$dirProperty=<absolute path>. See docs/standards/dependencies.md."
    val dirValue = providers.gradleProperty(dirProperty).orNull?.takeIf { it.isNotBlank() }
        ?: throw GradleException("Gradle property $dirProperty is not set or is blank. $help")
    val commit = providers.gradleProperty(commitProperty).orNull?.takeIf { it.isNotBlank() }
        ?: throw GradleException("Gradle property $commitProperty is not set or is blank. $help")
    val checkout = settings.settingsDir.resolve(dirValue).canonicalFile
    if (!checkout.resolve("$buildFolder/settings.gradle.kts").isFile) {
        throw GradleException("The $label checkout was not found at $checkout ($dirProperty=$dirValue). $help")
    }
    val (gitExit, gitOutput) = try {
        ProcessBuilder("git", "-C", checkout.path, "merge-base", "--is-ancestor", commit, "HEAD")
            .redirectErrorStream(true).start().let { process ->
                val output = process.inputStream.readBytes().decodeToString().trim()
                process.waitFor() to output
            }
    } catch (e: java.io.IOException) {
        throw GradleException("Could not run git to check the $label checkout at $checkout: ${e.message}. $help", e)
    }
    if (gitExit != 0) {
        val why = if (gitOutput.isNotEmpty()) " Git said: ${gitOutput.lineSequence().first()}." else ""
        throw GradleException(
            "The $label checkout at $checkout ($dirProperty=$dirValue) does not contain commit $commit " +
                "($commitProperty).$why Check out that commit or a later one there. $help"
        )
    }
    includeBuild(checkout.resolve(buildFolder))
}

includeCheckout("Console at Rest", "consoleAtRest.dir", "consoleAtRest.commit", "android")
includeCheckout("Courier", "courier.dir", "courier.commit", "kotlin")

rootProject.name = "LiteRTLMServer"
include(":app")

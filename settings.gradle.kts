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

// The Console at Rest libraries (views, sphere, tokens) are built from the design checkout
// (docs/standards/dependencies.md, "The design checkout"). The check runs here, before dependency resolution,
// so a missing or old checkout fails with this message instead of an unresolved dependency.
run {
    val dirProperty = "consoleAtRest.dir"
    val commitProperty = "consoleAtRest.commit"
    val help = "Set $dirProperty to the Console at Rest checkout and $commitProperty to the design commit it must " +
        "contain (both in gradle.properties). A worktree that has no console-at-rest checkout or symlink beside it " +
        "passes -P$dirProperty=<absolute path>. See docs/standards/dependencies.md, \"The design checkout\"."
    val dirValue = providers.gradleProperty(dirProperty).orNull?.takeIf { it.isNotBlank() }
        ?: throw GradleException("Gradle property $dirProperty is not set or is blank. $help")
    val commit = providers.gradleProperty(commitProperty).orNull?.takeIf { it.isNotBlank() }
        ?: throw GradleException("Gradle property $commitProperty is not set or is blank. $help")
    val checkout = settings.settingsDir.resolve(dirValue).canonicalFile
    if (!checkout.resolve("android/settings.gradle.kts").isFile) {
        throw GradleException("The Console at Rest checkout was not found at $checkout ($dirProperty=$dirValue). $help")
    }
    val (gitExit, gitOutput) = try {
        ProcessBuilder("git", "-C", checkout.path, "merge-base", "--is-ancestor", commit, "HEAD")
            .redirectErrorStream(true).start().let { process ->
                val output = process.inputStream.readBytes().decodeToString().trim()
                process.waitFor() to output
            }
    } catch (e: java.io.IOException) {
        throw GradleException("Could not run git to check the Console at Rest checkout at $checkout: ${e.message}. $help", e)
    }
    if (gitExit != 0) {
        val why = if (gitOutput.isNotEmpty()) " Git said: ${gitOutput.lineSequence().first()}." else ""
        throw GradleException(
            "The Console at Rest checkout at $checkout ($dirProperty=$dirValue) does not contain commit $commit " +
                "($commitProperty).$why Check out that commit or a later one there. $help"
        )
    }
    includeBuild(checkout.resolve("android"))
}

rootProject.name = "LiteRTLMServer"
include(":app")

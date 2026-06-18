plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "1.9.24"
    id("org.jetbrains.intellij") version "1.17.4"
}

group = providers.gradleProperty("pluginGroup").get()
version = providers.gradleProperty("pluginVersion").get()

repositories {
    mavenCentral()
}

dependencies {
    // JSON handling
    implementation("com.google.code.gson:gson:2.10.1")
}

// Configure the IntelliJ Platform Gradle Plugin (1.x)
intellij {
    type.set(providers.gradleProperty("platformType"))
    version.set(providers.gradleProperty("platformVersion"))

    // No extra bundled plugins are required for the core functionality.
    // (JCEF, PasswordSafe, Notifications, Annotators are all part of the platform.)
    plugins.set(listOf<String>())
}

kotlin {
    jvmToolchain(17)
}

tasks {
    withType<JavaCompile> {
        sourceCompatibility = "17"
        targetCompatibility = "17"
    }
    withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
        kotlinOptions.jvmTarget = "17"
    }

    patchPluginXml {
        sinceBuild.set(providers.gradleProperty("pluginSinceBuild"))
        // Optional upper bound: if pluginUntilBuild is absent/blank, leave it unset
        // (no upper compatibility limit) so the plugin keeps loading on newer IDEs.
        val until = providers.gradleProperty("pluginUntilBuild").orNull
        if (!until.isNullOrBlank()) untilBuild.set(until) else untilBuild.set(provider { null })
    }

    // Launch a sandboxed PyCharm with the plugin installed: `./gradlew runIde`
    runIde {
        // Increase memory for the sandbox IDE if needed
        jvmArgs = listOf("-Xmx1536m")
    }

    buildSearchableOptions {
        enabled = false
    }

    // Verify against a fixed set of RELEASED PyCharm Community builds so the run is
    // deterministic and doesn't try to pull EAP/snapshot IDEs. Adjust as needed.
    runPluginVerifier {
        ideVersions.set(
            listOf(
                "PC-2024.1",
                "PC-2024.3",
                "PC-2025.1",
                "PC-2025.2",
            )
        )
    }
}

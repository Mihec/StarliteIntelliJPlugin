import java.io.File

plugins {
    id("java")
    id("org.jetbrains.kotlin.jvm") version "2.1.20"
    id("org.jetbrains.intellij.platform") version "2.10.2"
}

group = "com.outfit7"
version = "1.0-SNAPSHOT"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

repositories {
    mavenCentral()
    intellijPlatform {
        defaultRepositories()
    }
}

// Read more: https://plugins.jetbrains.com/docs/intellij/tools-intellij-platform-gradle-plugin.html
dependencies {
    intellijPlatform {
        val localClion = File("/Applications/CLion.app")
        if (localClion.isDirectory) {
            local(localClion)
        } else {
            clion("2025.2.4") {
                // Avoid running the IDE directly from Gradle transforms cache (immutable workspace).
                useInstaller = true
            }
        }
        testFramework(org.jetbrains.intellij.platform.gradle.TestFrameworkType.Platform)

        // Add plugin dependencies for compilation here:
        bundledPlugin("org.jetbrains.plugins.textmate")
    }
}

intellijPlatform {
    // Keep searchable options generation disabled for stable local packaging of this plugin.
    buildSearchableOptions.set(false)

    pluginConfiguration {
        ideaVersion {
            sinceBuild = "252.25557"
        }

        changeNotes = """
            Initial version
        """.trimIndent()
    }
}

val ideJvmXms = providers.gradleProperty("starlite.ide.xms").orElse("768m")
val ideJvmXmx = providers.gradleProperty("starlite.ide.xmx").orElse("4096m")

tasks {
    // Keep Java bytecode target aligned with the configured toolchain.
    withType<JavaCompile>().configureEach {
        options.release.set(21)
    }

    // Avoid mutating files inside the IDE distribution under Gradle transforms cache during run/debug.
    withType<org.jetbrains.intellij.platform.gradle.tasks.RunIdeTask>().configureEach {
        systemProperty("ide.no.platform.update", true)
        jvmArgs("-Xms${ideJvmXms.get()}", "-Xmx${ideJvmXmx.get()}")
    }
}

kotlin {
    jvmToolchain(21)

    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
}

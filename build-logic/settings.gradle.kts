// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

// Included build providing this project's convention plugins.
//
// It is a SEPARATE build with its own settings so it can compile Kotlin against
// the Android and Kotlin Gradle plugins before the main build is configured. It
// reads the SAME version catalog as the main build, so a version bump happens in
// exactly one file.

// ⚠️ PLUGIN RESOLUTION NEEDS ITS OWN LIST HERE. Without this block this build resolves its
// plugins (`kotlin-dsl`, and the Kotlin Gradle plugin artifacts it pulls in) from the default,
// the Gradle Plugin Portal, which redirects Maven Central artifacts to repo.maven.apache.org:
// the 429 path the mirror exists to avoid (Dependency submission on #211). The mirror answers
// those; the portal keeps the plugin markers that exist only there. No mavenCentral() between
// them: a portal-only marker would ask Central first, and a 429 there fails the resolution.
pluginManagement {
    repositories {
        maven {
            name = "MavenCentralGcsMirror"
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        // Google's Maven Central mirror before mavenCentral(), as in the root settings.gradle.kts
        // (which explains why it goes first).
        maven {
            name = "MavenCentralGcsMirror"
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "build-logic"

include(":convention")

// SPDX-FileCopyrightText: Distronode Corporation
//
// SPDX-License-Identifier: Apache-2.0

// Included build providing this project's convention plugins.
//
// It is a SEPARATE build with its own settings so it can compile Kotlin against
// the Android and Kotlin Gradle plugins before the main build is configured. It
// reads the SAME version catalog as the main build, so a version bump happens in
// exactly one file.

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

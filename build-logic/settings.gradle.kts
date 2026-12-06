// The convention plugins every module of the main build applies. It reads the main build's version
// catalog, so a plugin version is set in one place: gradle/libs.versions.toml.
dependencyResolutionManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}

rootProject.name = "build-logic"

import org.jlleitschuh.gradle.ktlint.tasks.BaseKtLintCheckTask

plugins {
    `kotlin-dsl`
    // The convention plugins' own sources follow the same style as every module's.
    alias(libs.plugins.ktlint)
}

// kotlin-dsl adds the accessors it generates (under build/) to the main source set; ktlint reads
// only the hand-written sources. The patterns are relative to each source root: the generated
// files are the `gradle.kotlin.dsl` packages and one `<Id>Plugin.kt` adapter per script plugin.
tasks.withType<BaseKtLintCheckTask>().configureEach {
    exclude("gradle/kotlin/dsl/**", "org/gradle/kotlin/dsl/**", "Easydblab_*Plugin.kt")
}

// The plugins the convention plugins apply. Putting them on this build's classpath puts them on
// every module's build script classpath too, so modules apply them by id with no version.
fun pluginArtifact(plugin: Provider<PluginDependency>): Provider<String> =
    plugin.map { "${it.pluginId}:${it.pluginId}.gradle.plugin:${it.version.requiredVersion}" }

dependencies {
    implementation(pluginArtifact(libs.plugins.kotlin.jvm))
    implementation(pluginArtifact(libs.plugins.kotlin.serialization))
    implementation(pluginArtifact(libs.plugins.ktlint))
    implementation(pluginArtifact(libs.plugins.detekt))
    implementation(pluginArtifact(libs.plugins.kover))

    testImplementation(libs.junit.jupiter.all)
    testImplementation(libs.assertj.core)
    testRuntimeOnly(libs.junit.platform.launcher)
}

// The convention plugins' guards, run by TestKit against throwaway builds. Root `check` runs this.
tasks.test {
    useJUnitPlatform()
    // The fixtures pin JUnit to the catalog's version, as the convention plugin does.
    systemProperty("jupiterVersion", libs.versions.jupiter.get())
}

// The kotlinx.serialization compiler plugin, at the catalog's Kotlin version. A module applies it
// through this id because a plugin request by id alone only resolves plugins an included build
// declares, not the plugins that build depends on.
plugins {
    id("org.jetbrains.kotlin.plugin.serialization")
}

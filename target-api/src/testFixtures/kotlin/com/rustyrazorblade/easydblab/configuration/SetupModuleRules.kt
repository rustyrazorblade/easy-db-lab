package com.rustyrazorblade.easydblab.configuration

import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import org.koin.core.component.KoinComponent

/**
 * The two ArchUnit rules that keep a [TargetPlugin]'s setup module free of [KoinComponent]s.
 *
 * A `KoinComponent` resolves from the global root application, so a class in a setup module that is
 * one would skip the setup application the picker builds. The rules read compiled classes only:
 * - [koinComponentsBuilt]: the classes whose constructors the plugin class, its nested classes or
 *   its lambdas call or reference, which is what its `setupModule()` binds, and which of them are
 *   `KoinComponent`s. The answer must be empty.
 * - [buildsItsOwnModule]: whether the plugin class itself calls `org.koin.dsl.module`, so a module
 *   built in another file cannot hide its bindings from the first rule.
 */
object SetupModuleRules {
    private const val MODULE_DSL_OWNER = "org.koin.dsl.ModuleDSLKt"

    /** `module`, and the bridge Kotlin compiles a call that leaves `createdAtStart` at its default to. */
    private val MODULE_DSL_NAMES = setOf("module", "module\$default")

    /** The names of the [KoinComponent] classes whose constructors [pluginClass]'s code calls or references, sorted. */
    fun koinComponentsBuilt(
        classes: JavaClasses,
        pluginClass: Class<*>,
    ): List<String> =
        pluginCode(classes, pluginClass)
            .flatMap { code ->
                code.constructorCallsFromSelf.map { it.targetOwner } + code.constructorReferencesFromSelf.map { it.targetOwner }
            }.filter { it.isAssignableTo(KoinComponent::class.java) }
            .map { it.name }
            .distinct()
            .sorted()

    /** Whether [pluginClass]'s code calls `org.koin.dsl.module` itself. */
    fun buildsItsOwnModule(
        classes: JavaClasses,
        pluginClass: Class<*>,
    ): Boolean =
        pluginCode(classes, pluginClass).any { code ->
            code.methodCallsFromSelf.any { it.targetOwner.name == MODULE_DSL_OWNER && it.name in MODULE_DSL_NAMES }
        }

    /**
     * [pluginClass] and every class nested in it, lambdas included.
     *
     * @throws IllegalArgumentException when [classes] does not hold [pluginClass], so a scan that read
     *   nothing cannot pass
     */
    private fun pluginCode(
        classes: JavaClasses,
        pluginClass: Class<*>,
    ): List<JavaClass> {
        require(classes.contain(pluginClass)) { "The scan does not hold ${pluginClass.name}" }
        return classes.filter { it.name == pluginClass.name || it.name.startsWith(pluginClass.name + "$") }
    }
}
